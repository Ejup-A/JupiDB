package io.jupidb.jdbc;

import java.sql.*;

public final class JupiDatabaseMetaData implements DatabaseMetaData {
    private final JupiConnection connection;

    public JupiDatabaseMetaData(JupiConnection connection) {
        this.connection = connection;
    }

    @Override public boolean allProceduresAreCallable() { return false; }
    @Override public boolean allTablesAreSelectable() { return true; }
    @Override public String getURL() { return connection.url(); }
    @Override public String getUserName() { return connection.username(); }
    @Override public boolean isReadOnly() { return connection.isReadOnly(); }
    @Override public boolean nullsAreSortedHigh() { return false; }
    @Override public boolean nullsAreSortedLow() { return true; }
    @Override public boolean nullsAreSortedAtStart() { return false; }
    @Override public boolean nullsAreSortedAtEnd() { return false; }
    @Override public String getDatabaseProductName() { return "JupiDB"; }
    @Override public String getDatabaseProductVersion() { return connection.serverVersion(); }
    @Override public String getDriverName() { return "JupiDB JDBC Driver"; }
    @Override public String getDriverVersion() { return "0.1.0"; }
    @Override public int getDriverMajorVersion() { return 0; }
    @Override public int getDriverMinorVersion() { return 1; }
    @Override public boolean usesLocalFiles() { return false; }
    @Override public boolean usesLocalFilePerTable() { return false; }
    @Override public boolean supportsMixedCaseIdentifiers() { return false; }
    @Override public boolean storesUpperCaseIdentifiers() { return false; }
    @Override public boolean storesLowerCaseIdentifiers() { return true; }
    @Override public boolean storesMixedCaseIdentifiers() { return false; }
    @Override public boolean supportsMixedCaseQuotedIdentifiers() { return true; }
    @Override public boolean storesUpperCaseQuotedIdentifiers() { return false; }
    @Override public boolean storesLowerCaseQuotedIdentifiers() { return false; }
    @Override public boolean storesMixedCaseQuotedIdentifiers() { return true; }
    @Override public String getIdentifierQuoteString() { return "\""; }
    @Override public String getSQLKeywords() { return "EXPLAIN,SHOW,DATABASES,TABLES,SERIALIZABLE"; }
    @Override public String getNumericFunctions() { return "ABS,ROUND"; }
    @Override public String getStringFunctions() { return "LOWER,UPPER,LENGTH"; }
    @Override public String getSystemFunctions() { return ""; }
    @Override public String getTimeDateFunctions() { return "NOW"; }
    @Override public String getSearchStringEscape() { return "\\"; }
    @Override public String getExtraNameCharacters() { return ""; }
    @Override public boolean supportsAlterTableWithAddColumn() { return true; }
    @Override public boolean supportsAlterTableWithDropColumn() { return true; }
    @Override public boolean supportsColumnAliasing() { return true; }
    @Override public boolean nullPlusNonNullIsNull() { return true; }
    @Override public boolean supportsConvert() { return false; }
    @Override public boolean supportsConvert(int fromType, int toType) { return false; }
    @Override public boolean supportsTableCorrelationNames() { return true; }
    @Override public boolean supportsDifferentTableCorrelationNames() { return true; }
    @Override public boolean supportsExpressionsInOrderBy() { return true; }
    @Override public boolean supportsOrderByUnrelated() { return true; }
    @Override public boolean supportsGroupBy() { return true; }
    @Override public boolean supportsGroupByUnrelated() { return true; }
    @Override public boolean supportsGroupByBeyondSelect() { return true; }
    @Override public boolean supportsLikeEscapeClause() { return false; }
    @Override public boolean supportsMultipleResultSets() { return false; }
    @Override public boolean supportsMultipleTransactions() { return true; }
    @Override public boolean supportsNonNullableColumns() { return true; }
    @Override public boolean supportsMinimumSQLGrammar() { return true; }
    @Override public boolean supportsCoreSQLGrammar() { return true; }
    @Override public boolean supportsExtendedSQLGrammar() { return false; }
    @Override public boolean supportsANSI92EntryLevelSQL() { return true; }
    @Override public boolean supportsANSI92IntermediateSQL() { return false; }
    @Override public boolean supportsANSI92FullSQL() { return false; }
    @Override public boolean supportsIntegrityEnhancementFacility() { return false; }
    @Override public boolean supportsOuterJoins() { return true; }
    @Override public boolean supportsFullOuterJoins() { return false; }
    @Override public boolean supportsLimitedOuterJoins() { return true; }
    @Override public String getSchemaTerm() { return "schema"; }
    @Override public String getProcedureTerm() { return "procedure"; }
    @Override public String getCatalogTerm() { return "database"; }
    @Override public boolean isCatalogAtStart() { return true; }
    @Override public String getCatalogSeparator() { return "."; }
    @Override public boolean supportsSchemasInDataManipulation() { return false; }
    @Override public boolean supportsSchemasInProcedureCalls() { return false; }
    @Override public boolean supportsSchemasInTableDefinitions() { return false; }
    @Override public boolean supportsSchemasInIndexDefinitions() { return false; }
    @Override public boolean supportsSchemasInPrivilegeDefinitions() { return false; }
    @Override public boolean supportsCatalogsInDataManipulation() { return false; }
    @Override public boolean supportsCatalogsInProcedureCalls() { return false; }
    @Override public boolean supportsCatalogsInTableDefinitions() { return false; }
    @Override public boolean supportsCatalogsInIndexDefinitions() { return false; }
    @Override public boolean supportsCatalogsInPrivilegeDefinitions() { return false; }
    @Override public boolean supportsPositionedDelete() { return false; }
    @Override public boolean supportsPositionedUpdate() { return false; }
    @Override public boolean supportsSelectForUpdate() { return false; }
    @Override public boolean supportsStoredProcedures() { return false; }
    @Override public boolean supportsSubqueriesInComparisons() { return false; }
    @Override public boolean supportsSubqueriesInExists() { return false; }
    @Override public boolean supportsSubqueriesInIns() { return false; }
    @Override public boolean supportsSubqueriesInQuantifieds() { return false; }
    @Override public boolean supportsCorrelatedSubqueries() { return false; }
    @Override public boolean supportsUnion() { return false; }
    @Override public boolean supportsUnionAll() { return false; }
    @Override public boolean supportsOpenCursorsAcrossCommit() { return false; }
    @Override public boolean supportsOpenCursorsAcrossRollback() { return false; }
    @Override public boolean supportsOpenStatementsAcrossCommit() { return true; }
    @Override public boolean supportsOpenStatementsAcrossRollback() { return true; }
    @Override public int getMaxBinaryLiteralLength() { return 0; }
    @Override public int getMaxCharLiteralLength() { return 0; }
    @Override public int getMaxColumnNameLength() { return 64; }
    @Override public int getMaxColumnsInGroupBy() { return 32; }
    @Override public int getMaxColumnsInIndex() { return 8; }
    @Override public int getMaxColumnsInOrderBy() { return 32; }
    @Override public int getMaxColumnsInSelect() { return 128; }
    @Override public int getMaxColumnsInTable() { return 128; }
    @Override public int getMaxConnections() { return 128; }
    @Override public int getMaxCursorNameLength() { return 64; }
    @Override public int getMaxIndexLength() { return 1024; }
    @Override public int getMaxSchemaNameLength() { return 64; }
    @Override public int getMaxProcedureNameLength() { return 0; }
    @Override public int getMaxCatalogNameLength() { return 64; }
    @Override public int getMaxRowSize() { return 4096; }
    @Override public boolean doesMaxRowSizeIncludeBlobs() { return true; }
    @Override public int getMaxStatementLength() { return 65536; }
    @Override public int getMaxStatements() { return 0; }
    @Override public int getMaxTableNameLength() { return 64; }
    @Override public int getMaxTablesInSelect() { return 16; }
    @Override public int getMaxUserNameLength() { return 32; }
    @Override public int getDefaultTransactionIsolation() { return Connection.TRANSACTION_SERIALIZABLE; }
    @Override public boolean supportsTransactions() { return true; }
    @Override public boolean supportsTransactionIsolationLevel(int level) {
        return level == Connection.TRANSACTION_READ_COMMITTED || level == Connection.TRANSACTION_SERIALIZABLE;
    }
    @Override public boolean supportsDataDefinitionAndDataManipulationTransactions() { return true; }
    @Override public boolean supportsDataManipulationTransactionsOnly() { return false; }
    @Override public boolean dataDefinitionCausesTransactionCommit() { return false; }
    @Override public boolean dataDefinitionIgnoredInTransactions() { return false; }
    @Override public ResultSet getProcedures(String c, String s, String p) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public ResultSet getProcedureColumns(String c, String s, String p, String col) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public ResultSet getTables(String c, String s, String t, String[] types) throws SQLException {
        return connection.createStatement().executeQuery("SHOW TABLES");
    }
    @Override public ResultSet getSchemas() throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public ResultSet getCatalogs() throws SQLException {
        return connection.createStatement().executeQuery("SHOW DATABASES");
    }
    @Override public ResultSet getTableTypes() throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public ResultSet getColumns(String c, String s, String t, String col) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public ResultSet getColumnPrivileges(String c, String s, String t, String col) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public ResultSet getTablePrivileges(String c, String s, String t) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public ResultSet getBestRowIdentifier(String c, String s, String t, int scope, boolean nullable) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public ResultSet getVersionColumns(String c, String s, String t) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public ResultSet getPrimaryKeys(String c, String s, String t) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public ResultSet getImportedKeys(String c, String s, String t) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public ResultSet getExportedKeys(String c, String s, String t) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public ResultSet getCrossReference(String pc, String ps, String pt, String fc, String fs, String ft) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public ResultSet getTypeInfo() throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public ResultSet getIndexInfo(String c, String s, String t, boolean unique, boolean approximate) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public boolean supportsResultSetType(int type) { return type == ResultSet.TYPE_FORWARD_ONLY; }
    @Override public boolean supportsResultSetConcurrency(int type, int concurrency) {
        return type == ResultSet.TYPE_FORWARD_ONLY && concurrency == ResultSet.CONCUR_READ_ONLY;
    }
    @Override public boolean ownUpdatesAreVisible(int type) { return false; }
    @Override public boolean ownDeletesAreVisible(int type) { return false; }
    @Override public boolean ownInsertsAreVisible(int type) { return false; }
    @Override public boolean othersUpdatesAreVisible(int type) { return false; }
    @Override public boolean othersDeletesAreVisible(int type) { return false; }
    @Override public boolean othersInsertsAreVisible(int type) { return false; }
    @Override public boolean updatesAreDetected(int type) { return false; }
    @Override public boolean deletesAreDetected(int type) { return false; }
    @Override public boolean insertsAreDetected(int type) { return false; }
    @Override public boolean supportsBatchUpdates() { return false; }
    @Override public ResultSet getUDTs(String c, String s, String t, int[] types) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public Connection getConnection() { return connection; }
    @Override public boolean supportsSavepoints() { return false; }
    @Override public boolean supportsNamedParameters() { return false; }
    @Override public boolean supportsMultipleOpenResults() { return false; }
    @Override public boolean supportsGetGeneratedKeys() { return false; }
    @Override public ResultSet getSuperTypes(String c, String s, String t) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public ResultSet getSuperTables(String c, String s, String t) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public ResultSet getAttributes(String c, String s, String t, String attr) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public boolean supportsResultSetHoldability(int holdability) { return holdability == ResultSet.CLOSE_CURSORS_AT_COMMIT; }
    @Override public int getResultSetHoldability() { return ResultSet.CLOSE_CURSORS_AT_COMMIT; }
    @Override public int getDatabaseMajorVersion() { return 0; }
    @Override public int getDatabaseMinorVersion() { return 1; }
    @Override public int getJDBCMajorVersion() { return 4; }
    @Override public int getJDBCMinorVersion() { return 3; }
    @Override public int getSQLStateType() { return sqlStateSQL; }
    @Override public boolean locatorsUpdateCopy() { return false; }
    @Override public boolean supportsStatementPooling() { return false; }
    @Override public RowIdLifetime getRowIdLifetime() { return RowIdLifetime.ROWID_UNSUPPORTED; }
    @Override public ResultSet getSchemas(String catalog, String schemaPattern) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public boolean supportsStoredFunctionsUsingCallSyntax() { return false; }
    @Override public boolean autoCommitFailureClosesAllResultSets() { return false; }
    @Override public ResultSet getClientInfoProperties() throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public ResultSet getFunctions(String c, String s, String f) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public ResultSet getFunctionColumns(String c, String s, String f, String col) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public ResultSet getPseudoColumns(String c, String s, String t, String col) throws SQLException { throw new SQLFeatureNotSupportedException(); }
    @Override public boolean generatedKeyAlwaysReturned() { return false; }
    @Override public <T> T unwrap(Class<T> iface) throws SQLException {
        if (iface.isInstance(this)) return iface.cast(this);
        throw new SQLException("Not a wrapper");
    }
    @Override public boolean isWrapperFor(Class<?> iface) { return iface.isInstance(this); }
}
