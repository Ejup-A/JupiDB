package io.jupidb.wal;

/**
 * Fault-injection hook used in crash-recovery tests to simulate sudden process failure
 * at critical durability boundaries.
 */
@FunctionalInterface
public interface WalFaultInjector {
    WalFaultInjector NONE = point -> {};

    enum CrashPoint {
        BEFORE_COMMIT_WRITE,
        BEFORE_WAL_FLUSH,
        AFTER_WAL_FLUSH_BEFORE_PAGE_WRITE,
        MID_PAGE_FLUSH,
        AFTER_COMMIT_LOG_BEFORE_DATA_FLUSH,
        MID_CHECKPOINT_BEFORE_HEADER_UPDATE
    }

    void check(CrashPoint point);

    final class SimulatedCrashException extends RuntimeException {
        private final CrashPoint point;

        public SimulatedCrashException(CrashPoint point) {
            super("Simulated crash at " + point);
            this.point = point;
        }

        public CrashPoint point() {
            return point;
        }
    }
}
