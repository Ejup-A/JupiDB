package io.jupidb.protocol;

import io.jupidb.core.Value;
import io.jupidb.query.QueryResult;

import java.util.List;

/**
 * Server-side session callback bridge connecting the wire TCP server to JupiEngine
 * without introducing engine/Spring dependencies into jupidb-protocol.
 */
public interface WireSessionHandler {
    WireSession authenticate(String username, String password, String database);

    interface WireSession extends AutoCloseable {
        WireProtocol.AuthOk authOk();
        QueryResult execute(String sql, List<Value> params);
        @Override
        void close();
    }
}
