package io.jupidb.server.controllers;

import io.jupidb.core.Value;
import io.jupidb.engine.AuthManager;
import io.jupidb.engine.JupiSession;
import io.jupidb.query.QueryResult;
import io.jupidb.server.ApiDtos;
import io.jupidb.server.BearerAuthFilter;
import io.jupidb.server.JupiEngineService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

@RestController
@RequestMapping("/api/v1")
public class QueryController {
    private final JupiEngineService service;

    public QueryController(JupiEngineService service) {
        this.service = service;
    }

    @PostMapping("/sessions")
    public Map<String, Object> createSession(
            HttpServletRequest request,
            @RequestBody(required = false) ApiDtos.CreateSessionRequest req) {
        AuthManager.SessionToken token = BearerAuthFilter.requireSession(request);
        String db = (req == null || req.database() == null || req.database().isBlank()) ? "default" : req.database();
        JupiSession session = service.getOrCreateStudioSession(null, token, db);
        return Map.of(
                "sessionId", session.sessionId(),
                "database", session.currentDatabase(),
                "username", session.username(),
                "role", session.role().name()
        );
    }

    @DeleteMapping("/sessions/{sessionId}")
    public Map<String, Object> closeSession(HttpServletRequest request, @PathVariable String sessionId) {
        AuthManager.SessionToken token = BearerAuthFilter.requireSession(request);
        service.closeStudioSession(sessionId, token);
        return Map.of("sessionId", sessionId, "closed", true);
    }

    @PostMapping("/query")
    public Map<String, Object> executeQuery(
            HttpServletRequest request,
            @Valid @RequestBody ApiDtos.ExecuteQueryRequest req) {
        AuthManager.SessionToken token = BearerAuthFilter.requireSession(request);
        String db = (req.database() == null || req.database().isBlank()) ? "default" : req.database();

        JupiSession session = service.getOrCreateStudioSession(req.sessionId(), token, db);
        List<Value> params = new ArrayList<>();
        if (req.params() != null) {
            for (Object p : req.params()) {
                params.add(JupiEngineService.toValue(p));
            }
        }

        QueryResult result = service.engine().executeSql(session, req.sql(), params, new AtomicBoolean(false));

        List<Map<String, Object>> cols = result.columns().stream().map(c -> {
            Map<String, Object> cm = new LinkedHashMap<>();
            cm.put("name", c.name());
            cm.put("type", c.type().name());
            return cm;
        }).toList();

        List<List<Object>> rows = result.rows().stream()
                .map(row -> row.stream().map(JupiEngineService::toJsonValue).toList())
                .toList();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sessionId", session.sessionId());
        out.put("database", session.currentDatabase());
        out.put("activeTxId", session.activeTransaction() != null ? session.activeTransaction().txId() : null);
        out.put("columns", cols);
        out.put("rows", rows);
        out.put("affectedRows", result.affectedRows());
        out.put("executionDurationMs", Math.round(result.executionDurationMs() * 1000.0) / 1000.0);
        out.put("rowsExamined", result.rowsExamined());
        out.put("rowsReturned", result.rowsReturned());
        out.put("indexUsed", result.indexUsed());
        out.put("memoryUsedBytes", result.memoryUsedBytes());
        out.put("explainPlan", result.explainPlan());
        out.put("message", result.message());
        return out;
    }
}
