package io.jupidb.query;

import io.jupidb.core.DataType;
import io.jupidb.core.Value;

import java.util.List;

/**
 * Structured query execution result with real execution statistics.
 */
public record QueryResult(
        List<ColumnInfo> columns,
        List<List<Value>> rows,
        long affectedRows,
        double executionDurationMs,
        long rowsExamined,
        long rowsReturned,
        String indexUsed,
        long memoryUsedBytes,
        List<String> explainPlan,
        String message
) {
    public record ColumnInfo(String name, DataType type) {}

    public static QueryResult dml(long affected, double durationMs, long examined, String indexUsed, String message) {
        return new QueryResult(List.of(), List.of(), affected, durationMs, examined, 0,
                indexUsed, 0L, List.of(), message);
    }

    public static QueryResult status(String message, double durationMs) {
        return new QueryResult(List.of(), List.of(), 0, durationMs, 0, 0,
                null, 0L, List.of(), message);
    }
}
