package io.jupidb.jdbc;

import io.jupidb.protocol.WireClient;

import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.util.Properties;
import java.util.logging.Logger;

/**
 * Minimal JDBC Driver for JupiDB supporting URL format:
 * {@code jdbc:jupidb://host[:port][/database][?user=...&password=...]}
 */
public final class JupiDriver implements Driver {
    public static final String URL_PREFIX = "jdbc:jupidb://";

    static {
        try {
            DriverManager.registerDriver(new JupiDriver());
        } catch (SQLException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @Override
    public Connection connect(String url, Properties info) throws SQLException {
        if (!acceptsURL(url)) {
            return null;
        }
        ParsedUrl parsed = parseUrl(url, info);
        try {
            WireClient client = WireClient.connect(
                    parsed.host, parsed.port, parsed.user, parsed.password, parsed.database);
            return new JupiConnection(client, url, parsed.database);
        } catch (IOException | RuntimeException e) {
            throw new SQLException("Failed to connect to JupiDB at " + parsed.host + ":" + parsed.port + ": " + e.getMessage(),
                    "08001", e);
        }
    }

    @Override
    public boolean acceptsURL(String url) {
        return url != null && url.startsWith(URL_PREFIX);
    }

    @Override
    public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {
        return new DriverPropertyInfo[] {
                new DriverPropertyInfo("user", info != null ? info.getProperty("user", "") : ""),
                new DriverPropertyInfo("password", info != null ? info.getProperty("password", "") : "")
        };
    }

    @Override
    public int getMajorVersion() { return 0; }

    @Override
    public int getMinorVersion() { return 1; }

    @Override
    public boolean jdbcCompliant() { return false; }

    @Override
    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
        throw new SQLFeatureNotSupportedException();
    }

    private record ParsedUrl(String host, int port, String database, String user, String password) {}

    private static ParsedUrl parseUrl(String url, Properties info) throws SQLException {
        try {
            URI uri = URI.create(url.substring("jdbc:".length()));
            String host = uri.getHost() == null ? "127.0.0.1" : uri.getHost();
            int port = uri.getPort() > 0 ? uri.getPort() : 5433;
            String path = uri.getPath();
            String db = (path == null || path.isEmpty() || "/".equals(path))
                    ? "default" : path.startsWith("/") ? path.substring(1) : path;

            String user = info != null ? info.getProperty("user", "") : "";
            String password = info != null ? info.getProperty("password", "") : "";

            String query = uri.getRawQuery();
            if (query != null && !query.isBlank()) {
                for (String pair : query.split("&")) {
                    int eq = pair.indexOf('=');
                    if (eq > 0) {
                        String k = URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8);
                        String v = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
                        if ("user".equalsIgnoreCase(k) && user.isEmpty()) user = v;
                        if ("password".equalsIgnoreCase(k) && password.isEmpty()) password = v;
                    }
                }
            }
            return new ParsedUrl(host, port, db, user, password);
        } catch (Exception e) {
            throw new SQLException("Invalid JupiDB JDBC URL: " + url, "08001", e);
        }
    }
}
