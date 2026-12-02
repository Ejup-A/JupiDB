package io.jupidb.tests;

import io.jupidb.core.DatabaseConfig;
import io.jupidb.core.Value;
import io.jupidb.engine.AuthManager;
import io.jupidb.engine.JupiEngine;
import io.jupidb.engine.JupiSession;
import org.openjdk.jmh.annotations.*;

import java.io.IOException;
import java.nio.file.*;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Reproducible JMH microbenchmark for JupiDB B+ tree indexed lookups and inserts.
 * Run via: java -cp target/classes:... org.openjdk.jmh.Main StorageAndBTreeBenchmark
 */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@State(Scope.Benchmark)
@Warmup(iterations = 2, time = 1)
@Measurement(iterations = 3, time = 2)
@Fork(1)
public class StorageAndBTreeBenchmark {
    private Path tempDir;
    private JupiEngine engine;
    private JupiSession session;
    private long nextId = 10_000;

    @Setup(Level.Trial)
    public void setup() throws IOException {
        tempDir = Files.createTempDirectory("jupidb-jmh");
        DatabaseConfig cfg = DatabaseConfig.defaults(tempDir)
                .withPageSize(4096)
                .withBufferPoolPages(256)
                .withSyncOnCommit(false);
        engine = new JupiEngine(cfg, "BenchmarkSecret1");
        session = engine.openSession("admin", AuthManager.Role.ADMIN, "default");
        engine.executeSql(session, "CREATE TABLE bench (id BIGINT PRIMARY KEY, payload VARCHAR NOT NULL)",
                List.of(), new AtomicBoolean());
        for (long i = 1; i <= 500; i++) {
            engine.executeSql(session, "INSERT INTO bench VALUES (?, ?)",
                    List.of(new Value.BigIntValue(i), new Value.VarcharValue("row-" + i)),
                    new AtomicBoolean());
        }
    }

    @Benchmark
    public Object indexedPointLookup() {
        long id = (nextId++ % 500) + 1;
        return engine.executeSql(session, "SELECT payload FROM bench WHERE id = ?",
                List.of(new Value.BigIntValue(id)), new AtomicBoolean());
    }

    @TearDown(Level.Trial)
    public void teardown() throws IOException {
        engine.close();
        try (var walk = Files.walk(tempDir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (IOException ignored) {}
            });
        }
    }
}
