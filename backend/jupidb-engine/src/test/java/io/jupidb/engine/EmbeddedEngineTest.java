package io.jupidb.engine;

import io.jupidb.core.DatabaseConfig;
import io.jupidb.core.JupiException;
import io.jupidb.query.QueryResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EmbeddedEngineTest {

    @TempDir
    Path tempDir;

    @Test
    void standaloneEmbeddedEngineWorksWithoutSpringAndSurvivesRestart() {
        DatabaseConfig cfg = DatabaseConfig.defaults(tempDir).withPageSize(4096).withBufferPoolPages(32);

        try (JupiEngine engine = new JupiEngine(cfg, null)) {
            assertThat(engine.authManager().needsAdminBootstrap()).isTrue();
            AuthManager.SessionToken token = engine.authManager().claimInitialAdmin("rootadmin", "StrongPass123!");
            assertThat(engine.authManager().validateToken(token.token())).isPresent();

            try (JupiSession session = engine.openSession("rootadmin", AuthManager.Role.ADMIN, "default")) {
                engine.executeSql(session, "CREATE DATABASE analytics;", List.of(), null);
                engine.executeSql(session, "USE analytics;", List.of(), null);
                engine.executeSql(session, "CREATE TABLE events (id BIGINT PRIMARY KEY, kind VARCHAR NOT NULL);", List.of(), null);
                engine.executeSql(session, "INSERT INTO events (id, kind) VALUES (1, 'CLICK'), (2, 'PURCHASE');", List.of(), null);
                engine.database("analytics").checkpoint();
            }

            try (JupiSession ro = engine.openSession("viewer", AuthManager.Role.READ_ONLY, "analytics")) {
                assertThatThrownBy(() -> engine.executeSql(ro, "DELETE FROM events;", List.of(), null))
                        .isInstanceOf(JupiException.SecurityAuthException.class);
            }
        }

        // Reopen cleanly from disk
        try (JupiEngine reopened = new JupiEngine(cfg, null)) {
            assertThat(reopened.authManager().needsAdminBootstrap()).isFalse();
            AuthManager.SessionToken login = reopened.authManager().authenticate("rootadmin", "StrongPass123!");
            assertThat(login.role()).isEqualTo(AuthManager.Role.ADMIN);

            try (JupiSession session = reopened.openSession("rootadmin", AuthManager.Role.ADMIN, "analytics")) {
                QueryResult res = engineSelect(reopened, session, "SELECT kind FROM events WHERE id = 2;");
                assertThat(res.rows()).hasSize(1);
                assertThat(res.rows().getFirst().getFirst().displayString()).isEqualTo("PURCHASE");
            }
        }
    }

    @Test
    void envAdminPasswordUpdatesExistingAdminWithoutTouchingDataOrOtherUsers() {
        DatabaseConfig cfg = DatabaseConfig.defaults(tempDir).withPageSize(4096).withBufferPoolPages(32);

        try (JupiEngine initial = new JupiEngine(cfg, "InitialPass#1")) {
            initial.authManager().createUser("analyst", "AnalystPass#1", AuthManager.Role.READ_ONLY);
            try (JupiSession s = initial.openSession("admin", AuthManager.Role.ADMIN, "default")) {
                initial.executeSql(s, "CREATE TABLE items (id BIGINT PRIMARY KEY, label VARCHAR NOT NULL);", List.of(), null);
                initial.executeSql(s, "INSERT INTO items VALUES (1, 'preserved');", List.of(), null);
            }
        }

        try (JupiEngine rotated = new JupiEngine(cfg, "RotatedPass#2")) {
            assertThat(rotated.authManager().needsAdminBootstrap()).isFalse();
            assertThatThrownBy(() -> rotated.authManager().authenticate("admin", "InitialPass#1"))
                    .isInstanceOf(JupiException.SecurityAuthException.class);
            AuthManager.SessionToken adminTok = rotated.authManager().authenticate("admin", "RotatedPass#2");
            assertThat(adminTok.role()).isEqualTo(AuthManager.Role.ADMIN);

            AuthManager.SessionToken analystTok = rotated.authManager().authenticate("analyst", "AnalystPass#1");
            assertThat(analystTok.role()).isEqualTo(AuthManager.Role.READ_ONLY);

            try (JupiSession s = rotated.openSession("admin", AuthManager.Role.ADMIN, "default")) {
                QueryResult res = engineSelect(rotated, s, "SELECT label FROM items WHERE id = 1;");
                assertThat(res.rows()).hasSize(1);
                assertThat(res.rows().getFirst().getFirst().displayString()).isEqualTo("preserved");
            }
        }
    }

    private static QueryResult engineSelect(JupiEngine engine, JupiSession session, String sql) {
        return engine.executeSql(session, sql, List.of(), null);
    }
}
