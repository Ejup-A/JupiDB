package io.jupidb.jdbc;

import io.jupidb.core.Value;
import io.jupidb.query.QueryResult;

import java.io.InputStream;
import java.io.Reader;
import java.math.BigDecimal;
import java.net.URL;
import java.sql.*;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

public final class JupiPreparedStatement extends JupiStatement implements PreparedStatement {
    private final String sql;
    private final List<Value> params = new ArrayList<>();

    public JupiPreparedStatement(JupiConnection connection, String sql) {
        super(connection);
        this.sql = sql;
    }

    private void setParam(int index1Based, Value val) throws SQLException {
        ensureOpen();
        if (index1Based < 1) throw new SQLException("Parameter index must be >= 1");
        while (params.size() < index1Based) {
            params.add(Value.NullValue.INSTANCE);
        }
        params.set(index1Based - 1, val == null ? Value.NullValue.INSTANCE : val);
    }

    @Override
    public ResultSet executeQuery() throws SQLException {
        ensureOpen();
        QueryResult res = connection.executeWire(sql, List.copyOf(params));
        this.updateCount = -1;
        this.currentResultSet = new JupiResultSet(this, res);
        return currentResultSet;
    }

    @Override
    public int executeUpdate() throws SQLException {
        ensureOpen();
        QueryResult res = connection.executeWire(sql, List.copyOf(params));
        this.currentResultSet = null;
        this.updateCount = (int) res.affectedRows();
        return this.updateCount;
    }

    @Override
    public boolean execute() throws SQLException {
        ensureOpen();
        QueryResult res = connection.executeWire(sql, List.copyOf(params));
        if (!res.columns().isEmpty()) {
            this.currentResultSet = new JupiResultSet(this, res);
            this.updateCount = -1;
            return true;
        }
        this.currentResultSet = null;
        this.updateCount = (int) res.affectedRows();
        return false;
    }

    @Override public void clearParameters() { params.clear(); }
    @Override public void setNull(int i, int sqlType) throws SQLException { setParam(i, Value.NullValue.INSTANCE); }
    @Override public void setBoolean(int i, boolean x) throws SQLException { setParam(i, new Value.BooleanValue(x)); }
    @Override public void setByte(int i, byte x) throws SQLException { setParam(i, new Value.IntValue(x)); }
    @Override public void setShort(int i, short x) throws SQLException { setParam(i, new Value.IntValue(x)); }
    @Override public void setInt(int i, int x) throws SQLException { setParam(i, new Value.IntValue(x)); }
    @Override public void setLong(int i, long x) throws SQLException { setParam(i, new Value.BigIntValue(x)); }
    @Override public void setFloat(int i, float x) throws SQLException { setParam(i, new Value.DoubleValue(x)); }
    @Override public void setDouble(int i, double x) throws SQLException { setParam(i, new Value.DoubleValue(x)); }
    @Override public void setBigDecimal(int i, BigDecimal x) throws SQLException { setParam(i, x == null ? Value.NullValue.INSTANCE : new Value.DoubleValue(x.doubleValue())); }
    @Override public void setString(int i, String x) throws SQLException { setParam(i, x == null ? Value.NullValue.INSTANCE : new Value.VarcharValue(x)); }
    @Override public void setBytes(int i, byte[] x) throws SQLException { setParam(i, x == null ? Value.NullValue.INSTANCE : new Value.VarBinaryValue(x)); }
    @Override public void setTimestamp(int i, Timestamp x) throws SQLException { setParam(i, x == null ? Value.NullValue.INSTANCE : new Value.TimestampValue(x.getTime())); }
    @Override public void setDate(int i, Date x) throws SQLException { setParam(i, x == null ? Value.NullValue.INSTANCE : new Value.TimestampValue(x.getTime())); }
    @Override public void setTime(int i, Time x) throws SQLException { setParam(i, x == null ? Value.NullValue.INSTANCE : new Value.TimestampValue(x.getTime())); }

    @Override
    public void setObject(int i, Object x) throws SQLException {
        switch (x) {
            case null -> setParam(i, Value.NullValue.INSTANCE);
            case Integer iv -> setInt(i, iv);
            case Long lv -> setLong(i, lv);
            case Double dv -> setDouble(i, dv);
            case Float fv -> setFloat(i, fv);
            case Boolean bv -> setBoolean(i, bv);
            case String sv -> setString(i, sv);
            case Timestamp tv -> setTimestamp(i, tv);
            case byte[] bytes -> setBytes(i, bytes);
            default -> setString(i, x.toString());
        }
    }

    @Override public void setAsciiStream(int p, InputStream x, int l) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void setUnicodeStream(int p, InputStream x, int l) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void setBinaryStream(int p, InputStream x, int l) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void setObject(int p, Object x, int t) throws SQLException { setObject(p, x); }
    @Override public void addBatch() throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void setCharacterStream(int p, Reader r, int l) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void setRef(int p, Ref x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void setBlob(int p, Blob x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void setClob(int p, Clob x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void setArray(int p, Array x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public ResultSetMetaData getMetaData() { return null; }
    @Override public void setDate(int p, Date x, Calendar cal) throws SQLException { setDate(p, x); }
    @Override public void setTime(int p, Time x, Calendar cal) throws SQLException { setTime(p, x); }
    @Override public void setTimestamp(int p, Timestamp x, Calendar cal) throws SQLException { setTimestamp(p, x); }
    @Override public void setNull(int p, int sqlType, String typeName) throws SQLException { setNull(p, sqlType); }
    @Override public void setURL(int p, URL x) throws SQLException { setString(p, x == null ? null : x.toString()); }
    @Override public ParameterMetaData getParameterMetaData() throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void setRowId(int p, RowId x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void setNString(int p, String value) throws SQLException { setString(p, value); }
    @Override public void setNCharacterStream(int p, Reader value, long length) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void setNClob(int p, NClob value) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void setClob(int p, Reader reader, long length) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void setBlob(int p, InputStream inputStream, long length) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void setNClob(int p, Reader reader, long length) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void setSQLXML(int p, SQLXML xmlObject) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void setObject(int p, Object x, int t, int scaleOrLength) throws SQLException { setObject(p, x); }
    @Override public void setAsciiStream(int p, InputStream x, long length) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void setBinaryStream(int p, InputStream x, long length) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void setCharacterStream(int p, Reader reader, long length) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void setAsciiStream(int p, InputStream x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void setBinaryStream(int p, InputStream x) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void setCharacterStream(int p, Reader reader) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void setNCharacterStream(int p, Reader value) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void setClob(int p, Reader reader) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void setBlob(int p, InputStream inputStream) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void setNClob(int p, Reader reader) throws SQLException { throw new SQLFeatureNotSupportedException(); }
}
