package io.jupidb.core;

/**
 * Supported persistent column and expression data types in JupiDB.
 * Each type has a stable binary type ID for on-disk catalog and record encoding.
 */
public enum DataType {
    INT(1, 4, true),
    BIGINT(2, 8, true),
    DOUBLE(3, 8, true),
    BOOLEAN(4, 1, true),
    VARCHAR(5, -1, false),
    VARBINARY(6, -1, false),
    TIMESTAMP(7, 8, true),
    NULL(0, 0, true);

    private final int typeId;
    private final int fixedByteLength;
    private final boolean fixedWidth;

    DataType(int typeId, int fixedByteLength, boolean fixedWidth) {
        this.typeId = typeId;
        this.fixedByteLength = fixedByteLength;
        this.fixedWidth = fixedWidth;
    }

    public int typeId() {
        return typeId;
    }

    public int fixedByteLength() {
        return fixedByteLength;
    }

    public boolean isFixedWidth() {
        return fixedWidth;
    }

    public boolean isNumeric() {
        return this == INT || this == BIGINT || this == DOUBLE;
    }

    public static DataType fromTypeId(int id) {
        for (DataType type : values()) {
            if (type.typeId == id) {
                return type;
            }
        }
        throw new IllegalArgumentException("Unknown DataType id: " + id);
    }

    public static DataType fromSqlName(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("DataType name cannot be null");
        }
        String normalized = raw.trim().toUpperCase();
        return switch (normalized) {
            case "INT", "INTEGER", "INT4" -> INT;
            case "BIGINT", "INT8", "LONG" -> BIGINT;
            case "DOUBLE", "FLOAT8", "FLOAT", "REAL", "NUMERIC", "DECIMAL" -> DOUBLE;
            case "BOOLEAN", "BOOL" -> BOOLEAN;
            case "VARCHAR", "TEXT", "CHAR", "STRING" -> VARCHAR;
            case "VARBINARY", "BYTEA", "BLOB", "BINARY" -> VARBINARY;
            case "TIMESTAMP", "DATETIME", "TIMESTAMPTZ", "DATE" -> TIMESTAMP;
            default -> throw new IllegalArgumentException("Unsupported SQL data type: " + raw);
        };
    }
}
