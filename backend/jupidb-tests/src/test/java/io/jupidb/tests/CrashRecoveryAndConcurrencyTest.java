package io.jupidb.tests;

import io.jupidb.core.DatabaseConfig;
import io.jupidb.core.JupiException;
import io.jupidb.core.Value;
import io.jupidb.engine.*;
import io.jupidb.protocol.*;
import io.jupidb.query.QueryResult;
import io.jupidb.wal.WalFaultInjector;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CrashRecoveryAndConcurrencyTest {

    @TempDir
    Path tempDir;

    @Test
    void fullEngineCrashInjectionRollsBackUncommittedWorkAndPreservesCommittedRows() {
        Path dataDir = tempDir.resolve("crash-db");
        DatabaseConfig cfg = DatabaseConfig.defaults(dataDir).withPageSize(4096).withBufferPoolPages(32);

        try (JupiEngine engine = new JupiEngine(cfg, "CrashTestPass1")) {
            JupiSession s = engine.openSession("admin", AuthManager.Role.ADMIN, "default");
            engine.executeSql(s, "CREATE TABLE ledger (id BIGINT PRIMARY KEY, balance BIGINT NOT NULL)", List.of(), new AtomicBoolean());
            engine.executeSql(s, "INSERT INTO ledger (id, balance) VALUES (1, 1000), (2, 500)", List.of(), new AtomicBoolean());

            // Inject crash before commit write of an explicit tx
            engine.executeSql(s, "BEGIN", List.of(), new AtomicBoolean());
            engine.executeSql(s, "UPDATE ledger SET balance = 9999 WHERE id = 1", List.of(), new AtomicBoolean());
            engine.database("default").walManager().setFaultInjector(point -> {
                if (point == WalFaultInjector.CrashPoint.BEFORE_COMMIT_WRITE) {
                    throw new RuntimeException("Simulated sudden power loss");
                }
            });
            assertThatThrownBy(() -> engine.executeSql(s, "COMMIT", List.of(), new AtomicBoolean()))
                    .hasMessageContaining("Simulated sudden power loss");
            engine.database("default").walManager().setFaultInjector(WalFaultInjector.NONE);
        }

        // Reopen engine cold -> RecoveryManager runs automatically on mount
        try (JupiEngine reopened = new JupiEngine(cfg, "CrashTestPass1")) {
            JupiSession s = reopened.openSession("admin", AuthManager.Role.ADMIN, "default");
            QueryResult res = reopened.executeSql(s, "SELECT id, balance FROM ledger ORDER BY id ASC", List.of(), new AtomicBoolean());
            assertThat(res.rows()).hasSize(2);
            assertThat(res.rows().get(0).get(1)).isEqualTo(new Value.BigIntValue(1000L));
            assertThat(res.rows().get(1).get(1)).isEqualTo(new Value.BigIntValue(500L));
        }
    }

    @Test
    void endToEndJdbcOverWireServerBackedByRealJupiEngine() throws Exception {
        Path dataDir = tempDir.resolve("jdbc-db");
        DatabaseConfig cfg = DatabaseConfig.defaults(dataDir).withPageSize(4096).withBufferPoolPages(32);

        try (JupiEngine engine = new JupiEngine(cfg, "JdbcSecret99")) {
            WireSessionHandler handler = (user, pass, db) -> {
                var tok = engine.authManager().authenticate(user, pass);
                JupiSession session = engine.openSession(tok.username(), tok.role(), db);
                return new WireSessionHandler.WireSession() {
                    @Override public WireProtocol.AuthOk authOk() {
                        return new WireProtocol.AuthOk(session.sessionId(), tok.username(), tok.role().name(), session.currentDatabase(), "0.1.0");
                    }
                    @Override public QueryResult execute(String sql, List<Value> params) {
                        return engine.executeSql(session, sql, params, new AtomicBoolean());
                    }
                    @Override public void close() { session.close(); }
                };
            };

            try (WireTcpServer tcp = new WireTcpServer("127.0.0.1", 0, handler)) {
                tcp.start();
                Class.forName("io.jupidb.jdbc.JupiDriver");
                String url = "jdbc:jupidb://127.0.0.1:" + tcp.boundPort() + "/default?user=admin&password=JdbcSecret99";

                try (Connection conn = DriverManager.getConnection(url);
                     Statement st = conn.createStatement()) {
                    st.execute("CREATE TABLE sensors (id INT PRIMARY KEY, label VARCHAR NOT NULL, reading DOUBLE)");
                    try (PreparedStatement ps = conn.prepareStatement("INSERT INTO sensors VALUES (?, ?, ?)")) {
                        ps.setInt(1, 1);
                        ps.setString(2, "core-temp");
                        ps.setDouble(3, 42.5);
                        assertThat(ps.executeUpdate()).isEqualTo(1);
                    }
                    try (ResultSet rs = st.executeQuery("SELECT label, reading FROM sensors WHERE id = 1")) {
                        assertThat(rs.next()).isTrue();
                        assertThat(rs.getString("label")).isEqualTo("core-temp");
                        assertThat(rs.getDouble("reading")).isEqualTo(42.5);
                    }
                }
            }
        }
    }

    @Test
    void concurrentThreadsPerformIndependentTransactionalInsertsSafely() throws Exception {
        Path dataDir = tempDir.resolve("concurrent-db");
        DatabaseConfig cfg = DatabaseConfig.defaults(dataDir).withPageSize(4096).withBufferPoolPages(64);

        try (JupiEngine engine = new JupiEngine(cfg, "ConcPass123")) {
            JupiSession admin = engine.openSession("admin", AuthManager.Role.ADMIN, "default");
            engine.executeSql(admin, "CREATE TABLE events (id BIGINT PRIMARY KEY, worker INT NOT NULL)", List.of(), new AtomicBoolean());

            int workers = 4;
            int perWorker = 25;
            ExecutorService pool = Executors.newFixedThreadPool(workers);
            CountDownLatch start = new CountDownLatch(1);
            List<Future<?>> futures = new java.util.ArrayList<>();

            for (int w = 0; w < workers; w++) {
                final int workerId = w;
                futures.add(pool.submit(() -> {
                    start.await();
                    try (JupiSession s = engine.openSession("admin", AuthManager.Role.ADMIN, "default")) {
                        for (int i = 0; i < perWorker; i++) {
                            long id = workerId * 1000L + i;
                            engine.executeSql(s, "INSERT INTO events VALUES (?, ?)",
                                    List.of(new Value.BigIntValue(id), new Value.IntValue(workerId)), new AtomicBoolean());
                        }
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> f : futures) {
                f.get(15, TimeUnit.SECONDS);
            }
            pool.shutdown();

            QueryResult countRes = engine.executeSql(admin, "SELECT COUNT(*) AS total FROM events", List.of(), new AtomicBoolean());
            assertThat(countRes.rows().getFirst().getFirst()).isEqualTo(new Value.BigIntValue((long) workers * perWorker));
            assertThat(engine.database("default").bufferPool().stats().totalDiskPages()).isGreaterThan(2);
        }
    }
}
