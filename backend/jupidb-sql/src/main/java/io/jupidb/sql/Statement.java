package io.jupidb.sql;

import io.jupidb.core.ColumnDefinition;

import java.util.List;

/**
 * SQL Statement AST nodes covering DDL, DML, Queries, Transactions, and Diagnostics.
 */
public sealed interface Statement
        permits Statement.CreateDatabaseStmt, Statement.DropDatabaseStmt, Statement.UseDatabaseStmt,
                Statement.ShowDatabasesStmt, Statement.ShowTablesStmt,
                Statement.CreateTableStmt, Statement.DropTableStmt,
                Statement.AlterTableAddColumnStmt, Statement.AlterTableDropColumnStmt,
                Statement.CreateIndexStmt, Statement.DropIndexStmt,
                Statement.InsertStmt, Statement.SelectStmt, Statement.UpdateStmt, Statement.DeleteStmt,
                Statement.BeginStmt, Statement.CommitStmt, Statement.RollbackStmt,
                Statement.ExplainStmt {

    record CreateDatabaseStmt(String name, boolean ifNotExists) implements Statement {}

    record DropDatabaseStmt(String name, boolean ifExists) implements Statement {}

    record UseDatabaseStmt(String name) implements Statement {}

    record ShowDatabasesStmt() implements Statement {}

    record ShowTablesStmt() implements Statement {}

    record CreateTableStmt(
            String tableName,
            boolean ifNotExists,
            List<ColumnDefinition> columns,
            List<String> primaryKeyColumns
    ) implements Statement {}

    record DropTableStmt(String tableName, boolean ifExists) implements Statement {}

    record AlterTableAddColumnStmt(String tableName, ColumnDefinition column) implements Statement {}

    record AlterTableDropColumnStmt(String tableName, String columnName) implements Statement {}

    record CreateIndexStmt(
            String indexName,
            String tableName,
            List<String> columnNames,
            boolean unique,
            boolean ifNotExists
    ) implements Statement {}

    record DropIndexStmt(String indexName, boolean ifExists) implements Statement {}

    record InsertStmt(
            String tableName,
            List<String> columns,
            List<List<Expression>> rows
    ) implements Statement {}

    enum JoinType { INNER, LEFT }

    record JoinClause(JoinType type, String tableName, String alias, Expression onCondition) {}

    record SelectItem(Expression expression, String alias, boolean wildcard, String wildcardQualifier) {}

    record OrderByItem(Expression expression, boolean ascending) {}

    record SelectStmt(
            boolean distinct,
            List<SelectItem> items,
            String fromTable,
            String fromAlias,
            List<JoinClause> joins,
            Expression where,
            List<Expression> groupBy,
            Expression having,
            List<OrderByItem> orderBy,
            Integer limit,
            Integer offset
    ) implements Statement {}

    record Assignment(String columnName, Expression value) {}

    record UpdateStmt(String tableName, List<Assignment> assignments, Expression where) implements Statement {}

    record DeleteStmt(String tableName, Expression where) implements Statement {}

    record BeginStmt(String isolationLevel) implements Statement {}

    record CommitStmt() implements Statement {}

    record RollbackStmt() implements Statement {}

    record ExplainStmt(Statement inner) implements Statement {}
}
