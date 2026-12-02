package io.jupidb.jdbc;

import io.jupidb.core.Value;
import io.jupidb.protocol.WireClient;
import io.jupidb.query.QueryResult;

import java.io.IOException;
import java.sql.*;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.Executor;

public final class JupiConnection implements Connection {
    private final WireClient client;
    private final String url;
    private String catalog;
    private boolean autoCommit = true;
    private boolean readOnly = false;
    private int isolation = TRANSACTION_SERIALIZABLE;
    private boolean closed = false;

    public JupiConnection(WireClient client, String url, String catalog) {
        this.client = client;
        this.url = url;
        this.catalog = catalog;
    }

    QueryResult executeWire(String sql, List<Value> params) throws SQLException {
        ensureOpen();
        try {
            return client.execute(sql, params);
        } catch (IOException | RuntimeException e) {
            throw new SQLException(e.getMessage(), "42000", e);
        }
    }

    String url() { return url; }
    String username() { return client.authInfo().username(); }
    String serverVersion() { return client.authInfo().serverVersion(); }

    private void ensureOpen() throws SQLException {
        if (closed || client.isClosed()) {
            throw new SQLException("Connection is closed", "08003");
        }
    }

    @Override
    public Statement createStatement() throws SQLException {
        ensureOpen();
        return new JupiStatement(this);
    }

    @Override
    public PreparedStatement prepareStatement(String sql) throws SQLException {
        ensureOpen();
        return new JupiPreparedStatement(this, sql);
    }

    @Override
    public void setAutoCommit(boolean autoCommit) throws SQLException {
        ensureOpen();
        if (this.autoCommit == autoCommit) return;
        if (!autoCommit) {
            executeWire(isolation == TRANSACTION_READ_COMMITTED ? "BEGIN READ COMMITTED" : "BEGIN SERIALIZABLE", List.of());
        } else {
            executeWire("COMMIT", List.of());
        }
        this.autoCommit = autoCommit;
    }

    @Override
    public boolean getAutoCommit() throws SQLException {
        ensureOpen();
        return autoCommit;
    }

    @Override
    public void commit() throws SQLException {
        ensureOpen();
        if (autoCommit) return;
        executeWire("COMMIT", List.of());
        executeWire(isolation == TRANSACTION_READ_COMMITTED ? "BEGIN READ COMMITTED" : "BEGIN SERIALIZABLE", List.of());
    }

    @Override
    public void rollback() throws SQLException {
        ensureOpen();
        if (autoCommit) return;
        executeWire("ROLLBACK", List.of());
        executeWire(isolation == TRANSACTION_READ_COMMITTED ? "BEGIN READ COMMITTED" : "BEGIN SERIALIZABLE", List.of());
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            client.close();
        }
    }

    @Override
    public boolean isClosed() {
        return closed || client.isClosed();
    }

    @Override
    public DatabaseMetaData getMetaData() throws SQLException {
        ensureOpen();
        return new JupiDatabaseMetaData(this);
    }

    @Override
    public void setReadOnly(boolean readOnly) { this.readOnly = readOnly; }

    @Override
    public boolean isReadOnly() { return readOnly; }

    @Override
    public void setCatalog(String catalog) throws SQLException {
        ensureOpen();
        if (catalog != null && !catalog.equalsIgnoreCase(this.catalog)) {
            executeWire("USE " + catalog, List.of());
            this.catalog = catalog;
        }
    }

    @Override
    public String getCatalog() { return catalog; }

    @Override
    public void setTransactionIsolation(int level) throws SQLException {
        ensureOpen();
        if (level != TRANSACTION_READ_COMMITTED && level != TRANSACTION_SERIALIZABLE) {
            throw new SQLFeatureNotSupportedException("Unsupported isolation level: " + level);
        }
        this.isolation = level;
    }

    @Override
    public int getTransactionIsolation() { return isolation; }

    @Override
    public boolean isValid(int timeout) {
        if (isClosed()) return false;
        try {
            client.ping();
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    @Override public SQLWarning getWarnings() { return null; }
    @Override public void clearWarnings() {}
    @Override public String nativeSQL(String sql) { return sql; }
    @Override public CallableStatement prepareCall(String sql) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public Statement createStatement(int a, int b) throws SQLException { return createStatement(); }
    @Override public PreparedStatement prepareStatement(String s, int a, int b) throws SQLException { return prepareStatement(s); }
    @Override public CallableStatement prepareCall(String s, int a, int b) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public Map<String, Class<?>> getTypeMap() throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void setTypeMap(Map<String, Class<?>> map) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void setHoldability(int holdability) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public int getHoldability() { return ResultSet.CLOSE_CURSORS_AT_COMMIT; }
    @Override public Savepoint setSavepoint() throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public Savepoint setSavepoint(String name) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void rollback(Savepoint savepoint) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void releaseSavepoint(Savepoint savepoint) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public Statement createStatement(int a, int b, int c) throws SQLException { return createStatement(); }
    @Override public PreparedStatement prepareStatement(String s, int a, int b, int c) throws SQLException { return prepareStatement(s); }
    @Override public CallableStatement prepareCall(String s, int a, int b, int c) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public PreparedStatement prepareStatement(String s, int autoGeneratedKeys) throws SQLException { return prepareStatement(s); }
    @Override public PreparedStatement prepareStatement(String s, int[] colIdx) throws SQLException { return prepareStatement(s); }
    @Override public PreparedStatement prepareStatement(String s, String[] colNames) throws SQLException { return prepareStatement(s); }
    @Override public Clob createClob() throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public Blob createBlob() throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public NClob createNClob() throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public SQLXML createSQLXML() throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void setClientInfo(String name, String value) {}
    @Override public void setClientInfo(Properties properties) {}
    @Override public String getClientInfo(String name) { return null; }
    @Override public Properties getClientInfo() { return new Properties(); }
    @Override public Array createArrayOf(String typeName, Object[] elements) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public Struct createStruct(String typeName, Object[] attributes) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public void setSchema(String schema) {}
    @Override public String getSchema() { return "public"; }
    @Override public void abort(Executor executor) { close(); }
    @Override public void setNetworkTimeout(Executor executor, int milliseconds) {}
    @Override public int getNetworkTimeout() { return 0; }
    @Override public <T> T unwrap(Class<T> iface) throws SQLException {
        if (iface.isInstance(this)) return iface.cast(this);
        throw new SQLException("Not a wrapper");
    }
    @Override public boolean isWrapperFor(Class<?> iface) { return iface.isInstance(this); }
}
