package io.jupidb.core;

import java.nio.file.Path;
import java.util.Objects;

/**
 * Validated configuration for an embedded or server JupiDB instance.
 */
public record DatabaseConfig(
        Path dataDir,
        int pageSize,
        int bufferPoolPages,
        long walSegmentMaxBytes,
        boolean syncOnCommit,
        long lockTimeoutMs,
        long queryTimeoutMs,
        int maxQueryRows,
        int maxConnections
) {
    public static final int DEFAULT_PAGE_SIZE = 16 * 1024;
    public static final int DEFAULT_BUFFER_POOL_PAGES = 1024;
    public static final long DEFAULT_WAL_SEGMENT_BYTES = 16L * 1024 * 1024;

    public DatabaseConfig {
        Objects.requireNonNull(dataDir, "dataDir cannot be null");
        if (pageSize < 4096 || pageSize > 65536 || Integer.bitCount(pageSize) != 1) {
            throw new IllegalArgumentException("pageSize must be a power of 2 between 4096 and 65536");
        }
        if (bufferPoolPages < 4) {
            throw new IllegalArgumentException("bufferPoolPages must be >= 4");
        }
        if (walSegmentMaxBytes < 64 * 1024) {
            throw new IllegalArgumentException("walSegmentMaxBytes must be >= 64 KiB");
        }
        if (lockTimeoutMs <= 0 || queryTimeoutMs <= 0) {
            throw new IllegalArgumentException("Timeouts must be positive");
        }
        if (maxQueryRows <= 0 || maxConnections <= 0) {
            throw new IllegalArgumentException("Resource limits must be positive");
        }
    }

    public static DatabaseConfig defaults(Path dataDir) {
        return new DatabaseConfig(
                dataDir,
                DEFAULT_PAGE_SIZE,
                DEFAULT_BUFFER_POOL_PAGES,
                DEFAULT_WAL_SEGMENT_BYTES,
                true,
                5000L,
                30_000L,
                50_000,
                128
        );
    }

    public DatabaseConfig withPageSize(int pageSize) {
        return new DatabaseConfig(dataDir, pageSize, bufferPoolPages, walSegmentMaxBytes,
                syncOnCommit, lockTimeoutMs, queryTimeoutMs, maxQueryRows, maxConnections);
    }

    public DatabaseConfig withBufferPoolPages(int pages) {
        return new DatabaseConfig(dataDir, pageSize, pages, walSegmentMaxBytes,
                syncOnCommit, lockTimeoutMs, queryTimeoutMs, maxQueryRows, maxConnections);
    }

    public DatabaseConfig withSyncOnCommit(boolean sync) {
        return new DatabaseConfig(dataDir, pageSize, bufferPoolPages, walSegmentMaxBytes,
                sync, lockTimeoutMs, queryTimeoutMs, maxQueryRows, maxConnections);
    }

    public DatabaseConfig withWalSegmentMaxBytes(long bytes) {
        return new DatabaseConfig(dataDir, pageSize, bufferPoolPages, bytes,
                syncOnCommit, lockTimeoutMs, queryTimeoutMs, maxQueryRows, maxConnections);
    }

    public DatabaseConfig withLockTimeoutMs(long ms) {
        return new DatabaseConfig(dataDir, pageSize, bufferPoolPages, walSegmentMaxBytes,
                syncOnCommit, ms, queryTimeoutMs, maxQueryRows, maxConnections);
    }

    public DatabaseConfig withQueryTimeoutMs(long ms) {
        return new DatabaseConfig(dataDir, pageSize, bufferPoolPages, walSegmentMaxBytes,
                syncOnCommit, lockTimeoutMs, ms, maxQueryRows, maxConnections);
    }

    public DatabaseConfig withMaxQueryRows(int maxRows) {
        return new DatabaseConfig(dataDir, pageSize, bufferPoolPages, walSegmentMaxBytes,
                syncOnCommit, lockTimeoutMs, queryTimeoutMs, maxRows, maxConnections);
    }
}
