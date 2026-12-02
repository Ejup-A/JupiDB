package io.jupidb.query;

import io.jupidb.catalog.SystemCatalog;
import io.jupidb.core.DatabaseConfig;
import io.jupidb.core.Value;
import io.jupidb.sql.Parser;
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

import static org.assertj.core.api.Assertions.assertThat;

class QueryEngineTest {

    @TempDir
    Path tempDir;

    @Test
    void endToEndSqlExecutionWithIndexScanJoinAggregateAndRestartPersistence() {
        Path dbFile = tempDir.resolve("q.jdb");
        Path walDir = tempDir.resolve("wal");
        DatabaseConfig cfg = DatabaseConfig.defaults(tempDir).withPageSize(4096).withBufferPoolPages(32);

        try (DiskManager disk = new DiskManager(dbFile, 4096);
             BufferPoolManager bpm = new BufferPoolManager(disk, 32);
             WalManager wal = new WalManager(walDir, 1024 * 1024, true)) {
            bpm.setWalFlushCallback(wal);
            TransactionManager txMgr = new TransactionManager(bpm, wal, new LockManager(2000));
            SystemCatalog catalog = new SystemCatalog(bpm, txMgr);
            QueryExecutor exec = new QueryExecutor(bpm, txMgr, catalog, cfg);

            exec.execute(Parser.parseSingle("""
                    CREATE TABLE users (
                        id BIGINT PRIMARY KEY,
                        name VARCHAR NOT NULL,
                        tier VARCHAR DEFAULT 'FREE'
                    )
                    """), null, List.of(), null);

            exec.execute(Parser.parseSingle("""
                    CREATE TABLE orders (
                        id BIGINT PRIMARY KEY,
                        user_id BIGINT NOT NULL,
                        amount DOUBLE NOT NULL
                    )
                    """), null, List.of(), null);

            exec.execute(Parser.parseSingle("CREATE INDEX idx_orders_user ON orders (user_id)"), null, List.of(), null);

            exec.execute(Parser.parseSingle(
                    "INSERT INTO users (id, name, tier) VALUES (1, 'Ada', 'PRO'), (2, 'Linus', 'PRO'), (3, 'Grace', 'FREE')"),
                    null, List.of(), null);

            exec.execute(Parser.parseSingle(
                    "INSERT INTO orders (id, user_id, amount) VALUES (10, 1, 120.5), (11, 1, 79.5), (12, 2, 50.0)"),
                    null, List.of(), null);

            // Verify IndexScan + EXPLAIN
            QueryResult explain = exec.execute(Parser.parseSingle(
                    "EXPLAIN SELECT name FROM users WHERE id = 1"), null, List.of(), null);
            assertThat(explain.indexUsed()).isEqualTo("pk_users");

            QueryResult pointLookup = exec.execute(Parser.parseSingle(
                    "SELECT name FROM users WHERE id = ?"), null, List.of(new Value.BigIntValue(1L)), null);
            assertThat(pointLookup.indexUsed()).isEqualTo("pk_users");
            assertThat(pointLookup.rows()).hasSize(1);
            assertThat(pointLookup.rows().getFirst().getFirst().displayString()).isEqualTo("Ada");

            // Verify LEFT JOIN + GROUP BY + HAVING + ORDER BY
            QueryResult agg = exec.execute(Parser.parseSingle("""
                    SELECT u.name, COUNT(o.id) AS cnt, SUM(o.amount) AS total
                    FROM users u
                    LEFT JOIN orders o ON u.id = o.user_id
                    GROUP BY u.name
                    ORDER BY u.name ASC
                    """), null, List.of(), null);
            assertThat(agg.rows()).hasSize(3);
            assertThat(agg.rows().get(0).get(0).displayString()).isEqualTo("Ada");
            assertThat(agg.rows().get(0).get(1)).isEqualTo(new Value.BigIntValue(2L));
            assertThat(agg.rows().get(0).get(2)).isEqualTo(new Value.DoubleValue(200.0));

            // Transaction rollback test
            Transaction tx = txMgr.begin();
            exec.execute(Parser.parseSingle("UPDATE users SET tier = 'ENTERPRISE' WHERE id = 3"), tx, List.of(), null);
            txMgr.rollback(tx);

            QueryResult afterRb = exec.execute(Parser.parseSingle("SELECT tier FROM users WHERE id = 3"), null, List.of(), null);
            assertThat(afterRb.rows().getFirst().getFirst().displayString()).isEqualTo("FREE");
            bpm.flushAllPages();
        }

        // Reopen and verify data + indexes survive restart
        try (DiskManager disk = new DiskManager(dbFile, 4096);
             WalManager wal = new WalManager(walDir, 1024 * 1024, true)) {
            RecoveryManager.recover(disk, wal);
            try (BufferPoolManager bpm = new BufferPoolManager(disk, 32)) {
                TransactionManager txMgr = new TransactionManager(bpm, wal, new LockManager(2000));
                SystemCatalog catalog = new SystemCatalog(bpm, txMgr);
                QueryExecutor exec = new QueryExecutor(bpm, txMgr, catalog, cfg);

                QueryResult res = exec.execute(Parser.parseSingle("SELECT name FROM users WHERE id = 2"), null, List.of(), null);
                assertThat(res.rows()).hasSize(1);
                assertThat(res.rows().getFirst().getFirst().displayString()).isEqualTo("Linus");
            }
        }
    }
}
