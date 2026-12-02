package io.jupidb.tx;

import io.jupidb.core.JupiException;

import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Explicit Two-Phase Locking (2PL) LockManager with Shared/Exclusive modes,
 * lock upgrades, Wait-For Graph deadlock detection, and configurable lock timeouts.
 */
public final class LockManager {
    public record LockGrantInfo(String resource, long txId, LockMode mode, long grantedAtMs) {}

    public record DeadlockEvent(long timestampMs, long victimTxId, String resource, List<Long> cycleTxIds) {}

    private static final class ResourceLockState {
        final Map<Long, LockMode> holders = new LinkedHashMap<>();
        final Map<Long, Long> grantedAt = new HashMap<>();
        final List<Waiter> waiters = new ArrayList<>();
    }

    private record Waiter(long txId, LockMode mode) {}

    private final long defaultTimeoutMs;
    private final ReentrantLock guard = new ReentrantLock();
    private final Condition stateChanged = guard.newCondition();
    private final Map<String, ResourceLockState> resources = new HashMap<>();
    private final Map<Long, Set<String>> heldByTx = new HashMap<>();
    private final Map<Long, Set<Long>> waitForGraph = new HashMap<>();
    private final List<DeadlockEvent> deadlockHistory = new ArrayList<>();

    public LockManager(long defaultTimeoutMs) {
        this.defaultTimeoutMs = defaultTimeoutMs;
    }

    public void acquire(long txId, String resource, LockMode requested) {
        acquire(txId, resource, requested, defaultTimeoutMs);
    }

    public void acquire(long txId, String resource, LockMode requested, long timeoutMs) {
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        guard.lock();
        try {
            ResourceLockState state = resources.computeIfAbsent(resource, k -> new ResourceLockState());
            LockMode existing = state.holders.get(txId);
            if (existing == LockMode.EXCLUSIVE || existing == requested) {
                return;
            }

            if (canGrantImmediately(state, txId, requested)) {
                grant(state, txId, resource, requested);
                return;
            }

            Waiter waiter = new Waiter(txId, requested);
            state.waiters.add(waiter);
            try {
                while (!canGrantImmediately(state, txId, requested)) {
                    Set<Long> blockers = new LinkedHashSet<>();
                    for (Long holderId : state.holders.keySet()) {
                        if (holderId != txId) {
                            blockers.add(holderId);
                        }
                    }
                    waitForGraph.put(txId, blockers);

                    List<Long> cycle = detectCycleFrom(txId);
                    if (!cycle.isEmpty()) {
                        DeadlockEvent event = new DeadlockEvent(System.currentTimeMillis(), txId, resource, cycle);
                        deadlockHistory.add(event);
                        if (deadlockHistory.size() > 100) {
                            deadlockHistory.removeFirst();
                        }
                        throw new JupiException.DeadlockException(
                                "Deadlock detected for tx " + txId + " on '" + resource + "', cycle=" + cycle);
                    }

                    long remainingNanos = deadlineNanos - System.nanoTime();
                    if (remainingNanos <= 0) {
                        throw new JupiException.LockTimeoutException(
                                "Timed out waiting for " + requested + " lock on '" + resource + "' (tx " + txId + ")");
                    }
                    stateChanged.await(remainingNanos, TimeUnit.NANOSECONDS);
                }
                grant(state, txId, resource, requested);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new JupiException.TransactionException("Interrupted while waiting for lock on " + resource);
            } finally {
                state.waiters.remove(waiter);
                waitForGraph.remove(txId);
                stateChanged.signalAll();
            }
        } finally {
            guard.unlock();
        }
    }

    public void release(long txId, String resource) {
        guard.lock();
        try {
            ResourceLockState state = resources.get(resource);
            if (state != null) {
                state.holders.remove(txId);
                state.grantedAt.remove(txId);
                if (state.holders.isEmpty() && state.waiters.isEmpty()) {
                    resources.remove(resource);
                }
            }
            Set<String> set = heldByTx.get(txId);
            if (set != null) {
                set.remove(resource);
                if (set.isEmpty()) {
                    heldByTx.remove(txId);
                }
            }
            stateChanged.signalAll();
        } finally {
            guard.unlock();
        }
    }

    public void releaseAll(long txId) {
        guard.lock();
        try {
            Set<String> held = heldByTx.remove(txId);
            if (held != null) {
                for (String res : held) {
                    ResourceLockState state = resources.get(res);
                    if (state != null) {
                        state.holders.remove(txId);
                        state.grantedAt.remove(txId);
                        if (state.holders.isEmpty() && state.waiters.isEmpty()) {
                            resources.remove(res);
                        }
                    }
                }
            }
            waitForGraph.remove(txId);
            stateChanged.signalAll();
        } finally {
            guard.unlock();
        }
    }

    public List<LockGrantInfo> activeLocks() {
        guard.lock();
        try {
            List<LockGrantInfo> list = new ArrayList<>();
            for (var entry : resources.entrySet()) {
                String res = entry.getKey();
                ResourceLockState st = entry.getValue();
                for (var h : st.holders.entrySet()) {
                    list.add(new LockGrantInfo(res, h.getKey(), h.getValue(), st.grantedAt.getOrDefault(h.getKey(), 0L)));
                }
            }
            return list;
        } finally {
            guard.unlock();
        }
    }

    public List<DeadlockEvent> deadlockHistory() {
        guard.lock();
        try {
            return List.copyOf(deadlockHistory);
        } finally {
            guard.unlock();
        }
    }

    private boolean canGrantImmediately(ResourceLockState state, long txId, LockMode requested) {
        if (state.holders.isEmpty()) {
            return true;
        }
        if (requested == LockMode.SHARED) {
            for (var entry : state.holders.entrySet()) {
                if (entry.getKey() != txId && entry.getValue() == LockMode.EXCLUSIVE) {
                    return false;
                }
            }
            return true;
        }
        // EXCLUSIVE: only grantable if txId is the sole holder (upgrade) or no holders
        return state.holders.size() == 1 && state.holders.containsKey(txId);
    }

    private void grant(ResourceLockState state, long txId, String resource, LockMode mode) {
        state.holders.put(txId, mode);
        state.grantedAt.putIfAbsent(txId, System.currentTimeMillis());
        heldByTx.computeIfAbsent(txId, k -> new LinkedHashSet<>()).add(resource);
    }

    private List<Long> detectCycleFrom(long startTx) {
        Set<Long> visited = new HashSet<>();
        List<Long> path = new ArrayList<>();
        if (dfs(startTx, startTx, visited, path)) {
            return path;
        }
        return List.of();
    }

    private boolean dfs(long start, long current, Set<Long> visited, List<Long> path) {
        path.add(current);
        Set<Long> neighbors = waitForGraph.getOrDefault(current, Set.of());
        for (long next : neighbors) {
            if (next == start) {
                path.add(next);
                return true;
            }
            if (visited.add(next) && dfs(start, next, visited, path)) {
                return true;
            }
        }
        path.removeLast();
        return false;
    }
}
