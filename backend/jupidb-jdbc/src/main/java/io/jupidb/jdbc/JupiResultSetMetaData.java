package io.jupidb.jdbc;

import io.jupidb.core.DataType;
import io.jupidb.query.QueryResult;

import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Types;
import java.util.List;

public final class JupiResultSetMetaData implements ResultSetMetaData {
    private final List<QueryResult.ColumnInfo> columns;

    public JupiResultSetMetaData(List<QueryResult.ColumnInfo> columns) {
        this.columns = columns;
    }

    private QueryResult.ColumnInfo col(int column) throws SQLException {
        if (column < 1 || column > columns.size()) {
            throw new SQLException("Column index out of range: " + column);
        }
        return columns.get(column - 1);
    }

    @Override public int getColumnCount() { return columns.size(); }
    @Override public boolean isAutoIncrement(int c) { return false; }
    @Override public boolean isCaseSensitive(int c) { return true; }
    @Override public boolean isSearchable(int c) { return true; }
    @Override public boolean isCurrency(int c) { return false; }
    @Override public int isNullable(int c) { return columnNullableUnknown; }
    @Override public boolean isSigned(int c) { return true; }
    @Override public int getColumnDisplaySize(int c) { return 32; }
    @Override public String getColumnLabel(int c) throws SQLException { return col(c).name(); }
    @Override public String getColumnName(int c) throws SQLException { return col(c).name(); }
    @Override public String getSchemaName(int c) { return "public"; }
    @Override public int getPrecision(int c) { return 0; }
    @Override public int getScale(int c) { return 0; }
    @Override public String getTableName(int c) { return ""; }
    @Override public String getCatalogName(int c) { return ""; }

    @Override
    public int getColumnType(int c) throws SQLException {
        DataType dt = col(c).type();
        return switch (dt) {
            case INT -> Types.INTEGER;
            case BIGINT -> Types.BIGINT;
            case DOUBLE -> Types.DOUBLE;
            case BOOLEAN -> Types.BOOLEAN;
            case VARCHAR -> Types.VARCHAR;
            case TIMESTAMP -> Types.TIMESTAMP;
            case VARBINARY -> Types.VARBINARY;
            case NULL -> Types.NULL;
        };
    }

    @Override public String getColumnTypeName(int c) throws SQLException { return col(c).type().name(); }
    @Override public boolean isReadOnly(int c) { return true; }
    @Override public boolean isWritable(int c) { return false; }
    @Override public boolean isDefinitelyWritable(int c) { return false; }
    @Override public String getColumnClassName(int c) throws SQLException { return col(c).type().name(); }
    @Override public <T> T unwrap(Class<T> iface) throws SQLException {
        if (iface.isInstance(this)) return iface.cast(this);
        throw new SQLException("Not a wrapper");
    }
    @Override public boolean isWrapperFor(Class<?> iface) { return iface.isInstance(this); }
}
