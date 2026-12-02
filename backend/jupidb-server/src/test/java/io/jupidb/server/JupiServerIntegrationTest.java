package io.jupidb.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class JupiServerIntegrationTest {
    private static Path tempDataDir;

    @DynamicPropertySource
    static void configureProps(DynamicPropertyRegistry reg) throws Exception {
        tempDataDir = Files.createTempDirectory("jupidb-srv-test");
        reg.add("jupidb.data-dir", () -> tempDataDir.toString());
        reg.add("jupidb.wire-port", () -> "0");
    }

    @Autowired
    MockMvc mvc;

    @Autowired
    ObjectMapper mapper;

    @Test
    void fullRestAuthSqlBTreePageAndRbacFlow() throws Exception {
        // 1. Health & Auth status before claim
        MvcResult statusRes = mvc.perform(get("/api/v1/auth/status"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode statusJson = mapper.readTree(statusRes.getResponse().getContentAsString());
        assertThat(statusJson.get("needsAdminBootstrap").asBoolean()).isTrue();

        // Protected endpoint without Bearer token must return 401
        mvc.perform(get("/api/v1/databases"))
                .andExpect(status().isUnauthorized());

        // 2. Claim initial admin account
        MvcResult claimRes = mvc.perform(post("/api/v1/auth/claim-admin")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"rootadmin","password":"SuperSecretPassword1"}
                                """))
                .andExpect(status().isOk())
                .andReturn();
        String adminToken = mapper.readTree(claimRes.getResponse().getContentAsString()).get("token").asText();
        assertThat(adminToken).isNotBlank();

        // 3. Create READ_ONLY user & verify RBAC denial on DDL
        mvc.perform(post("/api/v1/users")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"analyst","password":"ReadOnlyPass1","role":"READ_ONLY"}
                                """))
                .andExpect(status().isOk());

        MvcResult loginRo = mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"analyst","password":"ReadOnlyPass1"}
                                """))
                .andExpect(status().isOk())
                .andReturn();
        String roToken = mapper.readTree(loginRo.getResponse().getContentAsString()).get("token").asText();

        mvc.perform(post("/api/v1/query")
                        .header("Authorization", "Bearer " + roToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"database":"default","sql":"CREATE TABLE blocked (id INT PRIMARY KEY)"}
                                """))
                .andExpect(status().isUnauthorized());

        // 4. Execute SQL DDL & DML as admin
        mvc.perform(post("/api/v1/query")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"database":"default","sql":"CREATE TABLE products (id BIGINT PRIMARY KEY, sku VARCHAR NOT NULL, price DOUBLE)"}
                                """))
                .andExpect(status().isOk());

        mvc.perform(post("/api/v1/databases/default/tables/products/rows")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"values":{"id":101,"sku":"JUP-01","price":49.99}}
                                """))
                .andExpect(status().isOk());

        // 5. Inspect B+ tree snapshot, Page 0, Checkpoint, and Metrics
        MvcResult treeRes = mvc.perform(get("/api/v1/databases/default/tables/products/indexes/pk_products/tree")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode treeJson = mapper.readTree(treeRes.getResponse().getContentAsString());
        assertThat(treeJson.get("totalEntries").asLong()).isEqualTo(1L);

        MvcResult pageRes = mvc.perform(get("/api/v1/databases/default/pages/0")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(mapper.readTree(pageRes.getResponse().getContentAsString()).get("checksumValid").asBoolean()).isTrue();

        mvc.perform(post("/api/v1/databases/default/checkpoint")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk());

        MvcResult metricsRes = mvc.perform(get("/api/v1/metrics")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(mapper.readTree(metricsRes.getResponse().getContentAsString()).get("tableCount").asInt()).isEqualTo(1);
    }

    @Test
    void requireAdminPasswordFailsFastWithoutFallbackWhenMissing() throws Exception {
        Path dir = Files.createTempDirectory("jupidb-req-pass-test");
        JupiServerProperties props = new JupiServerProperties();
        props.setDataDir(dir.toString());
        props.setWireEnabled(false);
        props.setRequireAdminPassword(true);
        props.setAdminPassword("");

        assertThatThrownBy(() -> new JupiEngineService(props, new SimpleMeterRegistry()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("JUPIDB_ADMIN_PASSWORD");
    }
}
