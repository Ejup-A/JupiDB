package io.jupidb.server;

import io.jupidb.engine.AuthManager;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Arrays;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class BearerAuthFilter extends OncePerRequestFilter {
    public static final String AUTH_TOKEN_ATTR = "jupidb.auth.token";
    public static final String RAW_TOKEN_ATTR = "jupidb.auth.raw";

    private final JupiEngineService engineService;
    private final Set<String> allowedOrigins;

    public BearerAuthFilter(JupiEngineService engineService, JupiServerProperties props) {
        this.engineService = engineService;
        this.allowedOrigins = Arrays.stream(props.getCorsAllowedOrigins().split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toSet());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String origin = request.getHeader("Origin");
        if (origin != null && allowedOrigins.contains(origin)) {
            response.setHeader("Access-Control-Allow-Origin", origin);
            response.setHeader("Vary", "Origin");
            response.setHeader("Access-Control-Allow-Methods", "GET,POST,PUT,DELETE,OPTIONS");
            response.setHeader("Access-Control-Allow-Headers", "Authorization,Content-Type");
        }
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            response.setStatus(HttpServletResponse.SC_NO_CONTENT);
            return;
        }

        String path = request.getRequestURI();
        if (!path.startsWith("/api/v1/")
                || path.equals("/api/v1/health")
                || path.equals("/api/v1/auth/status")
                || path.equals("/api/v1/auth/claim-admin")
                || path.equals("/api/v1/auth/login")) {
            filterChain.doFilter(request, response);
            return;
        }

        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) {
            writeUnauthorized(response, "Authentication required");
            return;
        }
        String rawToken = header.substring("Bearer ".length()).trim();
        Optional<AuthManager.SessionToken> validated = engineService.engine().authManager().validateToken(rawToken);
        if (validated.isEmpty()) {
            writeUnauthorized(response, "Invalid or expired session token");
            return;
        }

        request.setAttribute(AUTH_TOKEN_ATTR, validated.get());
        request.setAttribute(RAW_TOKEN_ATTR, rawToken);
        filterChain.doFilter(request, response);
    }

    private static void writeUnauthorized(HttpServletResponse response, String message) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json");
        response.getWriter().write("{\"errorCode\":\"AUTH_ERROR\",\"sqlState\":\"28000\",\"message\":\""
                + message.replace("\"", "\\\"") + "\"}");
    }

    public static AuthManager.SessionToken requireSession(HttpServletRequest req) {
        Object attr = req.getAttribute(AUTH_TOKEN_ATTR);
        if (attr instanceof AuthManager.SessionToken token) {
            return token;
        }
        throw new io.jupidb.core.JupiException.SecurityAuthException("Authentication required");
    }

    public static void requireRole(HttpServletRequest req, AuthManager.Role... allowed) {
        AuthManager.SessionToken token = requireSession(req);
        for (AuthManager.Role r : allowed) {
            if (token.role() == r) return;
        }
        throw new io.jupidb.core.JupiException.SecurityAuthException(
                "Insufficient role '" + token.role() + "' for this operation");
    }
}
