package io.jupidb.protocol;

import io.jupidb.core.JupiException;
import io.jupidb.core.Value;
import io.jupidb.query.QueryResult;

import java.io.*;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.List;

/**
 * Synchronous TCP wire client for JupiDB used by the JDBC driver and CLI.
 */
public final class WireClient implements AutoCloseable {
    private final Socket socket;
    private final DataInputStream in;
    private final DataOutputStream out;
    private final WireProtocol.AuthOk authInfo;
    private boolean closed = false;

    private WireClient(Socket socket, DataInputStream in, DataOutputStream out, WireProtocol.AuthOk authInfo) {
        this.socket = socket;
        this.in = in;
        this.out = out;
        this.authInfo = authInfo;
    }

    public static WireClient connect(String host, int port, String username, String password, String database)
            throws IOException {
        return connect(host, port, username, password, database, 5000);
    }

    public static WireClient connect(String host, int port, String username, String password, String database,
                                     int timeoutMs) throws IOException {
        Socket sock = new Socket();
        sock.connect(new InetSocketAddress(host, port), timeoutMs);
        sock.setTcpNoDelay(true);
        DataInputStream in = new DataInputStream(new BufferedInputStream(sock.getInputStream()));
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(sock.getOutputStream()));

        try {
            byte[] authBytes = WireProtocol.encodeAuthRequest(new WireProtocol.AuthRequest(username, password, database));
            WireProtocol.writeFrame(out, WireProtocol.FrameType.AUTH_REQ, authBytes);
            WireProtocol.Frame resp = WireProtocol.readFrame(in);
            if (resp.type() == WireProtocol.FrameType.ERROR) {
                WireProtocol.ErrorResponse err = WireProtocol.decodeError(resp.payload());
                throw new JupiException.SecurityAuthException(err.message());
            }
            if (resp.type() != WireProtocol.FrameType.AUTH_OK) {
                throw new IOException("Unexpected handshake response: " + resp.type());
            }
            return new WireClient(sock, in, out, WireProtocol.decodeAuthOk(resp.payload()));
        } catch (IOException | RuntimeException e) {
            try { sock.close(); } catch (IOException ignored) {}
            throw e;
        }
    }

    public WireProtocol.AuthOk authInfo() {
        return authInfo;
    }

    public synchronized QueryResult execute(String sql, List<Value> params) throws IOException {
        ensureOpen();
        byte[] req = WireProtocol.encodeQueryRequest(new WireProtocol.QueryRequest(sql, params));
        WireProtocol.writeFrame(out, WireProtocol.FrameType.QUERY_REQ, req);
        WireProtocol.Frame resp = WireProtocol.readFrame(in);
        if (resp.type() == WireProtocol.FrameType.ERROR) {
            WireProtocol.ErrorResponse err = WireProtocol.decodeError(resp.payload());
            throw mapRemoteException(err);
        }
        if (resp.type() != WireProtocol.FrameType.QUERY_RES) {
            throw new IOException("Unexpected query response frame: " + resp.type());
        }
        return WireProtocol.decodeQueryResult(resp.payload());
    }

    public synchronized void ping() throws IOException {
        ensureOpen();
        WireProtocol.writeFrame(out, WireProtocol.FrameType.PING, new byte[0]);
        WireProtocol.Frame resp = WireProtocol.readFrame(in);
        if (resp.type() != WireProtocol.FrameType.PONG) {
            throw new IOException("Expected PONG, got: " + resp.type());
        }
    }

    public boolean isClosed() {
        return closed || socket.isClosed();
    }

    private void ensureOpen() throws IOException {
        if (closed || socket.isClosed()) {
            throw new IOException("WireClient connection is closed");
        }
    }

    private static JupiException mapRemoteException(WireProtocol.ErrorResponse err) {
        return switch (err.errorCode()) {
            case "SECURITY_ERROR", "AUTH_ERROR" -> new JupiException.SecurityAuthException(err.message());
            case "SQL_SYNTAX_ERROR", "SYNTAX_ERROR" -> new JupiException.SqlSyntaxException(err.message(), 0, 0);
            case "CONSTRAINT_VIOLATION" -> new JupiException.ConstraintViolationException(err.message());
            case "DEADLOCK_DETECTED", "DEADLOCK" -> new JupiException.DeadlockException(err.message());
            case "LOCK_TIMEOUT" -> new JupiException.LockTimeoutException(err.message());
            case "TRANSACTION_ERROR", "TX_ERROR" -> new JupiException.TransactionException(err.message());
            case "RESOURCE_LIMIT" -> new JupiException.ResourceLimitException(err.message());
            case "TYPE_MISMATCH" -> new JupiException.TypeMismatchException(err.message());
            case "STORAGE_ERROR" -> new JupiException.StorageException(err.message());
            default -> new JupiException.SemanticException(err.message());
        };
    }

    @Override
    public synchronized void close() {
        if (!closed) {
            closed = true;
            try {
                WireProtocol.writeFrame(out, WireProtocol.FrameType.CLOSE, new byte[0]);
            } catch (IOException ignored) {}
            try {
                socket.close();
            } catch (IOException ignored) {}
        }
    }
}
