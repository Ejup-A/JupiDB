package io.jupidb.query;

import io.jupidb.core.DataType;
import io.jupidb.core.JupiException;
import io.jupidb.core.RecordId;
import io.jupidb.core.RecordSchema;
import io.jupidb.core.Value;

import java.util.*;

/**
 * Runtime row binding supporting single-table and multi-table JOIN column resolution
 * with qualifier disambiguation.
 */
public final class RowContext {
    public record BoundColumn(String tableAlias, String columnName, DataType type, int index) {}

    private final List<BoundColumn> columns;
    private final List<Value> values;
    private final RecordId primaryRecordId;

    public RowContext(List<BoundColumn> columns, List<Value> values, RecordId primaryRecordId) {
        this.columns = columns;
        this.values = values;
        this.primaryRecordId = primaryRecordId == null ? RecordId.INVALID : primaryRecordId;
    }

    public static RowContext empty() {
        return new RowContext(List.of(), List.of(), RecordId.INVALID);
    }

    public static List<BoundColumn> buildColumns(String alias, RecordSchema schema, int offset) {
        List<BoundColumn> list = new ArrayList<>(schema.size());
        for (int i = 0; i < schema.size(); i++) {
            var col = schema.column(i);
            list.add(new BoundColumn(alias, col.name(), col.type(), offset + i));
        }
        return list;
    }

    public static RowContext fromTuple(String alias, RecordSchema schema, List<Value> vals, RecordId rid) {
        return new RowContext(buildColumns(alias, schema, 0), vals, rid);
    }

    public RowContext concat(RowContext right, List<BoundColumn> combinedCols) {
        List<Value> merged = new ArrayList<>(values.size() + right.values.size());
        merged.addAll(values);
        merged.addAll(right.values);
        return new RowContext(combinedCols, merged, primaryRecordId);
    }

    public List<BoundColumn> columns() {
        return columns;
    }

    public List<Value> values() {
        return values;
    }

    public RecordId primaryRecordId() {
        return primaryRecordId;
    }

    public Value resolve(String qualifier, String columnName) {
        int idx = resolveIndex(qualifier, columnName);
        return values.get(idx);
    }

    public BoundColumn resolveColumn(String qualifier, String columnName) {
        return columns.get(resolveIndex(qualifier, columnName));
    }

    private int resolveIndex(String qualifier, String columnName) {
        String targetCol = columnName.toLowerCase(Locale.ROOT);
        if (qualifier != null) {
            for (int i = 0; i < columns.size(); i++) {
                BoundColumn bc = columns.get(i);
                if (bc.columnName().equalsIgnoreCase(targetCol)
                        && bc.tableAlias() != null
                        && bc.tableAlias().equalsIgnoreCase(qualifier)) {
                    return i;
                }
            }
            throw new JupiException.SemanticException("Unknown column: " + qualifier + "." + columnName);
        }

        // Prefer projected output aliases (__alias__) over base columns when unqualified
        int aliasMatch = -1;
        for (int i = 0; i < columns.size(); i++) {
            BoundColumn bc = columns.get(i);
            if ("__alias__".equals(bc.tableAlias()) && bc.columnName().equalsIgnoreCase(targetCol)) {
                if (aliasMatch >= 0) {
                    throw new JupiException.SemanticException("Ambiguous column reference: " + columnName);
                }
                aliasMatch = i;
            }
        }
        if (aliasMatch >= 0) {
            return aliasMatch;
        }

        int matched = -1;
        for (int i = 0; i < columns.size(); i++) {
            BoundColumn bc = columns.get(i);
            if ("__alias__".equals(bc.tableAlias())) {
                continue;
            }
            if (bc.columnName().equalsIgnoreCase(targetCol)) {
                if (matched >= 0) {
                    throw new JupiException.SemanticException("Ambiguous column reference: " + columnName);
                }
                matched = i;
            }
        }
        if (matched < 0) {
            throw new JupiException.SemanticException("Unknown column: " + columnName);
        }
        return matched;
    }
}
