package io.jupidb.protocol;

import io.jupidb.core.DataType;
import io.jupidb.core.JupiException;
import io.jupidb.core.Value;
import io.jupidb.query.QueryResult;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WireProtocolTest {

    @Test
    void roundTripsQueryOverRealTcpWireServerAndClient() throws Exception {
        WireSessionHandler handler = (username, password, database) -> {
            if (!"admin".equals(username) || !"secret123".equals(password)) {
                throw new JupiException.SecurityAuthException("Invalid credentials");
            }
            return new WireSessionHandler.WireSession() {
                @Override
                public WireProtocol.AuthOk authOk() {
                    return new WireProtocol.AuthOk("sess-1", username, "ADMIN",
                            database == null ? "default" : database, "0.1.0");
                }

                @Override
                public QueryResult execute(String sql, List<Value> params) {
                    return new QueryResult(
                            List.of(new QueryResult.ColumnInfo("id", DataType.BIGINT),
                                    new QueryResult.ColumnInfo("name", DataType.VARCHAR)),
                            List.of(List.of(params.getFirst(), new Value.VarcharValue("JupiDB"))),
                            0, 1.25, 1, 1, "pk_test", 128, List.of("IndexScan"), "1 row(s)"
                    );
                }

                @Override
                public void close() {}
            };
        };

        try (WireTcpServer server = new WireTcpServer("127.0.0.1", 0, handler)) {
            server.start();
            int port = server.boundPort();

            assertThatThrownBy(() -> WireClient.connect("127.0.0.1", port, "admin", "wrong", "default"))
                    .isInstanceOf(JupiException.SecurityAuthException.class);

            try (WireClient client = WireClient.connect("127.0.0.1", port, "admin", "secret123", "default")) {
                client.ping();
                QueryResult res = client.execute("SELECT id, name FROM test WHERE id = ?",
                        List.of(new Value.BigIntValue(42L)));
                assertThat(res.columns()).hasSize(2);
                assertThat(res.rows()).hasSize(1);
                assertThat(res.rows().getFirst().get(0)).isEqualTo(new Value.BigIntValue(42L));
                assertThat(res.rows().getFirst().get(1)).isEqualTo(new Value.VarcharValue("JupiDB"));
                assertThat(res.indexUsed()).isEqualTo("pk_test");
            }
        }
    }
}
