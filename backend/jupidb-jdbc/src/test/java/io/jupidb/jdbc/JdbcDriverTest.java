package io.jupidb.jdbc;

import io.jupidb.core.DataType;
import io.jupidb.core.Value;
import io.jupidb.protocol.WireProtocol;
import io.jupidb.protocol.WireSessionHandler;
import io.jupidb.protocol.WireTcpServer;
import io.jupidb.query.QueryResult;
import org.junit.jupiter.api.Test;

import java.sql.*;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class JdbcDriverTest {

    @Test
    void driverManagerConnectsExecutesPreparedStatementAndCommits() throws Exception {
        Class.forName("io.jupidb.jdbc.JupiDriver");

        WireSessionHandler handler = (username, password, database) -> new WireSessionHandler.WireSession() {
            @Override
            public WireProtocol.AuthOk authOk() {
                return new WireProtocol.AuthOk("s1", username, "ADMIN", database, "0.1.0");
            }

            @Override
            public QueryResult execute(String sql, List<Value> params) {
                if (sql.startsWith("INSERT")) {
                    return QueryResult.dml(1, 0.4, 1, null, "Inserted 1 row(s)");
                }
                if (sql.startsWith("SELECT")) {
                    return new QueryResult(
                            List.of(
                                    new QueryResult.ColumnInfo("id", DataType.BIGINT),
                                    new QueryResult.ColumnInfo("email", DataType.VARCHAR)
                            ),
                            List.of(List.of(params.getFirst(), new Value.VarcharValue("ada@jupidb.io"))),
                            0, 0.3, 1, 1, "pk_users", 64, List.of(), "1 row(s)"
                    );
                }
                return QueryResult.status("OK", 0.1);
            }

            @Override
            public void close() {}
        };

        try (WireTcpServer server = new WireTcpServer("127.0.0.1", 0, handler)) {
            server.start();
            String url = "jdbc:jupidb://127.0.0.1:" + server.boundPort() + "/analytics?user=admin&password=pw";
            try (Connection conn = DriverManager.getConnection(url)) {
                assertThat(conn.isValid(2)).isTrue();
                assertThat(conn.getMetaData().getDatabaseProductName()).isEqualTo("JupiDB");

                conn.setAutoCommit(false);
                try (PreparedStatement ps = conn.prepareStatement("INSERT INTO users (id, email) VALUES (?, ?)")) {
                    ps.setLong(1, 7L);
                    ps.setString(2, "ada@jupidb.io");
                    assertThat(ps.executeUpdate()).isEqualTo(1);
                }
                conn.commit();

                try (PreparedStatement ps = conn.prepareStatement("SELECT id, email FROM users WHERE id = ?")) {
                    ps.setLong(1, 7L);
                    try (ResultSet rs = ps.executeQuery()) {
                        assertThat(rs.next()).isTrue();
                        assertThat(rs.getLong("id")).isEqualTo(7L);
                        assertThat(rs.getString("email")).isEqualTo("ada@jupidb.io");
                        assertThat(rs.getMetaData().getColumnCount()).isEqualTo(2);
                        assertThat(rs.next()).isFalse();
                    }
                }
            }
        }
    }
}
