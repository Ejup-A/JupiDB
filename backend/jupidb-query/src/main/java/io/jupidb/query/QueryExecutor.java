package io.jupidb.query;

import io.jupidb.btree.BPlusTree;
import io.jupidb.catalog.IndexMetadata;
import io.jupidb.catalog.SystemCatalog;
import io.jupidb.catalog.TableMetadata;
import io.jupidb.core.*;
import io.jupidb.sql.Expression;
import io.jupidb.sql.Statement;
import io.jupidb.storage.BufferPoolManager;
import io.jupidb.storage.Page;
import io.jupidb.storage.PageType;
import io.jupidb.storage.SlottedPage;
import io.jupidb.tx.IsolationLevel;
import io.jupidb.tx.Transaction;
import io.jupidb.tx.TransactionManager;

import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Executes planned relational queries, DML, and DDL statements against persistent
 * SlottedPage heaps, B+ tree indexes, and ACID transactions.
 */
public final class QueryExecutor {
    private final BufferPoolManager bpm;
    private final TransactionManager txMgr;
    private final SystemCatalog catalog;
    private final TableHeapAccess heap;
    private final QueryPlanner planner;
    private final DatabaseConfig config;

    public QueryExecutor(BufferPoolManager bpm, TransactionManager txMgr,
                         SystemCatalog catalog, DatabaseConfig config) {
        this.bpm = bpm;
        this.txMgr = txMgr;
        this.catalog = catalog;
        this.heap = new TableHeapAccess(bpm, txMgr, catalog);
        this.planner = new QueryPlanner(catalog);
        this.config = config;
    }

    public TableHeapAccess heapAccess() {
        return heap;
    }

    public QueryResult execute(Statement stmt, Transaction activeTx, List<Value> params, AtomicBoolean cancelled) {
        long startNanos = System.nanoTime();
        long deadlineNanos = startNanos + config.queryTimeoutMs() * 1_000_000L;

        if (stmt instanceof Statement.ExplainStmt explain) {
            if (explain.inner() instanceof Statement.SelectStmt sel) {
                QueryPlan plan = planner.plan(sel);
                List<String> lines = QueryPlan.formatExplain(plan);
                List<QueryResult.ColumnInfo> cols = List.of(new QueryResult.ColumnInfo("QUERY PLAN", DataType.VARCHAR));
                List<List<Value>> rows = lines.stream()
                        .map(l -> List.<Value>of(new Value.VarcharValue(l)))
                        .toList();
                return new QueryResult(cols, rows, 0, elapsedMs(startNanos), 0, rows.size(),
                        findIndexUsed(plan), 0, lines, "Plan generated");
            }
            return QueryResult.status("EXPLAIN is supported for SELECT statements", elapsedMs(startNanos));
        }

        boolean autoTx = (activeTx == null);
        Transaction tx = autoTx ? txMgr.begin(IsolationLevel.SERIALIZABLE) : activeTx;

        try {
            QueryResult result = switch (stmt) {
                case Statement.CreateTableStmt ct -> executeCreateTable(tx, ct, startNanos);
                case Statement.DropTableStmt dt -> executeDropTable(tx, dt, startNanos);
                case Statement.AlterTableAddColumnStmt add -> executeAlterAddColumn(tx, add, startNanos);
                case Statement.AlterTableDropColumnStmt drop -> executeAlterDropColumn(tx, drop, startNanos);
                case Statement.CreateIndexStmt ci -> executeCreateIndex(tx, ci, startNanos);
                case Statement.DropIndexStmt di -> executeDropIndex(tx, di, startNanos);
                case Statement.InsertStmt ins -> executeInsert(tx, ins, params, startNanos);
                case Statement.UpdateStmt upd -> executeUpdate(tx, upd, params, startNanos, cancelled, deadlineNanos);
                case Statement.DeleteStmt del -> executeDelete(tx, del, params, startNanos, cancelled, deadlineNanos);
                case Statement.SelectStmt sel -> executeSelect(tx, sel, params, startNanos, cancelled, deadlineNanos);
                case Statement.ShowTablesStmt ignored -> executeShowTables(tx, startNanos);
                default -> throw new JupiException.SemanticException(
                        "Statement " + stmt.getClass().getSimpleName() + " must be handled at engine session level");
            };

            if (autoTx) {
                txMgr.commit(tx);
            } else {
                txMgr.releaseStatementReadLocksIfReadCommitted(tx);
            }
            return result;
        } catch (RuntimeException ex) {
            if (autoTx) {
                txMgr.rollback(tx);
            }
            throw ex;
        }
    }

    private QueryResult executeShowTables(Transaction tx, long startNanos) {
        txMgr.acquireReadLock(tx, "catalog");
        List<QueryResult.ColumnInfo> cols = List.of(
                new QueryResult.ColumnInfo("table_name", DataType.VARCHAR),
                new QueryResult.ColumnInfo("rows_est", DataType.BIGINT),
                new QueryResult.ColumnInfo("indexes", DataType.INT),
                new QueryResult.ColumnInfo("schema_version", DataType.INT)
        );
        List<List<Value>> rows = new ArrayList<>();
        for (TableMetadata tm : catalog.listTables()) {
            rows.add(List.of(
                    new Value.VarcharValue(tm.name()),
                    new Value.BigIntValue(tm.rowCount()),
                    new Value.IntValue(tm.indexes().size()),
                    new Value.IntValue(tm.schemaVersion())
            ));
        }
        return new QueryResult(cols, rows, 0, elapsedMs(startNanos), rows.size(), rows.size(),
                null, 0, List.of(), rows.size() + " table(s)");
    }

    private QueryResult executeCreateTable(Transaction tx, Statement.CreateTableStmt stmt, long startNanos) {
        txMgr.acquireWriteLock(tx, "catalog");
        if (catalog.findTable(stmt.tableName()).isPresent()) {
            if (stmt.ifNotExists()) {
                return QueryResult.status("Table '" + stmt.tableName() + "' already exists", elapsedMs(startNanos));
            }
            throw new JupiException.SemanticException("Table already exists: " + stmt.tableName());
        }

        RecordSchema schema = new RecordSchema(stmt.columns());
        Page heapPage = bpm.newPage(PageType.TABLE_HEAP);
        int heapPageId = heapPage.pageId();
        try {
            byte[] zeroBefore = new byte[bpm.pageSize()];
            SlottedPage.initialize(heapPage, heapPageId);
            txMgr.logPageWrite(tx, heapPage, 0, zeroBefore, heapPage.rawBytes().clone());
        } finally {
            bpm.unpinPage(heapPageId, true);
        }

        Map<String, IndexMetadata> indexes = new LinkedHashMap<>();
        List<String> pkCols = new ArrayList<>();
        for (ColumnDefinition col : schema.columns()) {
            if (col.primaryKey()) pkCols.add(col.name());
        }
        if (!pkCols.isEmpty()) {
            String pkIdxName = "pk_" + stmt.tableName().toLowerCase(Locale.ROOT);
            BPlusTree pkTree = BPlusTree.create(bpm, null, true);
            indexes.put(pkIdxName, new IndexMetadata(pkIdxName, stmt.tableName(), pkCols, true, true, pkTree.rootPageId()));
        }
        for (ColumnDefinition col : schema.columns()) {
            if (col.unique() && !col.primaryKey()) {
                String uqName = "uq_" + stmt.tableName().toLowerCase(Locale.ROOT) + "_" + col.name().toLowerCase(Locale.ROOT);
                BPlusTree uqTree = BPlusTree.create(bpm, null, true);
                indexes.put(uqName, new IndexMetadata(uqName, stmt.tableName(), List.of(col.name()), true, false, uqTree.rootPageId()));
            }
        }

        TableMetadata meta = new TableMetadata(
                stmt.tableName(), schema, heapPageId, heapPageId, indexes, 0L, 1, System.currentTimeMillis());
        catalog.putTable(tx, meta);
        return QueryResult.status("Created table '" + stmt.tableName() + "'", elapsedMs(startNanos));
    }

    private QueryResult executeDropTable(Transaction tx, Statement.DropTableStmt stmt, long startNanos) {
        txMgr.acquireWriteLock(tx, "catalog");
        txMgr.acquireWriteLock(tx, "table:" + stmt.tableName().toLowerCase(Locale.ROOT));
        Optional<TableMetadata> existing = catalog.findTable(stmt.tableName());
        if (existing.isEmpty()) {
            if (stmt.ifExists()) {
                return QueryResult.status("Table '" + stmt.tableName() + "' does not exist", elapsedMs(startNanos));
            }
            throw new JupiException.SemanticException("Table does not exist: " + stmt.tableName());
        }
        catalog.removeTable(tx, stmt.tableName());
        return QueryResult.status("Dropped table '" + stmt.tableName() + "'", elapsedMs(startNanos));
    }

    private QueryResult executeAlterAddColumn(Transaction tx, Statement.AlterTableAddColumnStmt stmt, long startNanos) {
        txMgr.acquireWriteLock(tx, "catalog");
        txMgr.acquireWriteLock(tx, "table:" + stmt.tableName().toLowerCase(Locale.ROOT));
        TableMetadata table = catalog.requireTable(stmt.tableName());
        ColumnDefinition newCol = stmt.column();
        if (!newCol.nullable() && newCol.defaultValue().isNull() && table.rowCount() > 0) {
            throw new JupiException.SemanticException(
                    "Cannot add NOT NULL column '" + newCol.name() + "' without DEFAULT on non-empty table");
        }
        List<ColumnDefinition> cols = new ArrayList<>(table.schema().columns());
        cols.add(newCol);
        RecordSchema newSchema = new RecordSchema(cols);

        Map<String, IndexMetadata> idxCopy = new LinkedHashMap<>(table.indexes());
        if (newCol.unique()) {
            String uqName = "uq_" + table.name().toLowerCase(Locale.ROOT) + "_" + newCol.name().toLowerCase(Locale.ROOT);
            TableMetadata tempMeta = table.withSchemaAndVersion(newSchema, idxCopy);
            BPlusTree tree = heap.createAndPopulateIndex(tx, tempMeta, uqName, List.of(newCol.name()), true, false);
            idxCopy.put(uqName, new IndexMetadata(uqName, table.name(), List.of(newCol.name()), true, false, tree.rootPageId()));
        }
        catalog.putTable(tx, table.withSchemaAndVersion(newSchema, idxCopy));
        return QueryResult.status("Added column '" + newCol.name() + "' to '" + table.name() + "'", elapsedMs(startNanos));
    }

    private QueryResult executeAlterDropColumn(Transaction tx, Statement.AlterTableDropColumnStmt stmt, long startNanos) {
        txMgr.acquireWriteLock(tx, "catalog");
        txMgr.acquireWriteLock(tx, "table:" + stmt.tableName().toLowerCase(Locale.ROOT));
        TableMetadata table = catalog.requireTable(stmt.tableName());
        int dropIdx = table.schema().indexOf(stmt.columnName());
        if (dropIdx < 0) {
            throw new JupiException.SemanticException("Column does not exist: " + stmt.columnName());
        }
        if (table.schema().size() <= 1) {
            throw new JupiException.SemanticException("Cannot drop the only remaining column");
        }
        if (table.schema().column(dropIdx).primaryKey()) {
            throw new JupiException.SemanticException("Cannot drop PRIMARY KEY column");
        }

        // Rewrite rows cleanly without dropped column so storage stays compact and valid
        List<ColumnDefinition> remainingCols = new ArrayList<>();
        for (int i = 0; i < table.schema().size(); i++) {
            if (i != dropIdx) remainingCols.add(table.schema().column(i));
        }
        RecordSchema newSchema = new RecordSchema(remainingCols);
        List<Tuple> existing = heap.scanAll(table);

        Map<String, IndexMetadata> survivingIdx = new LinkedHashMap<>();
        for (var entry : table.indexes().entrySet()) {
            boolean usesDropped = entry.getValue().columnNames().stream()
                    .anyMatch(c -> c.equalsIgnoreCase(stmt.columnName()));
            if (!usesDropped) {
                survivingIdx.put(entry.getKey(), entry.getValue());
            }
        }

        // Allocate fresh heap chain for altered table
        Page newHeap = bpm.newPage(PageType.TABLE_HEAP);
        int newFirstId = newHeap.pageId();
        try {
            byte[] zeroBefore = new byte[bpm.pageSize()];
            SlottedPage.initialize(newHeap, newFirstId);
            txMgr.logPageWrite(tx, newHeap, 0, zeroBefore, newHeap.rawBytes().clone());
        } finally {
            bpm.unpinPage(newFirstId, true);
        }

        Map<String, IndexMetadata> rebuiltIdx = new LinkedHashMap<>();
        for (var e : survivingIdx.entrySet()) {
            BPlusTree freshTree = BPlusTree.create(bpm, null, e.getValue().unique());
            rebuiltIdx.put(e.getKey(), e.getValue().withRootPageId(freshTree.rootPageId()));
        }

        TableMetadata updated = new TableMetadata(
                table.name(), newSchema, newFirstId, newFirstId, rebuiltIdx, 0L,
                table.schemaVersion() + 1, table.createdAtMs());
        catalog.putTable(tx, updated);

        for (Tuple old : existing) {
            List<Value> vals = new ArrayList<>();
            for (int i = 0; i < old.size(); i++) {
                if (i != dropIdx) vals.add(old.get(i));
            }
            heap.insertRow(tx, catalog.requireTable(table.name()), new Tuple(vals));
        }
        return QueryResult.status("Dropped column '" + stmt.columnName() + "' from '" + table.name() + "'", elapsedMs(startNanos));
    }

    private QueryResult executeCreateIndex(Transaction tx, Statement.CreateIndexStmt stmt, long startNanos) {
        txMgr.acquireWriteLock(tx, "catalog");
        txMgr.acquireWriteLock(tx, "table:" + stmt.tableName().toLowerCase(Locale.ROOT));
        TableMetadata table = catalog.requireTable(stmt.tableName());
        String key = stmt.indexName().toLowerCase(Locale.ROOT);
        if (catalog.findIndex(stmt.indexName()).isPresent()) {
            if (stmt.ifNotExists()) {
                return QueryResult.status("Index '" + stmt.indexName() + "' already exists", elapsedMs(startNanos));
            }
            throw new JupiException.SemanticException("Index already exists: " + stmt.indexName());
        }
        for (String col : stmt.columnNames()) {
            if (table.schema().indexOf(col) < 0) {
                throw new JupiException.SemanticException("Unknown column '" + col + "' on table '" + table.name() + "'");
            }
        }
        BPlusTree tree = heap.createAndPopulateIndex(tx, table, stmt.indexName(), stmt.columnNames(), stmt.unique(), false);
        Map<String, IndexMetadata> idxMap = new LinkedHashMap<>(table.indexes());
        idxMap.put(key, new IndexMetadata(stmt.indexName(), table.name(), stmt.columnNames(), stmt.unique(), false, tree.rootPageId()));
        catalog.putTable(tx, table.withIndexes(idxMap));
        return QueryResult.status("Created index '" + stmt.indexName() + "'", elapsedMs(startNanos));
    }

    private QueryResult executeDropIndex(Transaction tx, Statement.DropIndexStmt stmt, long startNanos) {
        txMgr.acquireWriteLock(tx, "catalog");
        Optional<IndexMetadata> found = catalog.findIndex(stmt.indexName());
        if (found.isEmpty()) {
            if (stmt.ifExists()) {
                return QueryResult.status("Index '" + stmt.indexName() + "' does not exist", elapsedMs(startNanos));
            }
            throw new JupiException.SemanticException("Index does not exist: " + stmt.indexName());
        }
        IndexMetadata idx = found.get();
        if (idx.primaryKey()) {
            throw new JupiException.SemanticException("Cannot drop primary key index '" + idx.name() + "'");
        }
        txMgr.acquireWriteLock(tx, "table:" + idx.tableName().toLowerCase(Locale.ROOT));
        TableMetadata table = catalog.requireTable(idx.tableName());
        Map<String, IndexMetadata> idxMap = new LinkedHashMap<>(table.indexes());
        idxMap.remove(stmt.indexName().toLowerCase(Locale.ROOT));
        catalog.putTable(tx, table.withIndexes(idxMap));
        return QueryResult.status("Dropped index '" + stmt.indexName() + "'", elapsedMs(startNanos));
    }

    private QueryResult executeInsert(Transaction tx, Statement.InsertStmt stmt, List<Value> params, long startNanos) {
        txMgr.acquireWriteLock(tx, "table:" + stmt.tableName().toLowerCase(Locale.ROOT));
        TableMetadata table = catalog.requireTable(stmt.tableName());
        RecordSchema schema = table.schema();

        long inserted = 0;
        for (List<Expression> rowExprs : stmt.rows()) {
            Value[] ordered = new Value[schema.size()];
            Arrays.fill(ordered, null);

            if (stmt.columns().isEmpty()) {
                if (rowExprs.size() != schema.size()) {
                    throw new JupiException.SemanticException(
                            "INSERT values count (" + rowExprs.size() + ") != column count (" + schema.size() + ")");
                }
                for (int i = 0; i < schema.size(); i++) {
                    ordered[i] = ExpressionEvaluator.evaluate(rowExprs.get(i), RowContext.empty(), params);
                }
            } else {
                if (rowExprs.size() != stmt.columns().size()) {
                    throw new JupiException.SemanticException("INSERT column list and values count mismatch");
                }
                for (int i = 0; i < stmt.columns().size(); i++) {
                    String colName = stmt.columns().get(i);
                    int colIdx = schema.indexOf(colName);
                    if (colIdx < 0) {
                        throw new JupiException.SemanticException("Unknown column: " + colName);
                    }
                    ordered[colIdx] = ExpressionEvaluator.evaluate(rowExprs.get(i), RowContext.empty(), params);
                }
                for (int i = 0; i < schema.size(); i++) {
                    if (ordered[i] == null) {
                        ordered[i] = schema.column(i).defaultValue();
                    }
                }
            }

            List<Value> finalVals = new ArrayList<>(schema.size());
            for (int i = 0; i < schema.size(); i++) {
                Value v = ordered[i] == null ? Value.NullValue.INSTANCE : ordered[i];
                ColumnDefinition col = schema.column(i);
                if (!v.isNull() && v.type() != col.type()) {
                    v = v.coerceTo(col.type());
                }
                finalVals.add(v);
            }

            heap.insertRow(tx, catalog.requireTable(stmt.tableName()), new Tuple(finalVals));
            inserted++;
        }

        return QueryResult.dml(inserted, elapsedMs(startNanos), inserted, null,
                "Inserted " + inserted + " row(s)");
    }

    private QueryResult executeUpdate(Transaction tx, Statement.UpdateStmt stmt, List<Value> params,
                                      long startNanos, AtomicBoolean cancelled, long deadlineNanos) {
        txMgr.acquireWriteLock(tx, "table:" + stmt.tableName().toLowerCase(Locale.ROOT));
        TableMetadata table = catalog.requireTable(stmt.tableName());
        RecordSchema schema = table.schema();

        List<Tuple> candidates = heap.scanAll(table);
        long examined = 0;
        long updated = 0;

        for (Tuple oldTuple : candidates) {
            checkLimits(cancelled, deadlineNanos);
            examined++;
            RowContext ctx = RowContext.fromTuple(table.name(), schema, oldTuple.values(), oldTuple.recordId());
            if (!ExpressionEvaluator.isTruthy(stmt.where(), ctx, params)) {
                continue;
            }
            List<Value> nextVals = new ArrayList<>(oldTuple.values());
            for (Statement.Assignment assign : stmt.assignments()) {
                int colIdx = schema.indexOf(assign.columnName());
                if (colIdx < 0) {
                    throw new JupiException.SemanticException("Unknown column: " + assign.columnName());
                }
                Value evaluated = ExpressionEvaluator.evaluate(assign.value(), ctx, params);
                ColumnDefinition col = schema.column(colIdx);
                if (!evaluated.isNull() && evaluated.type() != col.type()) {
                    evaluated = evaluated.coerceTo(col.type());
                }
                nextVals.set(colIdx, evaluated);
            }
            heap.updateRow(tx, catalog.requireTable(stmt.tableName()), oldTuple.recordId(), oldTuple, new Tuple(nextVals));
            updated++;
        }

        return QueryResult.dml(updated, elapsedMs(startNanos), examined, null,
                "Updated " + updated + " row(s)");
    }

    private QueryResult executeDelete(Transaction tx, Statement.DeleteStmt stmt, List<Value> params,
                                      long startNanos, AtomicBoolean cancelled, long deadlineNanos) {
        txMgr.acquireWriteLock(tx, "table:" + stmt.tableName().toLowerCase(Locale.ROOT));
        TableMetadata table = catalog.requireTable(stmt.tableName());
        List<Tuple> candidates = heap.scanAll(table);
        long examined = 0;
        long deleted = 0;

        for (Tuple t : candidates) {
            checkLimits(cancelled, deadlineNanos);
            examined++;
            RowContext ctx = RowContext.fromTuple(table.name(), table.schema(), t.values(), t.recordId());
            if (!ExpressionEvaluator.isTruthy(stmt.where(), ctx, params)) {
                continue;
            }
            if (heap.deleteRow(tx, catalog.requireTable(stmt.tableName()), t.recordId(), t)) {
                deleted++;
            }
        }
        return QueryResult.dml(deleted, elapsedMs(startNanos), examined, null,
                "Deleted " + deleted + " row(s)");
    }

    private QueryResult executeSelect(Transaction tx, Statement.SelectStmt stmt, List<Value> params,
                                      long startNanos, AtomicBoolean cancelled, long deadlineNanos) {
        if (stmt.fromTable() != null) {
            txMgr.acquireReadLock(tx, "table:" + stmt.fromTable().toLowerCase(Locale.ROOT));
            for (Statement.JoinClause j : stmt.joins()) {
                txMgr.acquireReadLock(tx, "table:" + j.tableName().toLowerCase(Locale.ROOT));
            }
        }

        QueryPlan plan = planner.plan(stmt);
        List<String> explainLines = QueryPlan.formatExplain(plan);
        String indexUsed = findIndexUsed(plan);
        long[] examinedCounter = {0};

        ExecutionFrame frame = executePlanNode(plan, tx, params, examinedCounter, cancelled, deadlineNanos);

        List<List<Value>> finalRows = frame.rows;
        if (finalRows.size() > config.maxQueryRows()) {
            finalRows = finalRows.subList(0, config.maxQueryRows());
        }
        long memEstimate = estimateMemoryBytes(finalRows);

        return new QueryResult(
                frame.columns,
                finalRows,
                0,
                elapsedMs(startNanos),
                examinedCounter[0],
                finalRows.size(),
                indexUsed,
                memEstimate,
                explainLines,
                finalRows.size() + " row(s) returned"
        );
    }

    private record ExecutionFrame(List<QueryResult.ColumnInfo> columns, List<RowContext> contexts, List<List<Value>> rows) {}

    private ExecutionFrame executePlanNode(QueryPlan node, Transaction tx, List<Value> params,
                                           long[] examined, AtomicBoolean cancelled, long deadlineNanos) {
        checkLimits(cancelled, deadlineNanos);
        return switch (node) {
            case QueryPlan.ValuesNode ignored -> new ExecutionFrame(
                    List.of(), List.of(RowContext.empty()), List.of(List.of()));
            case QueryPlan.SeqScanNode s -> {
                TableMetadata table = catalog.requireTable(s.tableName());
                List<Tuple> tuples = heap.scanAll(table);
                List<RowContext.BoundColumn> boundCols = RowContext.buildColumns(s.alias(), table.schema(), 0);
                List<RowContext> contexts = new ArrayList<>(tuples.size());
                for (Tuple t : tuples) {
                    checkLimits(cancelled, deadlineNanos);
                    examined[0]++;
                    contexts.add(new RowContext(boundCols, t.values(), t.recordId()));
                }
                yield new ExecutionFrame(toColumnInfo(boundCols), contexts, List.of());
            }
            case QueryPlan.IndexScanNode idxNode -> {
                TableMetadata table = catalog.requireTable(idxNode.tableName());
                IndexMetadata idxMeta = table.indexes().get(idxNode.indexName().toLowerCase(Locale.ROOT));
                BPlusTree tree = heap.openTree(tx, table, idxMeta);
                Value lookupVal = ExpressionEvaluator.evaluate(idxNode.lookupExpr(), RowContext.empty(), params);
                DataType keyType = table.schema().column(table.schema().indexOf(idxNode.columnName())).type();
                byte[] keyBytes = KeyCodec.encodeSingle(keyType, lookupVal);
                List<RecordId> rids = tree.search(keyBytes);

                List<RowContext.BoundColumn> boundCols = RowContext.buildColumns(idxNode.alias(), table.schema(), 0);
                List<RowContext> contexts = new ArrayList<>(rids.size());
                for (RecordId rid : rids) {
                    checkLimits(cancelled, deadlineNanos);
                    Tuple t = heap.fetchByRid(table, rid);
                    if (t != null) {
                        examined[0]++;
                        contexts.add(new RowContext(boundCols, t.values(), rid));
                    }
                }
                yield new ExecutionFrame(toColumnInfo(boundCols), contexts, List.of());
            }
            case QueryPlan.IndexRangeScanNode rNode -> {
                TableMetadata table = catalog.requireTable(rNode.tableName());
                IndexMetadata idxMeta = table.indexes().get(rNode.indexName().toLowerCase(Locale.ROOT));
                BPlusTree tree = heap.openTree(tx, table, idxMeta);
                DataType keyType = table.schema().column(table.schema().indexOf(rNode.columnName())).type();
                byte[] lowBytes = rNode.lowExpr() == null ? null
                        : KeyCodec.encodeSingle(keyType, ExpressionEvaluator.evaluate(rNode.lowExpr(), RowContext.empty(), params));
                byte[] highBytes = rNode.highExpr() == null ? null
                        : KeyCodec.encodeSingle(keyType, ExpressionEvaluator.evaluate(rNode.highExpr(), RowContext.empty(), params));

                List<BPlusTree.Entry> entries = tree.rangeScan(lowBytes, rNode.lowInclusive(), highBytes, rNode.highInclusive());
                List<RowContext.BoundColumn> boundCols = RowContext.buildColumns(rNode.alias(), table.schema(), 0);
                List<RowContext> contexts = new ArrayList<>(entries.size());
                for (BPlusTree.Entry e : entries) {
                    checkLimits(cancelled, deadlineNanos);
                    Tuple t = heap.fetchByRid(table, e.rid());
                    if (t != null) {
                        examined[0]++;
                        contexts.add(new RowContext(boundCols, t.values(), e.rid()));
                    }
                }
                yield new ExecutionFrame(toColumnInfo(boundCols), contexts, List.of());
            }
            case QueryPlan.JoinNode j -> {
                ExecutionFrame leftFrame = executePlanNode(j.left(), tx, params, examined, cancelled, deadlineNanos);
                ExecutionFrame rightFrame = executePlanNode(j.right(), tx, params, examined, cancelled, deadlineNanos);

                TableMetadata rightMeta = catalog.requireTable(j.rightTable());
                List<RowContext.BoundColumn> rightColsTemplate = RowContext.buildColumns(
                        j.rightAlias(), rightMeta.schema(), leftFrame.columns().size());
                List<RowContext.BoundColumn> leftColsTemplate = leftFrame.contexts().isEmpty()
                        ? leftFrame.columns().stream().map(c -> new RowContext.BoundColumn(null, c.name(), c.type(), 0)).toList()
                        : leftFrame.contexts().getFirst().columns();

                List<RowContext.BoundColumn> combined = new ArrayList<>(leftColsTemplate.size() + rightColsTemplate.size());
                combined.addAll(leftColsTemplate);
                for (int i = 0; i < rightColsTemplate.size(); i++) {
                    var rc = rightColsTemplate.get(i);
                    combined.add(new RowContext.BoundColumn(rc.tableAlias(), rc.columnName(), rc.type(), leftColsTemplate.size() + i));
                }

                List<Value> nullRightVals = Collections.nCopies(rightColsTemplate.size(), Value.NullValue.INSTANCE);
                List<RowContext> joined = new ArrayList<>();

                for (RowContext lc : leftFrame.contexts()) {
                    boolean matchedAny = false;
                    for (RowContext rc : rightFrame.contexts()) {
                        checkLimits(cancelled, deadlineNanos);
                        RowContext merged = lc.concat(rc, combined);
                        if (ExpressionEvaluator.isTruthy(j.onCondition(), merged, params)) {
                            joined.add(merged);
                            matchedAny = true;
                        }
                    }
                    if (!matchedAny && j.joinType() == Statement.JoinType.LEFT) {
                        List<Value> vals = new ArrayList<>(lc.values());
                        vals.addAll(nullRightVals);
                        joined.add(new RowContext(combined, vals, lc.primaryRecordId()));
                    }
                }
                yield new ExecutionFrame(toColumnInfo(combined), joined, List.of());
            }
            case QueryPlan.FilterNode f -> {
                ExecutionFrame child = executePlanNode(f.child(), tx, params, examined, cancelled, deadlineNanos);
                List<RowContext> filtered = new ArrayList<>();
                for (RowContext rc : child.contexts()) {
                    checkLimits(cancelled, deadlineNanos);
                    if (ExpressionEvaluator.isTruthy(f.predicate(), rc, params)) {
                        filtered.add(rc);
                    }
                }
                yield new ExecutionFrame(child.columns(), filtered, List.of());
            }
            case QueryPlan.ProjectNode p -> {
                ExecutionFrame child = executePlanNode(p.child(), tx, params, examined, cancelled, deadlineNanos);
                List<Statement.SelectItem> expanded = expandWildcards(p.items(), child.contexts(), child.columns());
                List<RowContext.BoundColumn> baseSchema = child.contexts().isEmpty()
                        ? List.of() : child.contexts().getFirst().columns();
                List<QueryResult.ColumnInfo> outCols = new ArrayList<>(expanded.size());
                List<String> aliases = new ArrayList<>(expanded.size());
                for (int i = 0; i < expanded.size(); i++) {
                    Statement.SelectItem item = expanded.get(i);
                    String name = deriveOutputName(item, i);
                    DataType dtype = ExpressionEvaluator.inferType(item.expression(), baseSchema);
                    outCols.add(new QueryResult.ColumnInfo(name, dtype));
                    aliases.add(name);
                }

                List<List<Value>> outRows = new ArrayList<>(child.contexts().size());
                List<RowContext> outContexts = new ArrayList<>(child.contexts().size());
                for (RowContext rc : child.contexts()) {
                    checkLimits(cancelled, deadlineNanos);
                    List<Value> rowVals = new ArrayList<>(expanded.size());
                    List<RowContext.BoundColumn> outBound = new ArrayList<>(expanded.size());
                    for (int i = 0; i < expanded.size(); i++) {
                        Value v = ExpressionEvaluator.evaluate(expanded.get(i).expression(), rc, params);
                        rowVals.add(v);
                        outBound.add(new RowContext.BoundColumn(null, aliases.get(i), outCols.get(i).type(), i));
                    }
                    outRows.add(rowVals);
                    // Preserve original columns + projected aliases for downstream ORDER BY
                    List<RowContext.BoundColumn> orderBound = new ArrayList<>(rc.columns());
                    List<Value> orderVals = new ArrayList<>(rc.values());
                    for (int i = 0; i < aliases.size(); i++) {
                        int finalIdx = orderBound.size();
                        orderBound.add(new RowContext.BoundColumn("__alias__", aliases.get(i), outCols.get(i).type(), finalIdx));
                        orderVals.add(rowVals.get(i));
                    }
                    outContexts.add(new RowContext(orderBound, orderVals, rc.primaryRecordId()));
                }
                yield new ExecutionFrame(outCols, outContexts, outRows);
            }
            case QueryPlan.AggregateNode a -> executeAggregate(a, tx, params, examined, cancelled, deadlineNanos);
            case QueryPlan.DistinctNode d -> {
                ExecutionFrame child = executePlanNode(d.child(), tx, params, examined, cancelled, deadlineNanos);
                Set<List<Value>> seen = new LinkedHashSet<>();
                List<RowContext> dedupCtx = new ArrayList<>();
                List<List<Value>> dedupRows = new ArrayList<>();
                for (int i = 0; i < child.rows().size(); i++) {
                    if (seen.add(child.rows().get(i))) {
                        dedupRows.add(child.rows().get(i));
                        dedupCtx.add(child.contexts().get(i));
                    }
                }
                yield new ExecutionFrame(child.columns(), dedupCtx, dedupRows);
            }
            case QueryPlan.SortNode s -> {
                ExecutionFrame child = executePlanNode(s.child(), tx, params, examined, cancelled, deadlineNanos);
                List<Integer> order = new ArrayList<>(child.rows().size());
                for (int i = 0; i < child.rows().size(); i++) order.add(i);

                order.sort((idxA, idxB) -> {
                    RowContext ctxA = child.contexts().get(idxA);
                    RowContext ctxB = child.contexts().get(idxB);
                    for (Statement.OrderByItem ob : s.orderBy()) {
                        Value va = evaluateOrderExpr(ob.expression(), ctxA, params);
                        Value vb = evaluateOrderExpr(ob.expression(), ctxB, params);
                        int cmp = va.compareTo(vb);
                        if (cmp != 0) {
                            return ob.ascending() ? cmp : -cmp;
                        }
                    }
                    return 0;
                });

                List<RowContext> sortedCtx = new ArrayList<>(order.size());
                List<List<Value>> sortedRows = new ArrayList<>(order.size());
                for (int idx : order) {
                    sortedCtx.add(child.contexts().get(idx));
                    sortedRows.add(child.rows().get(idx));
                }
                yield new ExecutionFrame(child.columns(), sortedCtx, sortedRows);
            }
            case QueryPlan.LimitOffsetNode l -> {
                ExecutionFrame child = executePlanNode(l.child(), tx, params, examined, cancelled, deadlineNanos);
                int off = l.offset() == null ? 0 : Math.max(0, l.offset());
                int lim = l.limit() == null ? child.rows().size() : Math.max(0, l.limit());
                int from = Math.min(off, child.rows().size());
                int to = Math.min(from + lim, child.rows().size());
                yield new ExecutionFrame(
                        child.columns(),
                        child.contexts().subList(from, to),
                        child.rows().subList(from, to));
            }
        };
    }

    private ExecutionFrame executeAggregate(QueryPlan.AggregateNode aggNode, Transaction tx, List<Value> params,
                                            long[] examined, AtomicBoolean cancelled, long deadlineNanos) {
        ExecutionFrame child = executePlanNode(aggNode.child(), tx, params, examined, cancelled, deadlineNanos);
        Map<List<Value>, List<RowContext>> groups = new LinkedHashMap<>();

        if (aggNode.groupBy().isEmpty()) {
            groups.put(List.of(), child.contexts());
        } else {
            for (RowContext rc : child.contexts()) {
                checkLimits(cancelled, deadlineNanos);
                List<Value> key = new ArrayList<>(aggNode.groupBy().size());
                for (Expression ge : aggNode.groupBy()) {
                    key.add(ExpressionEvaluator.evaluate(ge, rc, params));
                }
                groups.computeIfAbsent(key, k -> new ArrayList<>()).add(rc);
            }
        }

        List<RowContext.BoundColumn> baseCols = child.contexts().isEmpty()
                ? List.of() : child.contexts().getFirst().columns();
        List<QueryResult.ColumnInfo> outCols = new ArrayList<>(aggNode.selectItems().size());
        List<String> aliases = new ArrayList<>(aggNode.selectItems().size());
        for (int i = 0; i < aggNode.selectItems().size(); i++) {
            Statement.SelectItem item = aggNode.selectItems().get(i);
            String name = deriveOutputName(item, i);
            DataType dtype = item.wildcard() ? DataType.VARCHAR : ExpressionEvaluator.inferType(item.expression(), baseCols);
            outCols.add(new QueryResult.ColumnInfo(name, dtype));
            aliases.add(name);
        }

        List<List<Value>> outRows = new ArrayList<>();
        List<RowContext> outContexts = new ArrayList<>();

        for (var entry : groups.entrySet()) {
            List<RowContext> groupRows = entry.getValue();
            if (aggNode.having() != null) {
                Value hv = evalAggregateExpr(aggNode.having(), groupRows, params);
                if (hv.isNull() || !(hv instanceof Value.BooleanValue b && b.value())) {
                    continue;
                }
            }
            List<Value> rowVals = new ArrayList<>(aggNode.selectItems().size());
            for (int i = 0; i < aggNode.selectItems().size(); i++) {
                Statement.SelectItem item = aggNode.selectItems().get(i);
                Value val = evalAggregateExpr(item.expression(), groupRows, params);
                rowVals.add(val);
            }
            outRows.add(rowVals);
            List<RowContext.BoundColumn> bound = new ArrayList<>();
            List<Value> ctxVals = new ArrayList<>();
            if (!groupRows.isEmpty()) {
                RowContext rep = groupRows.getFirst();
                bound.addAll(rep.columns());
                ctxVals.addAll(rep.values());
            }
            for (int i = 0; i < aliases.size(); i++) {
                bound.add(new RowContext.BoundColumn("__alias__", aliases.get(i), outCols.get(i).type(), bound.size()));
                ctxVals.add(rowVals.get(i));
            }
            outContexts.add(new RowContext(bound, ctxVals, RecordId.INVALID));
        }

        return new ExecutionFrame(outCols, outContexts, outRows);
    }

    private Value evalAggregateExpr(Expression expr, List<RowContext> groupRows, List<Value> params) {
        return switch (expr) {
            case Expression.FunctionCallExpr fn when ExpressionEvaluator.isAggregateName(fn.name()) ->
                    evalAggregateFunction(fn, groupRows, params);
            case Expression.BinaryExpr b -> {
                Value l = evalAggregateExpr(b.left(), groupRows, params);
                Value r = evalAggregateExpr(b.right(), groupRows, params);
                if (l.isNull() || r.isNull()) yield Value.NullValue.INSTANCE;
                yield ExpressionEvaluator.evaluate(
                        new Expression.BinaryExpr(new Expression.LiteralExpr(l), b.op(), new Expression.LiteralExpr(r)),
                        RowContext.empty(), params);
            }
            case Expression.UnaryExpr u -> {
                Value op = evalAggregateExpr(u.operand(), groupRows, params);
                yield ExpressionEvaluator.evaluate(
                        new Expression.UnaryExpr(u.op(), new Expression.LiteralExpr(op)),
                        RowContext.empty(), params);
            }
            default -> {
                RowContext rep = groupRows.isEmpty() ? RowContext.empty() : groupRows.getFirst();
                yield ExpressionEvaluator.evaluate(expr, rep, params);
            }
        };
    }

    private Value evalAggregateFunction(Expression.FunctionCallExpr fn, List<RowContext> groupRows, List<Value> params) {
        if ("COUNT".equals(fn.name()) && fn.starArg()) {
            return new Value.BigIntValue(groupRows.size());
        }
        List<Value> nonNullVals = new ArrayList<>();
        for (RowContext rc : groupRows) {
            Value v = ExpressionEvaluator.evaluate(fn.args().getFirst(), rc, params);
            if (!v.isNull()) {
                nonNullVals.add(v);
            }
        }
        if (fn.distinct()) {
            nonNullVals = new ArrayList<>(new LinkedHashSet<>(nonNullVals));
        }
        return switch (fn.name()) {
            case "COUNT" -> new Value.BigIntValue(nonNullVals.size());
            case "MIN" -> nonNullVals.stream().min(Value::compareTo).orElse(Value.NullValue.INSTANCE);
            case "MAX" -> nonNullVals.stream().max(Value::compareTo).orElse(Value.NullValue.INSTANCE);
            case "SUM" -> {
                if (nonNullVals.isEmpty()) yield Value.NullValue.INSTANCE;
                boolean hasDouble = nonNullVals.stream().anyMatch(v -> v instanceof Value.DoubleValue);
                if (hasDouble) {
                    double sum = nonNullVals.stream().mapToDouble(v -> ((Number) v.toJavaObject()).doubleValue()).sum();
                    yield new Value.DoubleValue(sum);
                }
                long sum = nonNullVals.stream().mapToLong(v -> ((Number) v.toJavaObject()).longValue()).sum();
                yield new Value.BigIntValue(sum);
            }
            case "AVG" -> {
                if (nonNullVals.isEmpty()) yield Value.NullValue.INSTANCE;
                double sum = nonNullVals.stream().mapToDouble(v -> ((Number) v.toJavaObject()).doubleValue()).sum();
                yield new Value.DoubleValue(sum / nonNullVals.size());
            }
            default -> throw new JupiException.SemanticException("Unknown aggregate function: " + fn.name());
        };
    }

    private static Value evaluateOrderExpr(Expression expr, RowContext ctx, List<Value> params) {
        if (expr instanceof Expression.ColumnRefExpr col && col.qualifier() == null) {
            // Prefer projected alias if available, otherwise underlying table column
            for (int i = ctx.columns().size() - 1; i >= 0; i--) {
                var bc = ctx.columns().get(i);
                if (bc.columnName().equalsIgnoreCase(col.columnName())) {
                    return ctx.values().get(i);
                }
            }
        }
        return ExpressionEvaluator.evaluate(expr, ctx, params);
    }

    private static List<Statement.SelectItem> expandWildcards(
            List<Statement.SelectItem> items, List<RowContext> contexts, List<QueryResult.ColumnInfo> childCols) {
        List<Statement.SelectItem> expanded = new ArrayList<>();
        for (Statement.SelectItem item : items) {
            if (!item.wildcard()) {
                expanded.add(item);
                continue;
            }
            if (contexts.isEmpty()) {
                for (QueryResult.ColumnInfo ci : childCols) {
                    expanded.add(new Statement.SelectItem(
                            new Expression.ColumnRefExpr(null, ci.name()), ci.name(), false, null));
                }
            } else {
                for (RowContext.BoundColumn bc : contexts.getFirst().columns()) {
                    if (item.wildcardQualifier() == null
                            || (bc.tableAlias() != null && bc.tableAlias().equalsIgnoreCase(item.wildcardQualifier()))) {
                        expanded.add(new Statement.SelectItem(
                                new Expression.ColumnRefExpr(bc.tableAlias(), bc.columnName()),
                                bc.columnName(), false, null));
                    }
                }
            }
        }
        return expanded;
    }

    private static String deriveOutputName(Statement.SelectItem item, int idx) {
        if (item.alias() != null) return item.alias();
        if (item.expression() instanceof Expression.ColumnRefExpr c) return c.columnName();
        if (item.expression() instanceof Expression.FunctionCallExpr f) return f.name().toLowerCase(Locale.ROOT);
        return "col_" + (idx + 1);
    }

    private static List<QueryResult.ColumnInfo> toColumnInfo(List<RowContext.BoundColumn> cols) {
        return cols.stream().map(c -> new QueryResult.ColumnInfo(c.columnName(), c.type())).toList();
    }

    private static String findIndexUsed(QueryPlan plan) {
        return switch (plan) {
            case QueryPlan.IndexScanNode i -> i.indexName();
            case QueryPlan.IndexRangeScanNode r -> r.indexName();
            case QueryPlan.FilterNode f -> findIndexUsed(f.child());
            case QueryPlan.ProjectNode p -> findIndexUsed(p.child());
            case QueryPlan.DistinctNode d -> findIndexUsed(d.child());
            case QueryPlan.SortNode s -> findIndexUsed(s.child());
            case QueryPlan.LimitOffsetNode l -> findIndexUsed(l.child());
            case QueryPlan.AggregateNode a -> findIndexUsed(a.child());
            case QueryPlan.JoinNode j -> findIndexUsed(j.left());
            default -> null;
        };
    }

    private static void checkLimits(AtomicBoolean cancelled, long deadlineNanos) {
        if (cancelled != null && cancelled.get()) {
            throw new JupiException.ResourceLimitException("Query cancelled");
        }
        if (System.nanoTime() > deadlineNanos) {
            throw new JupiException.ResourceLimitException("Query execution timed out");
        }
    }

    private static double elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000.0;
    }

    private static long estimateMemoryBytes(List<List<Value>> rows) {
        return Math.max(64L, rows.size() * 128L);
    }
}
