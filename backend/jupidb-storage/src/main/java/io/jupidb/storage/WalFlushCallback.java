package io.jupidb.storage;

/**
 * Callback invoked by BufferPoolManager before writing a dirty page to disk,
 * enforcing the WAL-before-data durability invariant (pageLsn <= flushedWalLsn).
 */
@FunctionalInterface
public interface WalFlushCallback {
    WalFlushCallback NO_OP = lsn -> {};

    void ensureFlushed(long requiredLsn);
}
