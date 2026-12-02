package io.jupidb.catalog;

import io.jupidb.core.*;
import io.jupidb.storage.BufferPoolManager;
import io.jupidb.storage.DiskManager;
import io.jupidb.tx.LockManager;
import io.jupidb.tx.Transaction;
import io.jupidb.tx.TransactionManager;
import io.jupidb.wal.RecoveryManager;
import io.jupidb.wal.WalManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CatalogPersistenceTest {

    @TempDir
    Path tempDir;

    @Test
    void catalogPersistsAcrossRestartAndRollsBackOnAbort() {
        Path dbFile = tempDir.resolve("cat.jdb");
        Path walDir = tempDir.resolve("wal");

        RecordSchema usersSchema = new RecordSchema(List.of(
                ColumnDefinition.primaryKey("id", DataType.BIGINT),
                new ColumnDefinition("email", DataType.VARCHAR, false, false, true, Value.NullValue.INSTANCE),
                new ColumnDefinition("active", DataType.BOOLEAN, false, false, false, new Value.BooleanValue(true))
        ));

        try (DiskManager disk = new DiskManager(dbFile, 4096);
             BufferPoolManager bpm = new BufferPoolManager(disk, 32);
             WalManager wal = new WalManager(walDir, 1024 * 1024, true)) {
            bpm.setWalFlushCallback(wal);
            TransactionManager txMgr = new TransactionManager(bpm, wal, new LockManager(2000));
            SystemCatalog catalog = new SystemCatalog(bpm, txMgr);

            Transaction tx1 = txMgr.begin();
            TableMetadata users = new TableMetadata(
                    "users", usersSchema, 2, 2,
                    Map.of("pk_users", new IndexMetadata("pk_users", "users", List.of("id"), true, true, 3)),
                    0L, 1, System.currentTimeMillis());
            catalog.putTable(tx1, users);
            txMgr.commit(tx1);

            // Second table rolled back
            Transaction tx2 = txMgr.begin();
            catalog.putTable(tx2, new TableMetadata(
                    "ephemeral", usersSchema, 4, 4, Map.of(), 0L, 1, System.currentTimeMillis()));
            txMgr.rollback(tx2);

            assertThat(catalog.findTable("users")).isPresent();
            assertThat(catalog.findTable("ephemeral")).isEmpty();
            bpm.flushAllPages();
        }

        // Reopen cleanly after recovery
        try (DiskManager disk = new DiskManager(dbFile, 4096);
             WalManager wal = new WalManager(walDir, 1024 * 1024, true)) {
            RecoveryManager.recover(disk, wal);
            try (BufferPoolManager bpm = new BufferPoolManager(disk, 32)) {
                TransactionManager txMgr = new TransactionManager(bpm, wal, new LockManager(2000));
                SystemCatalog reopened = new SystemCatalog(bpm, txMgr);
                TableMetadata users = reopened.requireTable("users");
                assertThat(users.schema().size()).isEqualTo(3);
                assertThat(users.indexes()).containsKey("pk_users");
                assertThat(reopened.findTable("ephemeral")).isEmpty();
            }
        }
    }
}
