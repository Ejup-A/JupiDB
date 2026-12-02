package io.jupidb.catalog;

import java.util.List;

/**
 * Persistent index metadata entry stored in the SystemCatalog.
 */
public record IndexMetadata(
        String name,
        String tableName,
        List<String> columnNames,
        boolean unique,
        boolean primaryKey,
        int rootPageId
) {
    public IndexMetadata {
        columnNames = List.copyOf(columnNames);
    }

    public IndexMetadata withRootPageId(int newRootPageId) {
        return new IndexMetadata(name, tableName, columnNames, unique, primaryKey, newRootPageId);
    }
}
