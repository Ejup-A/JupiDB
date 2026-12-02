package io.jupidb.server;

import io.jupidb.core.DataType;
import io.jupidb.core.DatabaseConfig;
import io.jupidb.core.JupiException;
import io.jupidb.core.Value;
import io.jupidb.engine.AuthManager;
import io.jupidb.engine.JupiDatabaseInstance;
import io.jupidb.engine.JupiEngine;
import io.jupidb.engine.JupiSession;
import io.jupidb.protocol.WireProtocol;
import io.jupidb.protocol.WireSessionHandler;
import io.jupidb.protocol.WireTcpServer;
import io.jupidb.query.QueryResult;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
public class JupiEngineService {
    private final JupiEngine engine;
    private final WireTcpServer wireServer;
    private final Map<String, JupiSession> studioSessions = new ConcurrentHashMap<>();
    private final JupiServerProperties props;

    public JupiEngineService(JupiServerProperties props, MeterRegistry meterRegistry) {
        this.props = props;
        DatabaseConfig cfg = new DatabaseConfig(
                Path.of(props.getDataDir()),
                props.getPageSize(),
                props.getBufferPoolPages(),
                props.getWalSegmentMaxBytes(),
                props.isSyncOnCommit(),
                props.getLockTimeoutMs(),
                props.getQueryTimeoutMs(),
                props.getMaxQueryRows(),
                props.getMaxConnections()
        );
        String configuredAdminPass = props.getAdminPassword();
        if (configuredAdminPass == null || configuredAdminPass.isBlank()) {
            configuredAdminPass = System.getenv("JUPIDB_ADMIN_PASSWORD");
        }
        if (props.isRequireAdminPassword() && (configuredAdminPass == null || configuredAdminPass.isBlank())) {
            throw new IllegalStateException(
                    "Missing required JUPIDB_ADMIN_PASSWORD secret. Refusing to start without an explicit administrator password.");
        }
        this.engine = new JupiEngine(cfg, configuredAdminPass);

        Gauge.builder("jupidb.databases.count", engine, e -> e.listDatabaseNames().size())
                .description("Number of mounted JupiDB databases")
                .register(meterRegistry);
        Gauge.builder("jupidb.sessions.active", engine, e -> e.listSessions().size())
                .description("Active client sessions")
                .register(meterRegistry);
        Gauge.builder("jupidb.default.bufferpool.hit_ratio", engine,
                        e -> e.database(JupiEngine.DEFAULT_DATABASE).bufferPool().stats().hitRatio())
                .description("Default database buffer pool hit ratio")
                .register(meterRegistry);
        Gauge.builder("jupidb.default.wal.lsn", engine,
                        e -> e.database(JupiEngine.DEFAULT_DATABASE).walManager().status().currentLsn())
                .description("Default database current WAL LSN")
                .register(meterRegistry);

        if (props.isWireEnabled()) {
            this.wireServer = new WireTcpServer(props.getWireBind(), props.getWirePort(), createWireHandler());
            try {
                this.wireServer.start();
            } catch (IOException e) {
                throw new IllegalStateException("Failed to start JupiDB TCP wire server on port " + props.getWirePort(), e);
            }
        } else {
            this.wireServer = null;
        }
    }

    private WireSessionHandler createWireHandler() {
        return (username, password, database) -> {
            AuthManager.SessionToken token = engine.authManager().authenticate(username, password);
            String dbName = (database == null || database.isBlank()) ? JupiEngine.DEFAULT_DATABASE : database;
            JupiSession session = engine.openSession(token.username(), token.role(), dbName);
            return new WireSessionHandler.WireSession() {
                @Override
                public WireProtocol.AuthOk authOk() {
                    return new WireProtocol.AuthOk(
                            session.sessionId(),
                            session.username(),
                            session.role().name(),
                            session.currentDatabase(),
                            JupiEngine.ENGINE_VERSION
                    );
                }

                @Override
                public QueryResult execute(String sql, List<Value> params) {
                    return engine.executeSql(session, sql, params, new AtomicBoolean(false));
                }

                @Override
                public void close() {
                    session.close();
                }
            };
        };
    }

    public JupiEngine engine() {
        return engine;
    }

    public int wirePort() {
        return wireServer != null ? wireServer.boundPort() : -1;
    }

    public JupiSession createPersistentSession(AuthManager.SessionToken token, String database) {
        return engine.openSession(token.username(), token.role(), database);
    }

    public JupiSession getOrCreateStudioSession(String sessionId, AuthManager.SessionToken token, String database) {
        if (sessionId != null && !sessionId.isBlank()) {
            JupiSession existing = studioSessions.get(sessionId);
            if (existing != null) {
                if (!existing.username().equals(token.username()) && token.role() != AuthManager.Role.ADMIN) {
                    throw new JupiException.SecurityAuthException("Session belongs to another user");
                }
                if (database != null && !database.isBlank() && !existing.currentDatabase().equalsIgnoreCase(database)) {
                    existing.rollbackIfActive();
                    existing.setCurrentDatabase(database.toLowerCase(Locale.ROOT));
                }
                return existing;
            }
        }
        JupiSession created = engine.openSession(token.username(), token.role(), database);
        studioSessions.put(created.sessionId(), created);
        return created;
    }

    public void closeStudioSession(String sessionId, AuthManager.SessionToken token) {
        JupiSession s = studioSessions.get(sessionId);
        if (s != null) {
            if (!s.username().equals(token.username()) && token.role() != AuthManager.Role.ADMIN) {
                throw new JupiException.SecurityAuthException("Session belongs to another user");
            }
            studioSessions.remove(sessionId);
            s.close();
        }
    }

    public static Value toValue(Object raw) {
        return switch (raw) {
            case null -> Value.NullValue.INSTANCE;
            case Value v -> v;
            case Integer i -> new Value.IntValue(i);
            case Long l -> new Value.BigIntValue(l);
            case Double d -> new Value.DoubleValue(d);
            case Float f -> new Value.DoubleValue(f.doubleValue());
            case Number n -> {
                double d = n.doubleValue();
                if (d == Math.rint(d) && d >= Long.MIN_VALUE && d <= Long.MAX_VALUE) {
                    yield new Value.BigIntValue(n.longValue());
                }
                yield new Value.DoubleValue(d);
            }
            case Boolean b -> new Value.BooleanValue(b);
            case String s -> new Value.VarcharValue(s);
            case byte[] bytes -> new Value.VarBinaryValue(bytes);
            default -> new Value.VarcharValue(raw.toString());
        };
    }

    public static Value toTypedValue(Object raw, DataType type) {
        if (raw == null) return Value.NullValue.INSTANCE;
        Value v = toValue(raw);
        if (v.isNull()) return v;
        if (v.type() == type) return v;
        return v.coerceTo(type);
    }

    public static Object toJsonValue(Value v) {
        if (v == null || v.isNull()) return null;
        return switch (v) {
            case Value.VarBinaryValue b -> Base64.getEncoder().encodeToString(b.value());
            case Value.TimestampValue t -> t.epochMillis();
            default -> v.toJavaObject();
        };
    }

    public JupiDatabaseInstance requireDb(String db) {
        return engine.database(db);
    }

    @PreDestroy
    public void shutdown() {
        for (JupiSession s : studioSessions.values()) {
            s.close();
        }
        studioSessions.clear();
        if (wireServer != null) {
            wireServer.close();
        }
        engine.close();
    }
}
