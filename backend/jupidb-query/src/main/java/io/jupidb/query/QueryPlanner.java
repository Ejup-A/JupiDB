package io.jupidb.query;

import io.jupidb.catalog.IndexMetadata;
import io.jupidb.catalog.SystemCatalog;
import io.jupidb.catalog.TableMetadata;
import io.jupidb.sql.Expression;
import io.jupidb.sql.Statement;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Rule- and cardinality-aware Query Planner selecting IndexScan / IndexRangeScan vs SeqScan
 * and constructing a physical operator pipeline.
 */
public final class QueryPlanner {
    private final SystemCatalog catalog;

    public QueryPlanner(SystemCatalog catalog) {
        this.catalog = catalog;
    }

    public QueryPlan plan(Statement.SelectStmt stmt) {
        if (stmt.fromTable() == null) {
            return new QueryPlan.ProjectNode(new QueryPlan.ValuesNode(), stmt.items(), 1);
        }

        TableMetadata baseTable = catalog.requireTable(stmt.fromTable());
        String baseAlias = stmt.fromAlias() != null ? stmt.fromAlias() : baseTable.name();

        QueryPlan current = planBaseScan(baseTable, baseAlias, stmt.where(), stmt.joins().isEmpty());

        for (Statement.JoinClause join : stmt.joins()) {
            TableMetadata rightMeta = catalog.requireTable(join.tableName());
            String rightAlias = join.alias() != null ? join.alias() : rightMeta.name();
            QueryPlan rightScan = new QueryPlan.SeqScanNode(rightMeta.name(), rightAlias, rightMeta.rowCount());
            long est = Math.max(1, (current.estimatedRows() * Math.max(1, rightMeta.rowCount())) / 10);
            current = new QueryPlan.JoinNode(
                    join.type(), current, rightScan, rightMeta.name(), rightAlias, join.onCondition(), est);
        }

        if (stmt.where() != null) {
            // Keep full FilterNode above join/scan for residual predicates
            long est = Math.max(1, current.estimatedRows() / 3);
            current = new QueryPlan.FilterNode(current, stmt.where(), est);
        }

        boolean hasAggregates = !stmt.groupBy().isEmpty()
                || stmt.having() != null
                || stmt.items().stream().anyMatch(i -> !i.wildcard() && ExpressionEvaluator.containsAggregate(i.expression()));

        if (hasAggregates) {
            long est = stmt.groupBy().isEmpty() ? 1 : Math.max(1, current.estimatedRows() / 4);
            current = new QueryPlan.AggregateNode(current, stmt.groupBy(), stmt.items(), stmt.having(), est);
        } else {
            current = new QueryPlan.ProjectNode(current, stmt.items(), current.estimatedRows());
        }

        if (stmt.distinct()) {
            current = new QueryPlan.DistinctNode(current, current.estimatedRows());
        }

        if (!stmt.orderBy().isEmpty()) {
            current = new QueryPlan.SortNode(current, stmt.orderBy(), current.estimatedRows());
        }

        if (stmt.limit() != null || stmt.offset() != null) {
            long est = stmt.limit() != null ? Math.min(current.estimatedRows(), stmt.limit()) : current.estimatedRows();
            current = new QueryPlan.LimitOffsetNode(current, stmt.limit(), stmt.offset(), est);
        }

        return current;
    }

    private QueryPlan planBaseScan(TableMetadata table, String alias, Expression where, boolean singleTable) {
        if (where == null || !singleTable || table.indexes().isEmpty()) {
            return new QueryPlan.SeqScanNode(table.name(), alias, table.rowCount());
        }

        List<Expression> conjuncts = flattenAnd(where);

        // 1. Prefer exact equality on a unique/primary index, then any single-column index
        for (Expression pred : conjuncts) {
            if (pred instanceof Expression.BinaryExpr bin && bin.op() == Expression.BinaryOp.EQ) {
                Optional<QueryPlan> idxPlan = matchEquality(table, alias, bin.left(), bin.right());
                if (idxPlan.isPresent()) return idxPlan.get();
                idxPlan = matchEquality(table, alias, bin.right(), bin.left());
                if (idxPlan.isPresent()) return idxPlan.get();
            }
        }

        // 2. Check range predicates (>, >=, <, <=, BETWEEN)
        for (Expression pred : conjuncts) {
            if (pred instanceof Expression.BetweenExpr btw && !btw.negated()
                    && btw.target() instanceof Expression.ColumnRefExpr col
                    && matchesTable(col, table.name(), alias)) {
                Optional<IndexMetadata> idx = findLeadingIndex(table, col.columnName());
                if (idx.isPresent()) {
                    long est = Math.max(1, table.rowCount() / 5);
                    return new QueryPlan.IndexRangeScanNode(
                            table.name(), alias, idx.get().name(), col.columnName(),
                            btw.low(), true, btw.high(), true, est);
                }
            }
            if (pred instanceof Expression.BinaryExpr bin
                    && (bin.op() == Expression.BinaryOp.GT || bin.op() == Expression.BinaryOp.GTE
                    || bin.op() == Expression.BinaryOp.LT || bin.op() == Expression.BinaryOp.LTE)) {
                if (bin.left() instanceof Expression.ColumnRefExpr col
                        && isConstantOrParam(bin.right())
                        && matchesTable(col, table.name(), alias)) {
                    Optional<IndexMetadata> idx = findLeadingIndex(table, col.columnName());
                    if (idx.isPresent()) {
                        long est = Math.max(1, table.rowCount() / 4);
                        boolean isLow = bin.op() == Expression.BinaryOp.GT || bin.op() == Expression.BinaryOp.GTE;
                        return new QueryPlan.IndexRangeScanNode(
                                table.name(), alias, idx.get().name(), col.columnName(),
                                isLow ? bin.right() : null, bin.op() == Expression.BinaryOp.GTE,
                                isLow ? null : bin.right(), bin.op() == Expression.BinaryOp.LTE,
                                est);
                    }
                }
            }
        }

        return new QueryPlan.SeqScanNode(table.name(), alias, table.rowCount());
    }

    private Optional<QueryPlan> matchEquality(TableMetadata table, String alias, Expression left, Expression right) {
        if (left instanceof Expression.ColumnRefExpr col && isConstantOrParam(right)
                && matchesTable(col, table.name(), alias)) {
            Optional<IndexMetadata> idx = findLeadingIndex(table, col.columnName());
            if (idx.isPresent()) {
                long est = idx.get().unique() ? 1 : Math.max(1, table.rowCount() / 10);
                return Optional.of(new QueryPlan.IndexScanNode(
                        table.name(), alias, idx.get().name(), col.columnName(), right, est));
            }
        }
        return Optional.empty();
    }

    private static Optional<IndexMetadata> findLeadingIndex(TableMetadata table, String colName) {
        IndexMetadata fallback = null;
        for (IndexMetadata idx : table.indexes().values()) {
            if (idx.columnNames().size() == 1 && idx.columnNames().getFirst().equalsIgnoreCase(colName)) {
                if (idx.unique()) return Optional.of(idx);
                fallback = idx;
            }
        }
        return Optional.ofNullable(fallback);
    }

    private static boolean matchesTable(Expression.ColumnRefExpr col, String tableName, String alias) {
        return col.qualifier() == null
                || col.qualifier().equalsIgnoreCase(tableName)
                || col.qualifier().equalsIgnoreCase(alias);
    }

    private static boolean isConstantOrParam(Expression e) {
        return e instanceof Expression.LiteralExpr || e instanceof Expression.ParameterExpr;
    }

    private static List<Expression> flattenAnd(Expression expr) {
        List<Expression> out = new ArrayList<>();
        if (expr instanceof Expression.BinaryExpr b && b.op() == Expression.BinaryOp.AND) {
            out.addAll(flattenAnd(b.left()));
            out.addAll(flattenAnd(b.right()));
        } else {
            out.add(expr);
        }
        return out;
    }
}
