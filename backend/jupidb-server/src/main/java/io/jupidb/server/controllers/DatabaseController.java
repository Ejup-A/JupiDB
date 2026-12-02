package io.jupidb.server.controllers;

import io.jupidb.btree.BTreeStructureSnapshot;
import io.jupidb.catalog.IndexMetadata;
import io.jupidb.catalog.TableMetadata;
import io.jupidb.core.*;
import io.jupidb.engine.AuthManager;
import io.jupidb.engine.JupiDatabaseInstance;
import io.jupidb.engine.JupiSession;
import io.jupidb.query.QueryResult;
import io.jupidb.server.ApiDtos;
import io.jupidb.server.BearerAuthFilter;
import io.jupidb.server.JupiEngineService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

@RestController
@RequestMapping("/api/v1/databases")
public class DatabaseController {
    private final JupiEngineService service;

    public DatabaseController(JupiEngineService service) {
        this.service = service;
    }

    @GetMapping
    public List<Map<String, Object>> listDatabases() {
        return service.engine().listDatabaseNames().stream().map(name -> {
            JupiDatabaseInstance db = service.requireDb(name);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", db.name());
            m.put("tableCount", db.catalog().listTables().size());
            m.put("sizeBytes", db.sizeBytes());
            m.put("totalPages", db.diskManager().totalPages());
            m.put("currentLsn", db.walManager().status().currentLsn());
            return m;
        }).toList();
    }

    @PostMapping
    public Map<String, Object> createDatabase(
            HttpServletRequest request,
            @Valid @RequestBody ApiDtos.CreateDatabaseRequest req) {
        BearerAuthFilter.requireRole(request, AuthManager.Role.ADMIN);
        JupiDatabaseInstance db = service.engine().createDatabase(req.name(), false);
        return Map.of("name", db.name(), "created", true);
    }

    @DeleteMapping("/{db}")
    public Map<String, Object> dropDatabase(HttpServletRequest request, @PathVariable String db) {
        BearerAuthFilter.requireRole(request, AuthManager.Role.ADMIN);
        service.engine().dropDatabase(db, false);
        return Map.of("name", db, "dropped", true);
    }

    @GetMapping("/{db}/tables")
    public List<Map<String, Object>> listTables(@PathVariable String db) {
        JupiDatabaseInstance inst = service.requireDb(db);
        return inst.catalog().listTables().stream().map(DatabaseController::serializeTableSummary).toList();
    }

    @GetMapping("/{db}/tables/{table}")
    public Map<String, Object> getTable(@PathVariable String db, @PathVariable String table) {
        JupiDatabaseInstance inst = service.requireDb(db);
        return serializeTableSummary(inst.catalog().requireTable(table));
    }

    @PostMapping("/{db}/tables")
    public Map<String, Object> createTable(
            HttpServletRequest request,
            @PathVariable String db,
            @Valid @RequestBody ApiDtos.CreateTableRequest req) {
        BearerAuthFilter.requireRole(request, AuthManager.Role.ADMIN, AuthManager.Role.READ_WRITE);
        AuthManager.SessionToken token = BearerAuthFilter.requireSession(request);

        StringBuilder ddl = new StringBuilder("CREATE TABLE ").append(req.name()).append(" (");
        for (int i = 0; i < req.columns().size(); i++) {
            ApiDtos.ColumnSpec c = req.columns().get(i);
            if (i > 0) ddl.append(", ");
            DataType dt = DataType.fromSqlName(c.type());
            ddl.append(c.name()).append(' ').append(dt.name());
            if (dt == DataType.VARCHAR && c.maxLength() != null && c.maxLength() > 0) {
                ddl.append('(').append(c.maxLength()).append(')');
            }
            if (c.primaryKey()) ddl.append(" PRIMARY KEY");
            if (!c.nullable() && !c.primaryKey()) ddl.append(" NOT NULL");
            if (c.unique() && !c.primaryKey()) ddl.append(" UNIQUE");
            if (c.defaultValue() != null && !c.defaultValue().isBlank()) {
                if (dt == DataType.VARCHAR) {
                    ddl.append(" DEFAULT '").append(c.defaultValue().replace("'", "''")).append('\'');
                } else {
                    ddl.append(" DEFAULT ").append(c.defaultValue());
                }
            }
        }
        ddl.append(')');

        try (JupiSession session = service.createPersistentSession(token, db)) {
            service.engine().executeSql(session, ddl.toString(), List.of(), new AtomicBoolean(false));
        }
        return serializeTableSummary(service.requireDb(db).catalog().requireTable(req.name()));
    }

    @DeleteMapping("/{db}/tables/{table}")
    public Map<String, Object> dropTable(
            HttpServletRequest request,
            @PathVariable String db,
            @PathVariable String table) {
        BearerAuthFilter.requireRole(request, AuthManager.Role.ADMIN, AuthManager.Role.READ_WRITE);
        AuthManager.SessionToken token = BearerAuthFilter.requireSession(request);
        if (!table.matches("[a-zA-Z_][a-zA-Z0-9_]{0,63}")) {
            throw new JupiException.SemanticException("Invalid table name");
        }
        try (JupiSession session = service.createPersistentSession(token, db)) {
            service.engine().executeSql(session, "DROP TABLE " + table, List.of(), new AtomicBoolean(false));
        }
        return Map.of("table", table, "dropped", true);
    }

    @GetMapping("/{db}/tables/{table}/rows")
    public Map<String, Object> browseRows(
            @PathVariable String db,
            @PathVariable String table,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int pageSize,
            @RequestParam(required = false) String sortBy,
            @RequestParam(defaultValue = "asc") String sortDir,
            @RequestParam(required = false) String search) {
        JupiDatabaseInstance inst = service.requireDb(db);
        TableMetadata meta = inst.catalog().requireTable(table);
        RecordSchema schema = meta.schema();

        List<Tuple> tuples = inst.executor().heapAccess().scanAll(meta);
        String needle = (search == null || search.isBlank()) ? null : search.toLowerCase(Locale.ROOT);
        if (needle != null) {
            tuples = tuples.stream().filter(t -> {
                for (Value v : t.values()) {
                    if (!v.isNull() && v.displayString().toLowerCase(Locale.ROOT).contains(needle)) {
                        return true;
                    }
                }
                return false;
            }).toList();
        } else {
            tuples = new ArrayList<>(tuples);
        }

        if (sortBy != null && !sortBy.isBlank()) {
            int sortIdx = schema.indexOf(sortBy);
            if (sortIdx >= 0) {
                boolean asc = !"desc".equalsIgnoreCase(sortDir);
                tuples.sort((a, b) -> {
                    int cmp = a.get(sortIdx).compareTo(b.get(sortIdx));
                    return asc ? cmp : -cmp;
                });
            }
        }

        int safePageSize = Math.min(200, Math.max(1, pageSize));
        int safePage = Math.max(0, page);
        int totalRows = tuples.size();
        int from = Math.min(safePage * safePageSize, totalRows);
        int to = Math.min(from + safePageSize, totalRows);

        List<Map<String, Object>> rowMaps = new ArrayList<>(to - from);
        for (Tuple t : tuples.subList(from, to)) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("__rid", t.recordId().pageId() + ":" + t.recordId().slotIndex());
            for (int i = 0; i < schema.size(); i++) {
                row.put(schema.column(i).name(), JupiEngineService.toJsonValue(t.get(i)));
            }
            rowMaps.add(row);
        }

        List<Map<String, Object>> cols = schema.columns().stream().map(c -> {
            Map<String, Object> cm = new LinkedHashMap<>();
            cm.put("name", c.name());
            cm.put("type", c.type().name());
            cm.put("nullable", c.nullable());
            cm.put("primaryKey", c.primaryKey());
            cm.put("unique", c.unique());
            return cm;
        }).toList();

        return Map.of(
                "table", meta.name(),
                "columns", cols,
                "rows", rowMaps,
                "totalRows", totalRows,
                "page", safePage,
                "pageSize", safePageSize,
                "totalPages", (int) Math.ceil((double) totalRows / safePageSize)
        );
    }

    @PostMapping("/{db}/tables/{table}/rows")
    public Map<String, Object> insertRow(
            HttpServletRequest request,
            @PathVariable String db,
            @PathVariable String table,
            @Valid @RequestBody ApiDtos.RowMutationRequest req) {
        BearerAuthFilter.requireRole(request, AuthManager.Role.ADMIN, AuthManager.Role.READ_WRITE);
        AuthManager.SessionToken token = BearerAuthFilter.requireSession(request);
        JupiDatabaseInstance inst = service.requireDb(db);
        TableMetadata meta = inst.catalog().requireTable(table);

        List<String> colNames = new ArrayList<>();
        List<String> placeholders = new ArrayList<>();
        List<Value> params = new ArrayList<>();
        for (ColumnDefinition col : meta.schema().columns()) {
            if (req.values() != null && req.values().containsKey(col.name())) {
                colNames.add(col.name());
                placeholders.add("?");
                params.add(JupiEngineService.toTypedValue(req.values().get(col.name()), col.type()));
            }
        }
        if (colNames.isEmpty()) {
            throw new JupiException.SemanticException("No valid column values supplied");
        }
        String sql = "INSERT INTO " + meta.name() + " (" + String.join(", ", colNames)
                + ") VALUES (" + String.join(", ", placeholders) + ")";
        try (JupiSession session = service.createPersistentSession(token, db)) {
            QueryResult res = service.engine().executeSql(session, sql, params, new AtomicBoolean(false));
            return Map.of("affectedRows", res.affectedRows(), "message", res.message());
        }
    }

    @PutMapping("/{db}/tables/{table}/rows")
    public Map<String, Object> updateRow(
            HttpServletRequest request,
            @PathVariable String db,
            @PathVariable String table,
            @Valid @RequestBody ApiDtos.RowUpdateRequest req) {
        BearerAuthFilter.requireRole(request, AuthManager.Role.ADMIN, AuthManager.Role.READ_WRITE);
        AuthManager.SessionToken token = BearerAuthFilter.requireSession(request);
        JupiDatabaseInstance inst = service.requireDb(db);
        TableMetadata meta = inst.catalog().requireTable(table);

        if (req.key() == null || req.key().isEmpty() || req.values() == null || req.values().isEmpty()) {
            throw new JupiException.SemanticException("Both key and values maps are required");
        }

        List<String> sets = new ArrayList<>();
        List<Value> params = new ArrayList<>();
        for (var entry : req.values().entrySet()) {
            ColumnDefinition col = meta.schema().findColumn(entry.getKey())
                    .orElseThrow(() -> new JupiException.SemanticException("Unknown column: " + entry.getKey()));
            sets.add(col.name() + " = ?");
            params.add(JupiEngineService.toTypedValue(entry.getValue(), col.type()));
        }

        List<String> wheres = new ArrayList<>();
        for (var entry : req.key().entrySet()) {
            ColumnDefinition col = meta.schema().findColumn(entry.getKey())
                    .orElseThrow(() -> new JupiException.SemanticException("Unknown key column: " + entry.getKey()));
            if (entry.getValue() == null) {
                wheres.add(col.name() + " IS NULL");
            } else {
                wheres.add(col.name() + " = ?");
                params.add(JupiEngineService.toTypedValue(entry.getValue(), col.type()));
            }
        }

        String sql = "UPDATE " + meta.name() + " SET " + String.join(", ", sets)
                + " WHERE " + String.join(" AND ", wheres);
        try (JupiSession session = service.createPersistentSession(token, db)) {
            QueryResult res = service.engine().executeSql(session, sql, params, new AtomicBoolean(false));
            return Map.of("affectedRows", res.affectedRows(), "message", res.message());
        }
    }

    @DeleteMapping("/{db}/tables/{table}/rows")
    public Map<String, Object> deleteRow(
            HttpServletRequest request,
            @PathVariable String db,
            @PathVariable String table,
            @Valid @RequestBody ApiDtos.RowDeleteRequest req) {
        BearerAuthFilter.requireRole(request, AuthManager.Role.ADMIN, AuthManager.Role.READ_WRITE);
        AuthManager.SessionToken token = BearerAuthFilter.requireSession(request);
        JupiDatabaseInstance inst = service.requireDb(db);
        TableMetadata meta = inst.catalog().requireTable(table);

        if (req.key() == null || req.key().isEmpty()) {
            throw new JupiException.SemanticException("Key criteria map is required");
        }

        List<String> wheres = new ArrayList<>();
        List<Value> params = new ArrayList<>();
        for (var entry : req.key().entrySet()) {
            ColumnDefinition col = meta.schema().findColumn(entry.getKey())
                    .orElseThrow(() -> new JupiException.SemanticException("Unknown key column: " + entry.getKey()));
            if (entry.getValue() == null) {
                wheres.add(col.name() + " IS NULL");
            } else {
                wheres.add(col.name() + " = ?");
                params.add(JupiEngineService.toTypedValue(entry.getValue(), col.type()));
            }
        }

        String sql = "DELETE FROM " + meta.name() + " WHERE " + String.join(" AND ", wheres);
        try (JupiSession session = service.createPersistentSession(token, db)) {
            QueryResult res = service.engine().executeSql(session, sql, params, new AtomicBoolean(false));
            return Map.of("affectedRows", res.affectedRows(), "message", res.message());
        }
    }

    @GetMapping("/{db}/indexes")
    public List<IndexMetadata> listIndexes(@PathVariable String db) {
        JupiDatabaseInstance inst = service.requireDb(db);
        List<IndexMetadata> all = new ArrayList<>();
        for (TableMetadata tm : inst.catalog().listTables()) {
            all.addAll(tm.indexes().values());
        }
        return all;
    }

    @PostMapping("/{db}/indexes")
    public Map<String, Object> createIndex(
            HttpServletRequest request,
            @PathVariable String db,
            @Valid @RequestBody ApiDtos.CreateIndexRequest req) {
        BearerAuthFilter.requireRole(request, AuthManager.Role.ADMIN, AuthManager.Role.READ_WRITE);
        AuthManager.SessionToken token = BearerAuthFilter.requireSession(request);
        if (!req.tableName().matches("[a-zA-Z_][a-zA-Z0-9_]{0,63}")) {
            throw new JupiException.SemanticException("Invalid table name");
        }
        for (String col : req.columns()) {
            if (!col.matches("[a-zA-Z_][a-zA-Z0-9_]{0,63}")) {
                throw new JupiException.SemanticException("Invalid column name: " + col);
            }
        }
        String sql = "CREATE " + (req.unique() ? "UNIQUE " : "") + "INDEX " + req.indexName()
                + " ON " + req.tableName() + " (" + String.join(", ", req.columns()) + ")";
        try (JupiSession session = service.createPersistentSession(token, db)) {
            QueryResult res = service.engine().executeSql(session, sql, List.of(), new AtomicBoolean(false));
            return Map.of("indexName", req.indexName(), "message", res.message());
        }
    }

    @DeleteMapping("/{db}/indexes/{indexName}")
    public Map<String, Object> dropIndex(
            HttpServletRequest request,
            @PathVariable String db,
            @PathVariable String indexName) {
        BearerAuthFilter.requireRole(request, AuthManager.Role.ADMIN, AuthManager.Role.READ_WRITE);
        AuthManager.SessionToken token = BearerAuthFilter.requireSession(request);
        if (!indexName.matches("[a-zA-Z_][a-zA-Z0-9_]{0,63}")) {
            throw new JupiException.SemanticException("Invalid index name");
        }
        try (JupiSession session = service.createPersistentSession(token, db)) {
            QueryResult res = service.engine().executeSql(session, "DROP INDEX " + indexName, List.of(), new AtomicBoolean(false));
            return Map.of("indexName", indexName, "message", res.message());
        }
    }

    @GetMapping("/{db}/tables/{table}/indexes/{indexName}/tree")
    public BTreeStructureSnapshot inspectIndexTree(
            @PathVariable String db,
            @PathVariable String table,
            @PathVariable String indexName,
            @RequestParam(defaultValue = "200") int maxNodes) {
        JupiDatabaseInstance inst = service.requireDb(db);
        return inst.inspectIndex(table, indexName, Math.min(500, Math.max(10, maxNodes)));
    }

    private static Map<String, Object> serializeTableSummary(TableMetadata tm) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", tm.name());
        m.put("rowCount", tm.rowCount());
        m.put("schemaVersion", tm.schemaVersion());
        m.put("firstHeapPageId", tm.firstHeapPageId());
        m.put("lastHeapPageId", tm.lastHeapPageId());
        m.put("createdAtMs", tm.createdAtMs());
        m.put("columns", tm.schema().columns().stream().map(c -> {
            Map<String, Object> cm = new LinkedHashMap<>();
            cm.put("name", c.name());
            cm.put("type", c.type().name());
            cm.put("nullable", c.nullable());
            cm.put("primaryKey", c.primaryKey());
            cm.put("unique", c.unique());
            cm.put("defaultValue", c.defaultValue().isNull() ? null : c.defaultValue().displayString());
            return cm;
        }).toList());
        m.put("indexes", new ArrayList<>(tm.indexes().values()));
        return m;
    }
}
