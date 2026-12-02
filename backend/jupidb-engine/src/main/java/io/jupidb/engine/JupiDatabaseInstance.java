package io.jupidb.engine;

import io.jupidb.btree.BPlusTree;
import io.jupidb.btree.BTreeStructureSnapshot;
import io.jupidb.catalog.IndexMetadata;
import io.jupidb.catalog.SystemCatalog;
import io.jupidb.catalog.TableMetadata;
import io.jupidb.core.DataType;
import io.jupidb.core.DatabaseConfig;
import io.jupidb.core.JupiException;
import io.jupidb.core.Value;
import io.jupidb.query.QueryExecutor;
import io.jupidb.query.QueryResult;
import io.jupidb.sql.Statement;
import io.jupidb.storage.BufferPoolManager;
import io.jupidb.storage.DiskManager;
import io.jupidb.tx.LockManager;
import io.jupidb.tx.Transaction;
import io.jupidb.tx.TransactionManager;
import io.jupidb.wal.RecoveryManager;
import io.jupidb.wal.WalManager;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Single physical database instance owning its .jdb data file, WAL segments,
 * BufferPoolManager, TransactionManager, SystemCatalog, and QueryExecutor.
 */
public final class JupiDatabaseInstance implements AutoCloseable {
    private final String name;
    private final Path dbDir;
    private final DatabaseConfig config;
    private final DiskManager diskManager;
    private final WalManager walManager;
    private final BufferPoolManager bufferPool;
    private final LockManager lockManager;
    private final TransactionManager txManager;
    private final SystemCatalog catalog;
    private final QueryExecutor executor;
    private final RecoveryManager.RecoveryReport startupRecovery;

    public JupiDatabaseInstance(String name, Path dbDir, DatabaseConfig config, EngineEventLog eventLog) {
        this.name = name;
        this.dbDir = dbDir;
        this.config = config;

        Path dataFile = dbDir.resolve("data.jdb");
        Path walDir = dbDir.resolve("wal");

        this.diskManager = new DiskManager(dataFile, config.pageSize());
        this.walManager = new WalManager(walDir, config.walSegmentMaxBytes(), config.syncOnCommit());
        this.startupRecovery = RecoveryManager.recover(diskManager, walManager);

        this.bufferPool = new BufferPoolManager(diskManager, config.bufferPoolPages());
        this.bufferPool.setWalFlushCallback(walManager);

        this.lockManager = new LockManager(config.lockTimeoutMs());
        this.txManager = new TransactionManager(bufferPool, walManager, lockManager);
        this.catalog = new SystemCatalog(bufferPool, txManager);
        this.executor = new QueryExecutor(bufferPool, txManager, catalog, config);

        if (eventLog != null) {
            if (startupRecovery.redoPagesApplied() > 0 || startupRecovery.undoPagesApplied() > 0
                    || startupRecovery.truncatedTailRecords() > 0) {
                eventLog.record(EngineEventLog.Level.WARN, EngineEventLog.Category.RECOVERY, name,
                        String.format("Crash recovery applied: redo=%d, undo=%d, truncatedTail=%d, highestLsn=%d",
                                startupRecovery.redoPagesApplied(),
                                startupRecovery.undoPagesApplied(),
                                startupRecovery.truncatedTailRecords(),
                                startupRecovery.highestLsn()));
            } else {
                eventLog.record(EngineEventLog.Level.INFO, EngineEventLog.Category.STARTUP, name,
                        String.format("Database '%s' mounted cleanly (%d pages, %d tables, highestLsn=%d)",
                                name, diskManager.totalPages(), catalog.listTables().size(), startupRecovery.highestLsn()));
            }
        }
    }

    public String name() { return name; }
    public Path dbDir() { return dbDir; }
    public DatabaseConfig config() { return config; }
    public DiskManager diskManager() { return diskManager; }
    public WalManager walManager() { return walManager; }
    public BufferPoolManager bufferPool() { return bufferPool; }
    public LockManager lockManager() { return lockManager; }
    public TransactionManager transactionManager() { return txManager; }
    public SystemCatalog catalog() { return catalog; }
    public QueryExecutor executor() { return executor; }
    public RecoveryManager.RecoveryReport startupRecovery() { return startupRecovery; }

    public QueryResult execute(Statement stmt, Transaction activeTx, List<Value> params, AtomicBoolean cancelled) {
        return executor.execute(stmt, activeTx, params, cancelled);
    }

    public long checkpoint() {
        return walManager.checkpoint(bufferPool, txManager.activeTransactionIds());
    }

    public BTreeStructureSnapshot inspectIndex(String tableName, String indexName, int maxNodes) {
        TableMetadata table = catalog.requireTable(tableName);
        IndexMetadata idx = table.indexes().get(indexName.toLowerCase());
        if (idx == null) {
            throw new JupiException.SemanticException("Index does not exist: " + indexName);
        }
        BPlusTree tree = executor.heapAccess().openTree(null, table, idx);
        List<DataType> keyTypes = idx.columnNames().stream()
                .map(c -> table.schema().findColumn(c).orElseThrow().type())
                .toList();
        return tree.snapshot(maxNodes, keyTypes);
    }

    public long sizeBytes() {
        return diskManager.fileSizeBytes() + walManager.status().totalWalBytes();
    }

    @Override
    public void close() {
        bufferPool.flushAllPages();
        walManager.close();
        bufferPool.close();
    }
}
