package io.jupidb.core;

import java.util.Objects;

/**
 * Column schema metadata definition.
 */
public record ColumnDefinition(
        String name,
        DataType type,
        boolean nullable,
        boolean primaryKey,
        boolean unique,
        Value defaultValue
) {
    public ColumnDefinition {
        Objects.requireNonNull(name, "Column name cannot be null");
        Objects.requireNonNull(type, "Column type cannot be null");
        if (name.isBlank()) {
            throw new IllegalArgumentException("Column name cannot be blank");
        }
        if (primaryKey) {
            nullable = false;
            unique = true;
        }
        if (defaultValue == null) {
            defaultValue = Value.NullValue.INSTANCE;
        }
    }

    public static ColumnDefinition of(String name, DataType type) {
        return new ColumnDefinition(name, type, true, false, false, Value.NullValue.INSTANCE);
    }

    public static ColumnDefinition primaryKey(String name, DataType type) {
        return new ColumnDefinition(name, type, false, true, true, Value.NullValue.INSTANCE);
    }
}
