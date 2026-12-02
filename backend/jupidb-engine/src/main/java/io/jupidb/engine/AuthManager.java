package io.jupidb.engine;

import io.jupidb.core.JupiException;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages JupiDB users, RBAC roles, PBKDF2WithHmacSHA256 password hashing,
 * and constant-time session token verification.
 */
public final class AuthManager {
    public enum Role { ADMIN, READ_WRITE, READ_ONLY }

    public record UserRecord(String username, Role role, String saltHex, String hashHex, long createdAtMs) {}

    public record SessionToken(String token, String username, Role role, long expiresAtMs) {}

    public record PublicUserInfo(String username, Role role, long createdAtMs) {}

    private static final int PBKDF2_ITERATIONS = 120_000;
    private static final int KEY_LENGTH_BITS = 256;
    private static final long TOKEN_TTL_MS = 12L * 3600 * 1000;

    private final Path usersFile;
    private final EngineEventLog eventLog;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, UserRecord> users = new ConcurrentHashMap<>();
    private final Map<String, SessionToken> activeTokens = new ConcurrentHashMap<>();

    public AuthManager(Path securityDir, EngineEventLog eventLog, String envAdminPassword) {
        this.usersFile = securityDir.resolve("users.db");
        this.eventLog = eventLog;
        try {
            Files.createDirectories(securityDir);
            loadUsers();
            if (envAdminPassword != null && !envAdminPassword.isBlank()) {
                validatePassword(envAdminPassword);
                createOrUpdateUser("admin", envAdminPassword, Role.ADMIN);
                eventLog.record(EngineEventLog.Level.INFO, EngineEventLog.Category.SECURITY, "system",
                        "Configured admin credentials from environment secret");
            }
        } catch (IOException e) {
            throw new JupiException.StorageException("Failed to initialize AuthManager", e);
        }
    }

    public boolean needsAdminBootstrap() {
        return users.values().stream().noneMatch(u -> u.role() == Role.ADMIN);
    }

    public synchronized SessionToken claimInitialAdmin(String username, String password) {
        if (!needsAdminBootstrap()) {
            throw new JupiException.SecurityAuthException("Admin account already claimed");
        }
        String validUser = validateUsername(username);
        validatePassword(password);
        createOrUpdateUser(validUser, password, Role.ADMIN);
        eventLog.record(EngineEventLog.Level.INFO, EngineEventLog.Category.SECURITY, "system",
                "Initial admin account '" + validUser + "' claimed");
        return issueToken(validUser, Role.ADMIN);
    }

    public SessionToken authenticate(String username, String password) {
        if (username == null || password == null) {
            throw new JupiException.SecurityAuthException("Username and password are required");
        }
        UserRecord user = users.get(username.toLowerCase(Locale.ROOT));
        if (user == null || !verifyPassword(password, user.saltHex(), user.hashHex())) {
            eventLog.record(EngineEventLog.Level.WARN, EngineEventLog.Category.SECURITY, "system",
                    "Failed authentication attempt for user '" + username.replaceAll("[^a-zA-Z0-9_.-]", "") + "'");
            throw new JupiException.SecurityAuthException("Invalid username or password");
        }
        eventLog.record(EngineEventLog.Level.INFO, EngineEventLog.Category.SECURITY, "system",
                "User '" + user.username() + "' authenticated (" + user.role() + ")");
        return issueToken(user.username(), user.role());
    }

    public Optional<SessionToken> validateToken(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        SessionToken st = activeTokens.get(token);
        if (st == null) {
            return Optional.empty();
        }
        if (System.currentTimeMillis() > st.expiresAtMs()) {
            activeTokens.remove(token);
            return Optional.empty();
        }
        return Optional.of(st);
    }

    public void revokeToken(String token) {
        if (token != null) {
            SessionToken removed = activeTokens.remove(token);
            if (removed != null) {
                eventLog.record(EngineEventLog.Level.INFO, EngineEventLog.Category.SECURITY, "system",
                        "User '" + removed.username() + "' signed out");
            }
        }
    }

    public synchronized PublicUserInfo createUser(String username, String password, Role role) {
        String validUser = validateUsername(username);
        validatePassword(password);
        if (users.containsKey(validUser.toLowerCase(Locale.ROOT))) {
            throw new JupiException.SecurityAuthException("User already exists: " + validUser);
        }
        UserRecord rec = createOrUpdateUser(validUser, password, role);
        eventLog.record(EngineEventLog.Level.INFO, EngineEventLog.Category.SECURITY, "system",
                "Created database user '" + validUser + "' with role " + role);
        return new PublicUserInfo(rec.username(), rec.role(), rec.createdAtMs());
    }

    public List<PublicUserInfo> listUsers() {
        return users.values().stream()
                .map(u -> new PublicUserInfo(u.username(), u.role(), u.createdAtMs()))
                .sorted(Comparator.comparing(PublicUserInfo::username))
                .toList();
    }

    private synchronized UserRecord createOrUpdateUser(String username, String password, Role role) {
        byte[] salt = new byte[16];
        random.nextBytes(salt);
        String saltHex = HexFormat.of().formatHex(salt);
        String hashHex = hashPassword(password, salt);
        UserRecord rec = new UserRecord(username, role, saltHex, hashHex, Instant.now().toEpochMilli());
        users.put(username.toLowerCase(Locale.ROOT), rec);
        saveUsers();
        return rec;
    }

    private SessionToken issueToken(String username, Role role) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        SessionToken session = new SessionToken(token, username, role, System.currentTimeMillis() + TOKEN_TTL_MS);
        activeTokens.put(token, session);
        return session;
    }

    private boolean verifyPassword(String rawPassword, String saltHex, String expectedHashHex) {
        byte[] salt = HexFormat.of().parseHex(saltHex);
        String computed = hashPassword(rawPassword, salt);
        return MessageDigest.isEqual(
                computed.getBytes(StandardCharsets.UTF_8),
                expectedHashHex.getBytes(StandardCharsets.UTF_8));
    }

    private static String hashPassword(String password, byte[] salt) {
        try {
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, PBKDF2_ITERATIONS, KEY_LENGTH_BITS);
            SecretKeyFactory skf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            byte[] hash = skf.generateSecret(spec).getEncoded();
            spec.clearPassword();
            return HexFormat.of().formatHex(hash);
        } catch (Exception e) {
            throw new JupiException.SecurityAuthException("Password hashing failed");
        }
    }

    private void loadUsers() throws IOException {
        users.clear();
        if (!Files.exists(usersFile)) return;
        for (String line : Files.readAllLines(usersFile, StandardCharsets.UTF_8)) {
            if (line.isBlank() || line.startsWith("#")) continue;
            String[] parts = line.split("\\|");
            if (parts.length == 5) {
                UserRecord u = new UserRecord(
                        parts[0], Role.valueOf(parts[1]), parts[2], parts[3], Long.parseLong(parts[4]));
                users.put(u.username().toLowerCase(Locale.ROOT), u);
            }
        }
    }

    private void saveUsers() {
        try {
            StringBuilder sb = new StringBuilder("# JupiDB user store (PBKDF2WithHmacSHA256)\n");
            for (UserRecord u : users.values()) {
                sb.append(u.username()).append('|')
                        .append(u.role().name()).append('|')
                        .append(u.saltHex()).append('|')
                        .append(u.hashHex()).append('|')
                        .append(u.createdAtMs()).append('\n');
            }
            Files.writeString(usersFile, sb.toString(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new JupiException.StorageException("Failed to persist user store", e);
        }
    }

    private static String validateUsername(String username) {
        if (username == null || !username.matches("[a-zA-Z][a-zA-Z0-9_.-]{1,31}")) {
            throw new JupiException.SecurityAuthException(
                    "Username must be 2-32 chars starting with a letter (letters, digits, _, ., -)");
        }
        return username;
    }

    private static void validatePassword(String password) {
        if (password == null || password.length() < 8) {
            throw new JupiException.SecurityAuthException("Password must be at least 8 characters");
        }
    }
}
