package io.jupidb.server;

import io.jupidb.core.JupiException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(JupiException.class)
    public ResponseEntity<Map<String, Object>> handleJupiException(JupiException ex) {
        HttpStatus status = switch (ex) {
            case JupiException.SecurityAuthException ignored ->
                    ex.getMessage() != null && ex.getMessage().contains("Insufficient")
                            ? HttpStatus.FORBIDDEN : HttpStatus.UNAUTHORIZED;
            case JupiException.SqlSyntaxException ignored -> HttpStatus.BAD_REQUEST;
            case JupiException.SemanticException ignored -> HttpStatus.BAD_REQUEST;
            case JupiException.TypeMismatchException ignored -> HttpStatus.BAD_REQUEST;
            case JupiException.ConstraintViolationException ignored -> HttpStatus.CONFLICT;
            case JupiException.DeadlockException ignored -> HttpStatus.CONFLICT;
            case JupiException.LockTimeoutException ignored -> HttpStatus.LOCKED;
            case JupiException.TransactionException ignored -> HttpStatus.CONFLICT;
            case JupiException.ResourceLimitException ignored -> HttpStatus.PAYLOAD_TOO_LARGE;
            default -> HttpStatus.INTERNAL_SERVER_ERROR;
        };
        return ResponseEntity.status(status).body(Map.of(
                "errorCode", ex.errorCode(),
                "sqlState", sqlStateFor(ex),
                "message", ex.getMessage() == null ? ex.errorCode() : ex.getMessage(),
                "timestamp", System.currentTimeMillis()
        ));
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

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, Object>> handleValidation(MethodArgumentNotValidException ex) {
        String msg = ex.getBindingResult().getFieldErrors().stream()
                .map(fe -> fe.getField() + ": " + fe.getDefaultMessage())
                .findFirst()
                .orElse("Invalid request payload");
        return ResponseEntity.badRequest().body(Map.of(
                "errorCode", "VALIDATION_ERROR",
                "sqlState", "22023",
                "message", msg,
                "timestamp", System.currentTimeMillis()
        ));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> handleIllegalArg(IllegalArgumentException ex) {
        return ResponseEntity.badRequest().body(Map.of(
                "errorCode", "INVALID_ARGUMENT",
                "sqlState", "22023",
                "message", ex.getMessage() == null ? "Invalid argument" : ex.getMessage(),
                "timestamp", System.currentTimeMillis()
        ));
    }
}
