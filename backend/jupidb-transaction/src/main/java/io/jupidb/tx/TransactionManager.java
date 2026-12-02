package io.jupidb.tx;

import io.jupidb.core.JupiException;
import io.jupidb.storage.BufferPoolManager;
import io.jupidb.storage.Page;
import io.jupidb.wal.WalManager;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Coordinates ACID transaction lifecycle (BEGIN, COMMIT, ROLLBACK),
 * WAL logging of page writes, LockManager integration, and live rollback via undo records.
 */
public final class TransactionManager {
    public record TransactionSnapshot(
            long txId,
            String status,
            String isolationLevel,
            long startedAtMs,
            long durationMs,
            long lastLsn,
            int undoRecordCount
    ) {}

    private final BufferPoolManager bpm;
    private final WalManager walManager;
    private final LockManager lockManager;
    private final AtomicLong nextTxId = new AtomicLong(1);
    private final ConcurrentHashMap<Long, Transaction> activeTransactions = new ConcurrentHashMap<>();
    private final List<TransactionSnapshot> recentCompleted = Collections.synchronizedList(new ArrayList<>());

    public TransactionManager(BufferPoolManager bpm, WalManager walManager, LockManager lockManager) {
        this.bpm = bpm;
        this.walManager = walManager;
        this.lockManager = lockManager;
    }

    public void initializeTxIdFloor(long highestSeenTxId) {
        if (highestSeenTxId >= nextTxId.get()) {
            nextTxId.set(highestSeenTxId + 1);
        }
    }

    public LockManager lockManager() {
        return lockManager;
    }

    public Transaction begin() {
        return begin(IsolationLevel.SERIALIZABLE);
    }

    public Transaction begin(IsolationLevel isolationLevel) {
        long txId = nextTxId.getAndIncrement();
        long beginLsn = walManager.appendBegin(txId);
        Transaction tx = new Transaction(txId, isolationLevel, beginLsn);
        activeTransactions.put(txId, tx);
        return tx;
    }

    public void acquireReadLock(Transaction tx, String resource) {
        ensureActive(tx);
        lockManager.acquire(tx.txId(), resource, LockMode.SHARED);
        if (tx.isolationLevel() == IsolationLevel.READ_COMMITTED) {
            tx.trackReadResource(resource);
        }
    }

    public void releaseStatementReadLocksIfReadCommitted(Transaction tx) {
        if (tx.isolationLevel() == IsolationLevel.READ_COMMITTED) {
            for (String res : tx.readResources()) {
                lockManager.release(tx.txId(), res);
            }
            tx.readResources().clear();
        }
    }

    public void acquireWriteLock(Transaction tx, String resource) {
        ensureActive(tx);
        lockManager.acquire(tx.txId(), resource, LockMode.EXCLUSIVE);
    }

    /**
     * Logs a physical page modification in WAL BEFORE dirty pages reach disk,
     * updates pageLsn, and records an undo image on the transaction for live rollback.
     */
    public long logPageWrite(Transaction tx, Page page, int offset, byte[] beforeBytes, byte[] afterBytes) {
        ensureActive(tx);
        long lsn = walManager.appendPageWrite(
                tx.txId(), tx.lastLsn(), page.pageId(), offset, beforeBytes, afterBytes);
        tx.setLastLsn(lsn);
        page.setPageLsn(lsn);
        tx.addUndoEntry(new Transaction.UndoPageWrite(page.pageId(), offset, beforeBytes, lsn));
        return lsn;
    }

    public void commit(Transaction tx) {
        ensureActive(tx);
        try {
            long commitLsn = walManager.appendCommit(tx.txId(), tx.lastLsn());
            tx.setLastLsn(commitLsn);
            tx.setState(Transaction.State.COMMITTED);
        } finally {
            activeTransactions.remove(tx.txId());
            lockManager.releaseAll(tx.txId());
            recordCompleted(tx);
        }
    }

    public void rollback(Transaction tx) {
        if (tx == null || tx.state() != Transaction.State.ACTIVE) {
            return;
        }
        try {
            List<Transaction.UndoPageWrite> entries = tx.undoLog();
            for (int i = entries.size() - 1; i >= 0; i--) {
                Transaction.UndoPageWrite u = entries.get(i);
                long clrLsn = walManager.appendClrPageWrite(
                        tx.txId(), tx.lastLsn(), u.pageId(), u.offset(), u.beforeBytes());
                tx.setLastLsn(clrLsn);

                Page page = bpm.fetchPage(u.pageId());
                try {
                    System.arraycopy(u.beforeBytes(), 0, page.rawBytes(), u.offset(), u.beforeBytes().length);
                    page.setPageLsn(clrLsn);
                    page.updateChecksum();
                } finally {
                    bpm.unpinPage(u.pageId(), true);
                }
            }

            List<Runnable> callbacks = tx.rollbackCallbacks();
            for (int i = callbacks.size() - 1; i >= 0; i--) {
                callbacks.get(i).run();
            }

            long abortLsn = walManager.appendAbort(tx.txId(), tx.lastLsn());
            tx.setLastLsn(abortLsn);
            tx.setState(Transaction.State.ABORTED);
        } finally {
            activeTransactions.remove(tx.txId());
            lockManager.releaseAll(tx.txId());
            recordCompleted(tx);
        }
    }

    public long[] activeTransactionIds() {
        return activeTransactions.keySet().stream().mapToLong(Long::longValue).toArray();
    }

    public Collection<Transaction> activeTransactions() {
        return List.copyOf(activeTransactions.values());
    }

    public List<TransactionSnapshot> listTransactions() {
        long now = System.currentTimeMillis();
        List<TransactionSnapshot> result = new ArrayList<>();
        for (Transaction tx : activeTransactions.values()) {
            result.add(new TransactionSnapshot(
                    tx.txId(),
                    tx.state().name(),
                    tx.isolationLevel().name(),
                    tx.startedAtMs(),
                    now - tx.startedAtMs(),
                    tx.lastLsn(),
                    tx.undoLog().size()
            ));
        }
        synchronized (recentCompleted) {
            result.addAll(recentCompleted);
        }
        result.sort(Comparator.comparingLong(TransactionSnapshot::txId).reversed());
        return result;
    }

    private void recordCompleted(Transaction tx) {
        long now = System.currentTimeMillis();
        TransactionSnapshot snap = new TransactionSnapshot(
                tx.txId(),
                tx.state().name(),
                tx.isolationLevel().name(),
                tx.startedAtMs(),
                now - tx.startedAtMs(),
                tx.lastLsn(),
                tx.undoLog().size()
        );
        synchronized (recentCompleted) {
            recentCompleted.addFirst(snap);
            if (recentCompleted.size() > 50) {
                recentCompleted.removeLast();
            }
        }
    }

    private static void ensureActive(Transaction tx) {
        if (tx == null || tx.state() != Transaction.State.ACTIVE) {
            throw new JupiException.TransactionException("Transaction is not active");
        }
    }
}
