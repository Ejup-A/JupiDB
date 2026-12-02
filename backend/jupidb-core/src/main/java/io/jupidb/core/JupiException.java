package io.jupidb.core;

/**
 * Structured exception hierarchy for JupiDB engine errors.
 */
public class JupiException extends RuntimeException {
    private final String code;

    public JupiException(String code, String message) {
        super(message);
        this.code = code;
    }

    public JupiException(String code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public String errorCode() {
        return code;
    }

    public static class StorageException extends JupiException {
        public StorageException(String message) {
            super("STORAGE_ERROR", message);
        }
        public StorageException(String message, Throwable cause) {
            super("STORAGE_ERROR", message, cause);
        }
    }

    public static class CorruptionException extends StorageException {
        public CorruptionException(String message) {
            super(message);
        }
    }

    public static class SqlSyntaxException extends JupiException {
        private final int line;
        private final int column;

        public SqlSyntaxException(String message, int line, int column) {
            super("SQL_SYNTAX_ERROR", message + " (at line " + line + ", column " + column + ")");
            this.line = line;
            this.column = column;
        }

        public int line() { return line; }
        public int column() { return column; }
    }

    public static class SemanticException extends JupiException {
        public SemanticException(String message) {
            super("SEMANTIC_ERROR", message);
        }
    }

    public static class TypeMismatchException extends JupiException {
        public TypeMismatchException(String message) {
            super("TYPE_MISMATCH", message);
        }
    }

    public static class ConstraintViolationException extends JupiException {
        public ConstraintViolationException(String message) {
            super("CONSTRAINT_VIOLATION", message);
        }
    }

    public static class TransactionException extends JupiException {
        public TransactionException(String message) {
            super("TRANSACTION_ERROR", message);
        }
        public TransactionException(String code, String message) {
            super(code, message);
        }
    }

    public static class DeadlockException extends TransactionException {
        public DeadlockException(String message) {
            super("DEADLOCK_DETECTED", message);
        }
    }

    public static class LockTimeoutException extends TransactionException {
        public LockTimeoutException(String message) {
            super("LOCK_TIMEOUT", message);
        }
    }

    public static class SecurityAuthException extends JupiException {
        public SecurityAuthException(String message) {
            super("SECURITY_ERROR", message);
        }
    }

    public static class ResourceLimitException extends JupiException {
        public ResourceLimitException(String message) {
            super("RESOURCE_LIMIT", message);
        }
    }
}
