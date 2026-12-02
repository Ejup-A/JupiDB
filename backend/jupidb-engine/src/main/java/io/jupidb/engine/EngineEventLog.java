package io.jupidb.engine;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Thread-safe bounded ring buffer capturing real JupiDB engine, recovery, query, and security events.
 */
public final class EngineEventLog {
    public enum Level { INFO, WARN, ERROR }
    public enum Category { STARTUP, RECOVERY, QUERY, TRANSACTION, STORAGE, SECURITY, CONFIG }

    public record LogEntry(
            long id,
            long timestampMs,
            Level level,
            Category category,
            String database,
            String message
    ) {}

    public record QueryHistoryEntry(
            long id,
            long timestampMs,
            String database,
            String username,
            String sql,
            boolean success,
            double durationMs,
            long rowsReturned,
            long affectedRows,
            String indexUsed,
            String errorMessage
    ) {}

    private static final int MAX_LOG_ENTRIES = 500;
    private static final int MAX_QUERY_HISTORY = 200;

    private final AtomicLong seq = new AtomicLong(1);
    private final AtomicLong qSeq = new AtomicLong(1);
    private final Deque<LogEntry> logs = new ArrayDeque<>(MAX_LOG_ENTRIES);
    private final Deque<QueryHistoryEntry> queryHistory = new ArrayDeque<>(MAX_QUERY_HISTORY);
    private final CopyOnWriteArrayList<Consumer<LogEntry>> listeners = new CopyOnWriteArrayList<>();

    public void record(Level level, Category category, String database, String message) {
        LogEntry entry = new LogEntry(
                seq.getAndIncrement(),
                System.currentTimeMillis(),
                level,
                category,
                database == null ? "system" : database,
                message
        );
        synchronized (logs) {
            if (logs.size() >= MAX_LOG_ENTRIES) {
                logs.removeLast();
            }
            logs.addFirst(entry);
        }
        for (Consumer<LogEntry> listener : listeners) {
            try {
                listener.accept(entry);
            } catch (Exception ignored) {
                // Keep log pipeline resilient against slow/closed SSE listeners
            }
        }
    }

    public void recordQuery(String database, String username, String sql, boolean success,
                            double durationMs, long rowsReturned, long affectedRows,
                            String indexUsed, String errorMessage) {
        QueryHistoryEntry entry = new QueryHistoryEntry(
                qSeq.getAndIncrement(),
                System.currentTimeMillis(),
                database,
                username == null ? "anonymous" : username,
                sql,
                success,
                durationMs,
                rowsReturned,
                affectedRows,
                indexUsed,
                errorMessage
        );
        synchronized (queryHistory) {
            if (queryHistory.size() >= MAX_QUERY_HISTORY) {
                queryHistory.removeLast();
            }
            queryHistory.addFirst(entry);
        }
    }

    public List<LogEntry> listLogs(Level levelFilter, Category categoryFilter, int limit) {
        synchronized (logs) {
            return logs.stream()
                    .filter(e -> levelFilter == null || e.level() == levelFilter)
                    .filter(e -> categoryFilter == null || e.category() == categoryFilter)
                    .limit(Math.max(1, limit))
                    .toList();
        }
    }

    public List<QueryHistoryEntry> listQueryHistory(int limit) {
        synchronized (queryHistory) {
            return queryHistory.stream().limit(Math.max(1, limit)).toList();
        }
    }

    public void subscribe(Consumer<LogEntry> listener) {
        listeners.add(listener);
    }

    public void unsubscribe(Consumer<LogEntry> listener) {
        listeners.remove(listener);
    }
}
