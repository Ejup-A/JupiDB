package io.jupidb.server;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;
import java.util.Map;

public final class ApiDtos {
    private ApiDtos() {}

    public record ClaimAdminRequest(
            @NotBlank @Pattern(regexp = "[a-zA-Z][a-zA-Z0-9_.-]{1,31}") String username,
            @NotBlank @Size(min = 8, max = 128) String password
    ) {}

    public record LoginRequest(
            @NotBlank String username,
            @NotBlank String password
    ) {}

    public record CreateUserRequest(
            @NotBlank @Pattern(regexp = "[a-zA-Z][a-zA-Z0-9_.-]{1,31}") String username,
            @NotBlank @Size(min = 8, max = 128) String password,
            @NotBlank String role
    ) {}

    public record CreateDatabaseRequest(
            @NotBlank @Pattern(regexp = "[a-zA-Z][a-zA-Z0-9_]{0,63}") String name
    ) {}

    public record ColumnSpec(
            @NotBlank @Pattern(regexp = "[a-zA-Z_][a-zA-Z0-9_]{0,63}") String name,
            @NotBlank String type,
            boolean nullable,
            boolean primaryKey,
            boolean unique,
            Integer maxLength,
            String defaultValue
    ) {}

    public record CreateTableRequest(
            @NotBlank @Pattern(regexp = "[a-zA-Z_][a-zA-Z0-9_]{0,63}") String name,
            @NotEmpty @Valid List<ColumnSpec> columns
    ) {}

    public record CreateIndexRequest(
            @NotBlank @Pattern(regexp = "[a-zA-Z_][a-zA-Z0-9_]{0,63}") String indexName,
            @NotBlank String tableName,
            @NotEmpty List<String> columns,
            boolean unique
    ) {}

    public record ExecuteQueryRequest(
            String database,
            @NotBlank String sql,
            List<Object> params,
            String sessionId
    ) {}

    public record CreateSessionRequest(String database) {}

    public record RowMutationRequest(Map<String, Object> values) {}

    public record RowUpdateRequest(Map<String, Object> key, Map<String, Object> values) {}

    public record RowDeleteRequest(Map<String, Object> key) {}

    public record UpdateSettingsRequest(
            Boolean syncOnCommit,
            @Min(100) @Max(60000) Long lockTimeoutMs,
            @Min(500) @Max(300000) Long queryTimeoutMs,
            @Min(10) @Max(50000) Integer maxQueryRows
    ) {}
}
