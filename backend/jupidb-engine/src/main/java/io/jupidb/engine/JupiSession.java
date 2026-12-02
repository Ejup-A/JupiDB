package io.jupidb.engine;

import io.jupidb.tx.Transaction;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Represents a client session (Studio, TCP wire, JDBC, or embedded) holding active
 * database selection and optional explicit transaction state.
 */
public final class JupiSession implements AutoCloseable {
    private final String sessionId;
    private final String username;
    private final AuthManager.Role role;
    private final JupiEngine engine;
    private final long createdAtMs;
    private volatile String currentDatabase;
    private volatile Transaction activeTransaction;
    private volatile String lastStatement = "";
    private final AtomicBoolean closed = new AtomicBoolean(false);

    JupiSession(String sessionId, String username, AuthManager.Role role,
                JupiEngine engine, String initialDatabase) {
        this.sessionId = Objects.requireNonNull(sessionId);
        this.username = Objects.requireNonNull(username);
        this.role = Objects.requireNonNull(role);
        this.engine = Objects.requireNonNull(engine);
        this.currentDatabase = Objects.requireNonNull(initialDatabase);
        this.createdAtMs = System.currentTimeMillis();
    }

    public String sessionId() { return sessionId; }
    public String username() { return username; }
    public AuthManager.Role role() { return role; }
    public long createdAtMs() { return createdAtMs; }
    public String currentDatabase() { return currentDatabase; }
    public void setCurrentDatabase(String db) { this.currentDatabase = db; }
    public Transaction activeTransaction() { return activeTransaction; }
    public void setActiveTransaction(Transaction tx) { this.activeTransaction = tx; }
    public String lastStatement() { return lastStatement; }
    public void setLastStatement(String sql) { this.lastStatement = sql; }

    public void rollbackIfActive() {
        Transaction tx = activeTransaction;
        if (tx != null && tx.state() == Transaction.State.ACTIVE) {
            engine.database(currentDatabase).transactionManager().rollback(tx);
            activeTransaction = null;
        }
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            rollbackIfActive();
            engine.unregisterSession(sessionId);
        }
    }
}
