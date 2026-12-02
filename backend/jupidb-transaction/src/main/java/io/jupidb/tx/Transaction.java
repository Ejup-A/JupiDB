package io.jupidb.tx;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Represents an active, committed, or aborted database transaction.
 */
public final class Transaction {
    public enum State { ACTIVE, COMMITTED, ABORTED }

    public record UndoPageWrite(int pageId, int offset, byte[] beforeBytes, long lsn) {}

    private final long txId;
    private final IsolationLevel isolationLevel;
    private final long startedAtMs;
    private volatile State state = State.ACTIVE;
    private long lastLsn;
    private final List<UndoPageWrite> undoLog = new ArrayList<>();
    private final List<Runnable> rollbackCallbacks = new ArrayList<>();
    private final List<String> readResources = new ArrayList<>();

    public Transaction(long txId, IsolationLevel isolationLevel, long beginLsn) {
        this.txId = txId;
        this.isolationLevel = isolationLevel;
        this.startedAtMs = System.currentTimeMillis();
        this.lastLsn = beginLsn;
    }

    public long txId() { return txId; }

    public IsolationLevel isolationLevel() { return isolationLevel; }

    public long startedAtMs() { return startedAtMs; }

    public State state() { return state; }

    void setState(State state) { this.state = state; }

    public long lastLsn() { return lastLsn; }

    public void setLastLsn(long lsn) { this.lastLsn = lsn; }

    public void addUndoEntry(UndoPageWrite entry) {
        undoLog.add(entry);
    }

    public List<UndoPageWrite> undoLog() {
        return Collections.unmodifiableList(undoLog);
    }

    public void addRollbackCallback(Runnable callback) {
        rollbackCallbacks.add(callback);
    }

    List<Runnable> rollbackCallbacks() {
        return rollbackCallbacks;
    }

    public void trackReadResource(String resource) {
        readResources.add(resource);
    }

    public List<String> readResources() {
        return readResources;
    }
}
