package io.jupidb.protocol;

import io.jupidb.core.JupiException;
import io.jupidb.query.QueryResult;

import java.io.*;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Multi-client binary TCP server for JupiDB using Java 21 virtual threads.
 */
public final class WireTcpServer implements AutoCloseable {
    private final int port;
    private final String bindAddress;
    private final WireSessionHandler handler;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private ServerSocket serverSocket;
    private ExecutorService executor;

    public WireTcpServer(String bindAddress, int port, WireSessionHandler handler) {
        this.bindAddress = bindAddress;
        this.port = port;
        this.handler = handler;
    }

    public int boundPort() {
        return serverSocket != null ? serverSocket.getLocalPort() : port;
    }

    public void start() throws IOException {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        InetAddress addr = (bindAddress == null || bindAddress.isBlank())
                ? InetAddress.getByName("0.0.0.0")
                : InetAddress.getByName(bindAddress);
        this.serverSocket = new ServerSocket(port, 128, addr);
        this.executor = Executors.newVirtualThreadPerTaskExecutor();
        Thread acceptThread = Thread.ofVirtual().name("jupidb-wire-accept").start(this::acceptLoop);
    }

    private void acceptLoop() {
        while (running.get() && !serverSocket.isClosed()) {
            try {
                Socket client = serverSocket.accept();
                executor.submit(() -> handleConnection(client));
            } catch (IOException e) {
                if (running.get()) {
                    // Transient accept failure while active
                }
            }
        }
    }

    private void handleConnection(Socket socket) {
        WireSessionHandler.WireSession session = null;
        try (socket;
             DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
             DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()))) {
            socket.setTcpNoDelay(true);

            while (running.get()) {
                WireProtocol.Frame frame;
                try {
                    frame = WireProtocol.readFrame(in);
                } catch (EOFException eof) {
                    break;
                }

                switch (frame.type()) {
                    case PING -> WireProtocol.writeFrame(out, WireProtocol.FrameType.PONG, new byte[0]);
                    case CLOSE -> {
                        WireProtocol.writeFrame(out, WireProtocol.FrameType.CLOSED, new byte[0]);
                        return;
                    }
                    case AUTH_REQ -> {
                        try {
                            WireProtocol.AuthRequest req = WireProtocol.decodeAuthRequest(frame.payload());
                            if (session != null) {
                                session.close();
                            }
                            session = handler.authenticate(req.username(), req.password(), req.database());
                            WireProtocol.writeFrame(out, WireProtocol.FrameType.AUTH_OK,
                                    WireProtocol.encodeAuthOk(session.authOk()));
                        } catch (Exception ex) {
                            sendError(out, ex);
                        }
                    }
                    case QUERY_REQ -> {
                        if (session == null) {
                            sendError(out, new JupiException.SecurityAuthException("Client must authenticate first"));
                            continue;
                        }
                        try {
                            WireProtocol.QueryRequest q = WireProtocol.decodeQueryRequest(frame.payload());
                            QueryResult res = session.execute(q.sql(), q.params());
                            WireProtocol.writeFrame(out, WireProtocol.FrameType.QUERY_RES,
                                    WireProtocol.encodeQueryResult(res));
                        } catch (Exception ex) {
                            sendError(out, ex);
                        }
                    }
                    default -> sendError(out, new JupiException.SqlSyntaxException("Unexpected frame: " + frame.type(), 0, 0));
                }
            }
        } catch (IOException ignored) {
            // Connection closed by peer
        } finally {
            if (session != null) {
                session.close();
            }
        }
    }

    private static void sendError(DataOutputStream out, Exception ex) throws IOException {
        String code = (ex instanceof JupiException je) ? je.errorCode() : "INTERNAL_ERROR";
        String sqlState = (ex instanceof JupiException je) ? sqlStateFor(je) : "XX000";
        String msg = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
        WireProtocol.writeFrame(out, WireProtocol.FrameType.ERROR,
                WireProtocol.encodeError(new WireProtocol.ErrorResponse(code, sqlState, msg)));
    }

    private static String sqlStateFor(JupiException ex) {
        return switch (ex) {
            case JupiException.SecurityAuthException ignored -> "28000";
            case JupiException.SqlSyntaxException ignored -> "42601";
            case JupiException.SemanticException ignored -> "42000";
            case JupiException.TypeMismatchException ignored -> "42804";
            case JupiException.ConstraintViolationException ignored -> "23505";
            case JupiException.DeadlockException ignored -> "40P01";
            case JupiException.LockTimeoutException ignored -> "55P03";
            case JupiException.TransactionException ignored -> "25000";
            case JupiException.ResourceLimitException ignored -> "53000";
            default -> "XX000";
        };
    }

    @Override
    public void close() {
        if (running.compareAndSet(true, false)) {
            try {
                if (serverSocket != null) {
                    serverSocket.close();
                }
            } catch (IOException ignored) {}
            if (executor != null) {
                executor.shutdownNow();
            }
        }
    }
}
