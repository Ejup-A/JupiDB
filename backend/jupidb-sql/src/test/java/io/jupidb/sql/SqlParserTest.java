package io.jupidb.sql;

import io.jupidb.core.DataType;
import io.jupidb.core.JupiException;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SqlParserTest {

    @Test
    void parsesComplexCreateTableAndSelectWithJoinGroupByHavingOrderLimit() {
        Statement ddl = Parser.parseSingle("""
                CREATE TABLE IF NOT EXISTS orders (
                    id BIGINT PRIMARY KEY,
                    customer_id BIGINT NOT NULL,
                    total DOUBLE DEFAULT 0.0,
                    status VARCHAR(32) NOT NULL DEFAULT 'PENDING'
                );
                """);
        assertThat(ddl).isInstanceOf(Statement.CreateTableStmt.class);
        Statement.CreateTableStmt ct = (Statement.CreateTableStmt) ddl;
        assertThat(ct.tableName()).isEqualTo("orders");
        assertThat(ct.columns()).hasSize(4);
        assertThat(ct.columns().get(0).primaryKey()).isTrue();
        assertThat(ct.columns().get(3).type()).isEqualTo(DataType.VARCHAR);

        Statement query = Parser.parseSingle("""
                SELECT c.name AS customer, COUNT(*) AS order_count, SUM(o.total) AS revenue
                FROM customers c
                INNER JOIN orders o ON c.id = o.customer_id
                WHERE o.status != 'CANCELLED' AND o.total >= ?
                GROUP BY c.name
                HAVING COUNT(*) > 1
                ORDER BY revenue DESC
                LIMIT 20 OFFSET 5
                """);
        assertThat(query).isInstanceOf(Statement.SelectStmt.class);
        Statement.SelectStmt sel = (Statement.SelectStmt) query;
        assertThat(sel.fromTable()).isEqualTo("customers");
        assertThat(sel.fromAlias()).isEqualTo("c");
        assertThat(sel.joins()).hasSize(1);
        assertThat(sel.groupBy()).hasSize(1);
        assertThat(sel.having()).isNotNull();
        assertThat(sel.orderBy()).hasSize(1);
        assertThat(sel.limit()).isEqualTo(20);
        assertThat(sel.offset()).isEqualTo(5);
    }

    @Test
    void parsesMultiStatementsAndReportsPreciseSyntaxErrorCoordinates() {
        List<Statement> stmts = Parser.parseAll("""
                BEGIN TRANSACTION ISOLATION LEVEL READ COMMITTED;
                INSERT INTO items (id, name) VALUES (1, 'alpha'), (2, 'beta');
                COMMIT;
                """);
        assertThat(stmts).hasSize(3);

        assertThatThrownBy(() -> Parser.parseSingle("SELECT *\nFROM users\nWHERE id = "))
                .isInstanceOf(JupiException.SqlSyntaxException.class)
                .satisfies(ex -> {
                    JupiException.SqlSyntaxException se = (JupiException.SqlSyntaxException) ex;
                    assertThat(se.line()).isEqualTo(3);
                });
    }
}
