package io.jupidb.core;

import java.util.*;

/**
 * Ordered list of columns defining a table or intermediate tuple layout.
 */
public final class RecordSchema {
    private final List<ColumnDefinition> columns;
    private final Map<String, Integer> nameIndex;

    public RecordSchema(List<ColumnDefinition> columns) {
        Objects.requireNonNull(columns, "Columns cannot be null");
        if (columns.isEmpty()) {
            throw new IllegalArgumentException("Schema must have at least one column");
        }
        this.columns = List.copyOf(columns);
        Map<String, Integer> map = new LinkedHashMap<>();
        for (int i = 0; i < this.columns.size(); i++) {
            String key = this.columns.get(i).name().toLowerCase(Locale.ROOT);
            if (map.put(key, i) != null) {
                throw new IllegalArgumentException("Duplicate column name: " + this.columns.get(i).name());
            }
        }
        this.nameIndex = Collections.unmodifiableMap(map);
    }

    public List<ColumnDefinition> columns() {
        return columns;
    }

    public int size() {
        return columns.size();
    }

    public ColumnDefinition column(int index) {
        return columns.get(index);
    }

    public int indexOf(String columnName) {
        Integer idx = nameIndex.get(columnName.toLowerCase(Locale.ROOT));
        return idx == null ? -1 : idx;
    }

    public Optional<ColumnDefinition> findColumn(String columnName) {
        int idx = indexOf(columnName);
        return idx < 0 ? Optional.empty() : Optional.of(columns.get(idx));
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof RecordSchema other && columns.equals(other.columns);
    }

    @Override
    public int hashCode() {
        return columns.hashCode();
    }
}
