package io.jupidb.jdbc;

import io.jupidb.core.Value;
import io.jupidb.query.QueryResult;

import java.io.InputStream;
import java.io.Reader;
import java.math.BigDecimal;
import java.net.URL;
import java.sql.*;
import java.util.Calendar;
import java.util.List;
import java.util.Map;

public final class JupiResultSet implements ResultSet {
    private final Statement statement;
    private final QueryResult result;
    private int cursor = -1;
    private boolean lastWasNull = false;
    private boolean closed = false;

    public JupiResultSet(Statement statement, QueryResult result) {
        this.statement = statement;
        this.result = result;
    }

    @Override
    public boolean next() throws SQLException {
        if (closed) throw new SQLException("ResultSet is closed");
        if (cursor + 1 < result.rows().size()) {
            cursor++;
            return true;
        }
        return false;
    }

    @Override
    public void close() { closed = true; }

    @Override
    public boolean isClosed() { return closed; }

    @Override
    public boolean wasNull() { return lastWasNull; }

    private Value valueAt(int columnIndex) throws SQLException {
        if (closed) throw new SQLException("ResultSet is closed");
        if (cursor < 0 || cursor >= result.rows().size()) {
            throw new SQLException("Invalid row cursor position");
        }
        List<Value> row = result.rows().get(cursor);
        if (columnIndex < 1 || columnIndex > row.size()) {
            throw new SQLException("Column index out of range: " + columnIndex);
        }
        Value v = row.get(columnIndex - 1);
        lastWasNull = (v == null || v.isNull());
        return v;
    }

    @Override
    public int findColumn(String columnLabel) throws SQLException {
        for (int i = 0; i < result.columns().size(); i++) {
            if (result.columns().get(i).name().equalsIgnoreCase(columnLabel)) {
                return i + 1;
            }
        }
        throw new SQLException("Unknown column label: " + columnLabel);
    }

    @Override public String getString(int col) throws SQLException {
        Value v = valueAt(col);
        return v.isNull() ? null : v.displayString();
    }
    @Override public String getString(String label) throws SQLException { return getString(findColumn(label)); }

    @Override public boolean getBoolean(int col) throws SQLException {
        Value v = valueAt(col);
        if (v.isNull()) return false;
        if (v instanceof Value.BooleanValue b) return b.value();
        return Boolean.parseBoolean(v.displayString());
    }
    @Override public boolean getBoolean(String label) throws SQLException { return getBoolean(findColumn(label)); }

    @Override public int getInt(int col) throws SQLException {
        Value v = valueAt(col);
        if (v.isNull()) return 0;
        if (v.toJavaObject() instanceof Number n) return n.intValue();
        return Integer.parseInt(v.displayString());
    }
    @Override public int getInt(String label) throws SQLException { return getInt(findColumn(label)); }

    @Override public long getLong(int col) throws SQLException {
        Value v = valueAt(col);
        if (v.isNull()) return 0L;
        if (v.toJavaObject() instanceof Number n) return n.longValue();
        return Long.parseLong(v.displayString());
    }
    @Override public long getLong(String label) throws SQLException { return getLong(findColumn(label)); }

    @Override public double getDouble(int col) throws SQLException {
        Value v = valueAt(col);
        if (v.isNull()) return 0.0;
        if (v.toJavaObject() instanceof Number n) return n.doubleValue();
        return Double.parseDouble(v.displayString());
    }
    @Override public double getDouble(String label) throws SQLException { return getDouble(findColumn(label)); }

    @Override public float getFloat(int col) throws SQLException { return (float) getDouble(col); }
    @Override public float getFloat(String label) throws SQLException { return getFloat(findColumn(label)); }
    @Override public short getShort(int col) throws SQLException { return (short) getInt(col); }
    @Override public short getShort(String label) throws SQLException { return getShort(findColumn(label)); }
    @Override public byte getByte(int col) throws SQLException { return (byte) getInt(col); }
    @Override public byte getByte(String label) throws SQLException { return getByte(findColumn(label)); }

    @Override public byte[] getBytes(int col) throws SQLException {
        Value v = valueAt(col);
        if (v.isNull()) return null;
        if (v instanceof Value.VarBinaryValue b) return b.value();
        return v.displayString().getBytes();
    }
    @Override public byte[] getBytes(String label) throws SQLException { return getBytes(findColumn(label)); }

    @Override public Object getObject(int col) throws SQLException {
        Value v = valueAt(col);
        return v.isNull() ? null : v.toJavaObject();
    }
    @Override public Object getObject(String label) throws SQLException { return getObject(findColumn(label)); }

    @Override public Timestamp getTimestamp(int col) throws SQLException {
        Value v = valueAt(col);
        if (v.isNull()) return null;
        if (v instanceof Value.TimestampValue ts) return new Timestamp(ts.epochMillis());
        return new Timestamp(getLong(col));
    }
    @Override public Timestamp getTimestamp(String label) throws SQLException { return getTimestamp(findColumn(label)); }

    @Override public ResultSetMetaData getMetaData() { return new JupiResultSetMetaData(result.columns()); }
    @Override public Statement getStatement() { return statement; }

    // Standard ResultSet stubs / defaults for forward-only read-only result sets
    @Override public BigDecimal getBigDecimal(int c, int s) throws SQLException { return getBigDecimal(c); }
    @Override public BigDecimal getBigDecimal(String l, int s) throws SQLException { return getBigDecimal(findColumn(l)); }
    @Override public BigDecimal getBigDecimal(int c) throws SQLException { Value v = valueAt(c); return v.isNull() ? null : new BigDecimal(v.displayString()); }
    @Override public BigDecimal getBigDecimal(String l) throws SQLException { return getBigDecimal(findColumn(l)); }
    @Override public Date getDate(int c) throws SQLException { Timestamp t = getTimestamp(c); return t == null ? null : new Date(t.getTime()); }
    @Override public Date getDate(String l) throws SQLException { return getDate(findColumn(l)); }
    @Override public Time getTime(int c) throws SQLException { Timestamp t = getTimestamp(c); return t == null ? null : new Time(t.getTime()); }
    @Override public Time getTime(String l) throws SQLException { return getTime(findColumn(l)); }
    @Override public InputStream getAsciiStream(int c) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public InputStream getUnicodeStream(int c) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public InputStream getBinaryStream(int c) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public InputStream getAsciiStream(String l) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public InputStream getUnicodeStream(String l) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public InputStream getBinaryStream(String l) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public SQLWarning getWarnings() { return null; }
    @Override public void clearWarnings() {}
    @Override public String getCursorName() throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public Reader getCharacterStream(int c) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public Reader getCharacterStream(String l) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public boolean isBeforeFirst() { return cursor < 0 && !result.rows().isEmpty(); }
    @Override public boolean isAfterLast() { return cursor >= result.rows().size(); }
    @Override public boolean isFirst() { return cursor == 0 && !result.rows().isEmpty(); }
    @Override public boolean isLast() { return !result.rows().isEmpty() && cursor == result.rows().size() - 1; }
    @Override public void beforeFirst() throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void afterLast() throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public boolean first() throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public boolean last() throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public int getRow() { return cursor + 1; }
    @Override public boolean absolute(int row) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public boolean relative(int rows) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public boolean previous() throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void setFetchDirection(int direction) {}
    @Override public int getFetchDirection() { return FETCH_FORWARD; }
    @Override public void setFetchSize(int rows) {}
    @Override public int getFetchSize() { return 0; }
    @Override public int getType() { return TYPE_FORWARD_ONLY; }
    @Override public int getConcurrency() { return CONCUR_READ_ONLY; }
    @Override public boolean rowUpdated() { return false; }
    @Override public boolean rowInserted() { return false; }
    @Override public boolean rowDeleted() { return false; }
    @Override public void updateNull(int c) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateBoolean(int c, boolean x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateByte(int c, byte x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateShort(int c, short x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateInt(int c, int x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateLong(int c, long x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateFloat(int c, float x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateDouble(int c, double x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateBigDecimal(int c, BigDecimal x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateString(int c, String x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateBytes(int c, byte[] x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateDate(int c, Date x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateTime(int c, Time x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateTimestamp(int c, Timestamp x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateAsciiStream(int c, InputStream x, int l) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateBinaryStream(int c, InputStream x, int l) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateCharacterStream(int c, Reader x, int l) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateObject(int c, Object x, int scaleOrLength) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateObject(int c, Object x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateNull(String l) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateBoolean(String l, boolean x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateByte(String l, byte x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateShort(String l, short x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateInt(String l, int x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateLong(String l, long x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateFloat(String l, float x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateDouble(String l, double x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateBigDecimal(String l, BigDecimal x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateString(String l, String x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateBytes(String l, byte[] x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateDate(String l, Date x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateTime(String l, Time x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateTimestamp(String l, Timestamp x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateAsciiStream(String l, InputStream x, int l2) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateBinaryStream(String l, InputStream x, int l2) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateCharacterStream(String l, Reader r, int l2) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateObject(String l, Object x, int s) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateObject(String l, Object x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void insertRow() throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateRow() throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void deleteRow() throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void refreshRow() throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void cancelRowUpdates() throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void moveToInsertRow() throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void moveToCurrentRow() throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public Object getObject(int c, Map<String, Class<?>> map) throws SQLException { return getObject(c); }
    @Override public Ref getRef(int c) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public Blob getBlob(int c) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public Clob getClob(int c) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public Array getArray(int c) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public Object getObject(String l, Map<String, Class<?>> map) throws SQLException { return getObject(l); }
    @Override public Ref getRef(String l) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public Blob getBlob(String l) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public Clob getClob(String l) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public Array getArray(String l) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public Date getDate(int c, Calendar cal) throws SQLException { return getDate(c); }
    @Override public Date getDate(String l, Calendar cal) throws SQLException { return getDate(l); }
    @Override public Time getTime(int c, Calendar cal) throws SQLException { return getTime(c); }
    @Override public Time getTime(String l, Calendar cal) throws SQLException { return getTime(l); }
    @Override public Timestamp getTimestamp(int c, Calendar cal) throws SQLException { return getTimestamp(c); }
    @Override public Timestamp getTimestamp(String l, Calendar cal) throws SQLException { return getTimestamp(l); }
    @Override public URL getURL(int c) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public URL getURL(String l) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateRef(int c, Ref x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateRef(String l, Ref x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateBlob(int c, Blob x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateBlob(String l, Blob x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateClob(int c, Clob x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateClob(String l, Clob x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateArray(int c, Array x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateArray(String l, Array x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public RowId getRowId(int c) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public RowId getRowId(String l) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateRowId(int c, RowId x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateRowId(String l, RowId x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public int getHoldability() { return CLOSE_CURSORS_AT_COMMIT; }
    @Override public void updateNString(int c, String nString) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateNString(String l, String nString) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateNClob(int c, NClob nClob) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateNClob(String l, NClob nClob) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public NClob getNClob(int c) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public NClob getNClob(String l) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public SQLXML getSQLXML(int c) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public SQLXML getSQLXML(String l) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateSQLXML(int c, SQLXML xmlObject) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateSQLXML(String l, SQLXML xmlObject) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public String getNString(int c) throws SQLException { return getString(c); }
    @Override public String getNString(String l) throws SQLException { return getString(l); }
    @Override public Reader getNCharacterStream(int c) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public Reader getNCharacterStream(String l) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateNCharacterStream(int c, Reader x, long l) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateNCharacterStream(String l, Reader r, long len) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateAsciiStream(int c, InputStream x, long l) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateBinaryStream(int c, InputStream x, long l) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateCharacterStream(int c, Reader x, long l) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateAsciiStream(String l, InputStream x, long len) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateBinaryStream(String l, InputStream x, long len) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateCharacterStream(String l, Reader r, long len) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateBlob(int c, InputStream is, long l) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateBlob(String l, InputStream is, long len) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateClob(int c, Reader r, long l) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateClob(String l, Reader r, long len) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateNClob(int c, Reader r, long l) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateNClob(String l, Reader r, long len) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateNCharacterStream(int c, Reader x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateNCharacterStream(String l, Reader r) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateAsciiStream(int c, InputStream x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateBinaryStream(int c, InputStream x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateCharacterStream(int c, Reader x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateAsciiStream(String l, InputStream x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateBinaryStream(String l, InputStream x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateCharacterStream(String l, Reader r) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateBlob(int c, InputStream is) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateBlob(String l, InputStream is) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateClob(int c, Reader r) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateClob(String l, Reader r) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateNClob(int c, Reader r) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void updateNClob(String l, Reader r) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public <T> T getObject(int c, Class<T> type) throws SQLException { return type.cast(getObject(c)); }
    @Override public <T> T getObject(String l, Class<T> type) throws SQLException { return type.cast(getObject(l)); }
    @Override public <T> T unwrap(Class<T> iface) throws SQLException {
        if (iface.isInstance(this)) return iface.cast(this);
        throw new SQLException("Not a wrapper");
    }
    @Override public boolean isWrapperFor(Class<?> iface) { return iface.isInstance(this); }
}
