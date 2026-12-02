package io.jupidb.engine;

import io.jupidb.core.DataType;
import io.jupidb.core.DatabaseConfig;
import io.jupidb.core.JupiException;
import io.jupidb.core.Value;
import io.jupidb.query.QueryResult;
import io.jupidb.sql.Parser;
import io.jupidb.sql.Statement;
import io.jupidb.tx.IsolationLevel;
import io.jupidb.tx.Transaction;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Top-level standalone JupiDB Embedded Engine managing multiple persistent databases,
 * sessions, RBAC, WAL recovery, runtime configuration, and real telemetry.
 * Zero dependency on Spring or HTTP.
 */
public final class JupiEngine implements AutoCloseable {
    public static final String ENGINE_VERSION = "0.1.0";
    public static final String DEFAULT_DATABASE = "default";

    public record SessionSnapshot(
            String sessionId,
            String username,
            String role,
            String currentDatabase,
            Long activeTxId,
            long connectedAtMs,
            String lastStatement
    ) {}

    public record RuntimeSettings(
            int pageSize,
            int bufferPoolPages,
            long walSegmentMaxBytes,
            boolean syncOnCommit,
            long lockTimeoutMs,
            long queryTimeoutMs,
            int maxQueryRows,
            int maxConnections
    ) {}

    private final Path dataDir;
    private final Path databasesDir;
    private final Path configFile;
    private volatile DatabaseConfig config;
    private final EngineEventLog eventLog = new EngineEventLog();
    private final AuthManager authManager;
    private final Map<String, JupiDatabaseInstance> databases = new ConcurrentHashMap<>();
    private final Map<String, JupiSession> sessions = new ConcurrentHashMap<>();
    private final AtomicLong sessionSeq = new AtomicLong(1);
    private final long startedAtMs = System.currentTimeMillis();

    public JupiEngine(DatabaseConfig initialConfig) {
        this(initialConfig, System.getenv("JUPIDB_ADMIN_PASSWORD"));
    }

    public JupiEngine(DatabaseConfig initialConfig, String envAdminPassword) {
        this.dataDir = initialConfig.dataDir();
        this.databasesDir = dataDir.resolve("databases");
        this.configFile = dataDir.resolve("jupidb.properties");
        try {
            Files.createDirectories(databasesDir);
            this.config = loadOrPersistConfig(initialConfig);
            this.authManager = new AuthManager(dataDir.resolve("security"), eventLog, envAdminPassword);
            mountExistingDatabases();
            if (!databases.containsKey(DEFAULT_DATABASE)) {
                createDatabase(DEFAULT_DATABASE, true);
            }
            eventLog.record(EngineEventLog.Level.INFO, EngineEventLog.Category.STARTUP, "system",
                    "JupiDB Engine v" + ENGINE_VERSION + " ready at " + dataDir.toAbsolutePath());
        } catch (IOException e) {
            throw new JupiException.StorageException("Failed to start JupiEngine", e);
        }
    }

    public AuthManager authManager() { return authManager; }
    public EngineEventLog eventLog() { return eventLog; }
    public DatabaseConfig config() { return config; }
    public long startedAtMs() { return startedAtMs; }

    public JupiSession openSession(String username, AuthManager.Role role, String databaseName) {
        if (sessions.size() >= config.maxConnections()) {
            throw new JupiException.ResourceLimitException("Maximum concurrent connections reached (" + config.maxConnections() + ")");
        }
        String targetDb = (databaseName == null || databaseName.isBlank()) ? DEFAULT_DATABASE : normalizeDbName(databaseName);
        if (!databases.containsKey(targetDb)) {
            throw new JupiException.SemanticException("Database does not exist: " + targetDb);
        }
        String sid = "sess-" + sessionSeq.getAndIncrement();
        JupiSession session = new JupiSession(sid, username, role, this, targetDb);
        sessions.put(sid, session);
        return session;
    }

    void unregisterSession(String sessionId) {
        sessions.remove(sessionId);
    }

    public List<SessionSnapshot> listSessions() {
        return sessions.values().stream()
                .map(s -> new SessionSnapshot(
                        s.sessionId(),
                        s.username(),
                        s.role().name(),
                        s.currentDatabase(),
                        s.activeTransaction() != null ? s.activeTransaction().txId() : null,
                        s.createdAtMs(),
                        s.lastStatement()
                ))
                .sorted(Comparator.comparing(SessionSnapshot::sessionId))
                .toList();
    }

    public List<String> listDatabaseNames() {
        return databases.keySet().stream().sorted().toList();
    }

    public JupiDatabaseInstance database(String name) {
        String norm = normalizeDbName(name);
        JupiDatabaseInstance db = databases.get(norm);
        if (db == null) {
            throw new JupiException.SemanticException("Database does not exist: " + name);
        }
        return db;
    }

    public synchronized JupiDatabaseInstance createDatabase(String name, boolean ifNotExists) {
        String norm = validateDbName(name);
        if (databases.containsKey(norm)) {
            if (ifNotExists) return databases.get(norm);
            throw new JupiException.SemanticException("Database already exists: " + name);
        }
        Path dbDir = databasesDir.resolve(norm);
        try {
            Files.createDirectories(dbDir);
        } catch (IOException e) {
            throw new JupiException.StorageException("Failed to create database directory", e);
        }
        JupiDatabaseInstance instance = new JupiDatabaseInstance(norm, dbDir, config, eventLog);
        databases.put(norm, instance);
        return instance;
    }

    public synchronized void dropDatabase(String name, boolean ifExists) {
        String norm = normalizeDbName(name);
        if (DEFAULT_DATABASE.equals(norm)) {
            throw new JupiException.SemanticException("Cannot drop the default database");
        }
        JupiDatabaseInstance removed = databases.remove(norm);
        if (removed == null) {
            if (ifExists) return;
            throw new JupiException.SemanticException("Database does not exist: " + name);
        }
        removed.close();
        deleteDirectoryRecursive(removed.dbDir());
        eventLog.record(EngineEventLog.Level.INFO, EngineEventLog.Category.STORAGE, norm,
                "Dropped database '" + norm + "'");
    }

    public QueryResult executeSql(JupiSession session, String sql, List<Value> params, AtomicBoolean cancelled) {
        long start = System.nanoTime();
        session.setLastStatement(sql);
        try {
            List<Statement> statements = Parser.parseAll(sql);
            if (statements.isEmpty()) {
                return QueryResult.status("Empty SQL statement", 0.0);
            }
            QueryResult lastResult = null;
            for (Statement stmt : statements) {
                enforceRbac(session.role(), stmt);
                lastResult = executeSingleStatement(session, stmt, params, cancelled);
            }
            double totalMs = (System.nanoTime() - start) / 1_000_000.0;
            eventLog.recordQuery(
                    session.currentDatabase(),
                    session.username(),
                    sql,
                    true,
                    totalMs,
                    lastResult != null ? lastResult.rowsReturned() : 0,
                    lastResult != null ? lastResult.affectedRows() : 0,
                    lastResult != null ? lastResult.indexUsed() : null,
                    null);
            return lastResult;
        } catch (RuntimeException ex) {
            double totalMs = (System.nanoTime() - start) / 1_000_000.0;
            eventLog.recordQuery(
                    session.currentDatabase(),
                    session.username(),
                    sql,
                    false,
                    totalMs,
                    0,
                    0,
                    null,
                    ex.getMessage());
            eventLog.record(EngineEventLog.Level.ERROR, EngineEventLog.Category.QUERY,
                    session.currentDatabase(), "SQL failed (" + ex.getClass().getSimpleName() + "): " + ex.getMessage());
            throw ex;
        }
    }

    private QueryResult executeSingleStatement(JupiSession session, Statement stmt,
                                               List<Value> params, AtomicBoolean cancelled) {
        long startNanos = System.nanoTime();
        return switch (stmt) {
            case Statement.CreateDatabaseStmt cd -> {
                createDatabase(cd.name(), cd.ifNotExists());
                yield QueryResult.status("Created database '" + cd.name() + "'", elapsedMs(startNanos));
            }
            case Statement.DropDatabaseStmt dd -> {
                dropDatabase(dd.name(), dd.ifExists());
                yield QueryResult.status("Dropped database '" + dd.name() + "'", elapsedMs(startNanos));
            }
            case Statement.UseDatabaseStmt use -> {
                String norm = normalizeDbName(use.name());
                if (!databases.containsKey(norm)) {
                    throw new JupiException.SemanticException("Database does not exist: " + use.name());
                }
                session.rollbackIfActive();
                session.setCurrentDatabase(norm);
                yield QueryResult.status("Switched to database '" + norm + "'", elapsedMs(startNanos));
            }
            case Statement.ShowDatabasesStmt ignored -> {
                List<QueryResult.ColumnInfo> cols = List.of(
                        new QueryResult.ColumnInfo("database_name", DataType.VARCHAR),
                        new QueryResult.ColumnInfo("tables", DataType.INT),
                        new QueryResult.ColumnInfo("size_bytes", DataType.BIGINT)
                );
                List<List<Value>> rows = listDatabaseNames().stream().map(dbName -> {
                    JupiDatabaseInstance db = databases.get(dbName);
                    return List.<Value>of(
                            new Value.VarcharValue(dbName),
                            new Value.IntValue(db.catalog().listTables().size()),
                            new Value.BigIntValue(db.sizeBytes())
                    );
                }).toList();
                yield new QueryResult(cols, rows, 0, elapsedMs(startNanos), rows.size(), rows.size(),
                        null, 0, List.of(), rows.size() + " database(s)");
            }
            case Statement.BeginStmt begin -> {
                if (session.activeTransaction() != null) {
                    throw new JupiException.TransactionException("Transaction already active in session");
                }
                IsolationLevel iso = "READ_COMMITTED".equalsIgnoreCase(begin.isolationLevel())
                        ? IsolationLevel.READ_COMMITTED : IsolationLevel.SERIALIZABLE;
                Transaction tx = database(session.currentDatabase()).transactionManager().begin(iso);
                session.setActiveTransaction(tx);
                yield QueryResult.status("Transaction " + tx.txId() + " started (" + iso + ")", elapsedMs(startNanos));
            }
            case Statement.CommitStmt ignored -> {
                Transaction tx = session.activeTransaction();
                if (tx == null) {
                    throw new JupiException.TransactionException("No active transaction to commit");
                }
                database(session.currentDatabase()).transactionManager().commit(tx);
                session.setActiveTransaction(null);
                yield QueryResult.status("Committed transaction " + tx.txId(), elapsedMs(startNanos));
            }
            case Statement.RollbackStmt ignored -> {
                Transaction tx = session.activeTransaction();
                if (tx == null) {
                    throw new JupiException.TransactionException("No active transaction to rollback");
                }
                database(session.currentDatabase()).transactionManager().rollback(tx);
                session.setActiveTransaction(null);
                yield QueryResult.status("Rolled back transaction " + tx.txId(), elapsedMs(startNanos));
            }
            default -> database(session.currentDatabase()).execute(stmt, session.activeTransaction(), params, cancelled);
        };
    }

    public synchronized RuntimeSettings updateRuntimeSettings(
            Boolean syncOnCommit, Long lockTimeoutMs, Long queryTimeoutMs, Integer maxQueryRows) {
        DatabaseConfig updated = config;
        if (syncOnCommit != null) updated = updated.withSyncOnCommit(syncOnCommit);
        if (lockTimeoutMs != null) updated = updated.withLockTimeoutMs(lockTimeoutMs);
        if (queryTimeoutMs != null) updated = updated.withQueryTimeoutMs(queryTimeoutMs);
        if (maxQueryRows != null) updated = updated.withMaxQueryRows(maxQueryRows);
        this.config = updated;
        persistConfig(updated);
        eventLog.record(EngineEventLog.Level.INFO, EngineEventLog.Category.CONFIG, "system",
                "Updated runtime settings: syncOnCommit=" + updated.syncOnCommit()
                        + ", lockTimeoutMs=" + updated.lockTimeoutMs()
                        + ", queryTimeoutMs=" + updated.queryTimeoutMs()
                        + ", maxQueryRows=" + updated.maxQueryRows());
        return runtimeSettings();
    }

    public RuntimeSettings runtimeSettings() {
        return new RuntimeSettings(
                config.pageSize(),
                config.bufferPoolPages(),
                config.walSegmentMaxBytes(),
                config.syncOnCommit(),
                config.lockTimeoutMs(),
                config.queryTimeoutMs(),
                config.maxQueryRows(),
                config.maxConnections()
        );
    }

    private void enforceRbac(AuthManager.Role role, Statement stmt) {
        if (role == AuthManager.Role.ADMIN) return;
        boolean isReadOnlyStmt = stmt instanceof Statement.SelectStmt
                || stmt instanceof Statement.ExplainStmt
                || stmt instanceof Statement.ShowDatabasesStmt
                || stmt instanceof Statement.ShowTablesStmt
                || stmt instanceof Statement.UseDatabaseStmt
                || stmt instanceof Statement.BeginStmt
                || stmt instanceof Statement.CommitStmt
                || stmt instanceof Statement.RollbackStmt;
        if (role == AuthManager.Role.READ_ONLY && !isReadOnlyStmt) {
            throw new JupiException.SecurityAuthException(
                    "Role READ_ONLY cannot execute mutating statement: " + stmt.getClass().getSimpleName());
        }
        boolean isAdminDdl = stmt instanceof Statement.CreateDatabaseStmt
                || stmt instanceof Statement.DropDatabaseStmt;
        if (role == AuthManager.Role.READ_WRITE && isAdminDdl) {
            throw new JupiException.SecurityAuthException("Only ADMIN can create or drop databases");
        }
    }

    private void mountExistingDatabases() throws IOException {
        if (!Files.exists(databasesDir)) return;
        try (var stream = Files.list(databasesDir)) {
            for (Path dir : stream.filter(Files::isDirectory).toList()) {
                String name = dir.getFileName().toString();
                if (name.matches("[a-zA-Z][a-zA-Z0-9_]{0,63}")) {
                    databases.put(name.toLowerCase(Locale.ROOT),
                            new JupiDatabaseInstance(name.toLowerCase(Locale.ROOT), dir, config, eventLog));
                }
            }
        }
    }

    private DatabaseConfig loadOrPersistConfig(DatabaseConfig initial) throws IOException {
        if (!Files.exists(configFile)) {
            persistConfig(initial);
            return initial;
        }
        Properties p = new Properties();
        try (var r = Files.newBufferedReader(configFile, StandardCharsets.UTF_8)) {
            p.load(r);
        }
        return new DatabaseConfig(
                initial.dataDir(),
                Integer.parseInt(p.getProperty("pageSize", String.valueOf(initial.pageSize()))),
                Integer.parseInt(p.getProperty("bufferPoolPages", String.valueOf(initial.bufferPoolPages()))),
                Long.parseLong(p.getProperty("walSegmentMaxBytes", String.valueOf(initial.walSegmentMaxBytes()))),
                Boolean.parseBoolean(p.getProperty("syncOnCommit", String.valueOf(initial.syncOnCommit()))),
                Long.parseLong(p.getProperty("lockTimeoutMs", String.valueOf(initial.lockTimeoutMs()))),
                Long.parseLong(p.getProperty("queryTimeoutMs", String.valueOf(initial.queryTimeoutMs()))),
                Integer.parseInt(p.getProperty("maxQueryRows", String.valueOf(initial.maxQueryRows()))),
                Integer.parseInt(p.getProperty("maxConnections", String.valueOf(initial.maxConnections())))
        );
    }

    private void persistConfig(DatabaseConfig cfg) {
        try {
            Properties p = new Properties();
            p.setProperty("pageSize", String.valueOf(cfg.pageSize()));
            p.setProperty("bufferPoolPages", String.valueOf(cfg.bufferPoolPages()));
            p.setProperty("walSegmentMaxBytes", String.valueOf(cfg.walSegmentMaxBytes()));
            p.setProperty("syncOnCommit", String.valueOf(cfg.syncOnCommit()));
            p.setProperty("lockTimeoutMs", String.valueOf(cfg.lockTimeoutMs()));
            p.setProperty("queryTimeoutMs", String.valueOf(cfg.queryTimeoutMs()));
            p.setProperty("maxQueryRows", String.valueOf(cfg.maxQueryRows()));
            p.setProperty("maxConnections", String.valueOf(cfg.maxConnections()));
            try (var w = Files.newBufferedWriter(configFile, StandardCharsets.UTF_8)) {
                p.store(w, "JupiDB Engine Configuration");
            }
        } catch (IOException e) {
            throw new JupiException.StorageException("Failed to persist configuration", e);
        }
    }

    private static String validateDbName(String raw) {
        if (raw == null || !raw.matches("[a-zA-Z][a-zA-Z0-9_]{0,63}")) {
            throw new JupiException.SemanticException(
                    "Database name must start with a letter and contain only [a-zA-Z0-9_] (max 64 chars)");
        }
        return raw.toLowerCase(Locale.ROOT);
    }

    private static String normalizeDbName(String raw) {
        if (raw == null || !raw.matches("[a-zA-Z][a-zA-Z0-9_]{0,63}")) {
            throw new JupiException.SemanticException("Invalid database name: " + raw);
        }
        return raw.toLowerCase(Locale.ROOT);
    }

    private static void deleteDirectoryRecursive(Path dir) {
        try {
            if (!Files.exists(dir)) return;
            try (var walk = Files.walk(dir)) {
                walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException ignored) {}
                });
            }
        } catch (IOException ignored) {}
    }

    private static double elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000.0;
    }

    @Override
    public void close() {
        for (JupiSession s : new ArrayList<>(sessions.values())) {
            s.close();
        }
        for (JupiDatabaseInstance db : databases.values()) {
            db.close();
        }
        databases.clear();
    }
}
