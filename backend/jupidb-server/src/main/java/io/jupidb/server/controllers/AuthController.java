package io.jupidb.server.controllers;

import io.jupidb.core.JupiException;
import io.jupidb.engine.AuthManager;
import io.jupidb.engine.JupiEngine;
import io.jupidb.server.ApiDtos;
import io.jupidb.server.BearerAuthFilter;
import io.jupidb.server.JupiEngineService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Locale;
import java.util.Map;

@RestController
@RequestMapping("/api/v1")
public class AuthController {
    private final JupiEngineService service;

    public AuthController(JupiEngineService service) {
        this.service = service;
    }

    @GetMapping("/auth/status")
    public Map<String, Object> status() {
        return Map.of(
                "needsAdminBootstrap", service.engine().authManager().needsAdminBootstrap(),
                "engineVersion", JupiEngine.ENGINE_VERSION
        );
    }

    @PostMapping("/auth/claim-admin")
    public Map<String, Object> claimAdmin(@Valid @RequestBody ApiDtos.ClaimAdminRequest req) {
        AuthManager.SessionToken st = service.engine().authManager().claimInitialAdmin(req.username(), req.password());
        return tokenResponse(st);
    }

    @PostMapping("/auth/login")
    public Map<String, Object> login(@Valid @RequestBody ApiDtos.LoginRequest req) {
        AuthManager.SessionToken st = service.engine().authManager().authenticate(req.username(), req.password());
        return tokenResponse(st);
    }

    @PostMapping("/auth/logout")
    public Map<String, Object> logout(HttpServletRequest request) {
        String raw = (String) request.getAttribute(BearerAuthFilter.RAW_TOKEN_ATTR);
        service.engine().authManager().revokeToken(raw);
        return Map.of("signedOut", true);
    }

    @GetMapping("/auth/me")
    public Map<String, Object> me(HttpServletRequest request) {
        AuthManager.SessionToken st = BearerAuthFilter.requireSession(request);
        return Map.of(
                "username", st.username(),
                "role", st.role().name(),
                "expiresAtMs", st.expiresAtMs()
        );
    }

    @GetMapping("/users")
    public List<AuthManager.PublicUserInfo> listUsers(HttpServletRequest request) {
        BearerAuthFilter.requireRole(request, AuthManager.Role.ADMIN);
        return service.engine().authManager().listUsers();
    }

    @PostMapping("/users")
    public AuthManager.PublicUserInfo createUser(
            HttpServletRequest request,
            @Valid @RequestBody ApiDtos.CreateUserRequest req) {
        BearerAuthFilter.requireRole(request, AuthManager.Role.ADMIN);
        AuthManager.Role role;
        try {
            role = AuthManager.Role.valueOf(req.role().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new JupiException.SemanticException("Role must be ADMIN, READ_WRITE, or READ_ONLY");
        }
        return service.engine().authManager().createUser(req.username(), req.password(), role);
    }

    private static Map<String, Object> tokenResponse(AuthManager.SessionToken st) {
        return Map.of(
                "token", st.token(),
                "username", st.username(),
                "role", st.role().name(),
                "expiresAtMs", st.expiresAtMs()
        );
    }
}
