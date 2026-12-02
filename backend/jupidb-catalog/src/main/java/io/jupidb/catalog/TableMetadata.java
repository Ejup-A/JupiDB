package io.jupidb.catalog;

import io.jupidb.core.RecordSchema;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Persistent table metadata entry stored in the SystemCatalog.
 */
public record TableMetadata(
        String name,
        RecordSchema schema,
        int firstHeapPageId,
        int lastHeapPageId,
        Map<String, IndexMetadata> indexes,
        long rowCount,
        int schemaVersion,
        long createdAtMs
) {
    public TableMetadata {
        indexes = Collections.unmodifiableMap(new LinkedHashMap<>(indexes));
    }

    public TableMetadata withHeapRange(int firstId, int lastId) {
        return new TableMetadata(name, schema, firstId, lastId, indexes, rowCount, schemaVersion, createdAtMs);
    }

    public TableMetadata withRowCount(long newCount) {
        return new TableMetadata(name, schema, firstHeapPageId, lastHeapPageId, indexes, Math.max(0, newCount), schemaVersion, createdAtMs);
    }

    public TableMetadata withIndexes(Map<String, IndexMetadata> updatedIndexes) {
        return new TableMetadata(name, schema, firstHeapPageId, lastHeapPageId, updatedIndexes, rowCount, schemaVersion + 1, createdAtMs);
    }

    public TableMetadata withSchemaAndVersion(RecordSchema newSchema, Map<String, IndexMetadata> updatedIndexes) {
        return new TableMetadata(name, newSchema, firstHeapPageId, lastHeapPageId, updatedIndexes, rowCount, schemaVersion + 1, createdAtMs);
    }
}
