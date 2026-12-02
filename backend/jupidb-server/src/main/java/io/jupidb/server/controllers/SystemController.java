package io.jupidb.server.controllers;

import io.jupidb.engine.AuthManager;
import io.jupidb.engine.EngineEventLog;
import io.jupidb.engine.JupiDatabaseInstance;
import io.jupidb.engine.JupiEngine;
import io.jupidb.server.ApiDtos;
import io.jupidb.server.BearerAuthFilter;
import io.jupidb.server.JupiEngineService;
import io.jupidb.storage.BufferPoolManager;
import io.jupidb.wal.WalManager;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.*;
import java.util.function.Consumer;

@RestController
@RequestMapping("/api/v1")
public class SystemController {
    private final JupiEngineService service;

    public SystemController(JupiEngineService service) {
        this.service = service;
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        JupiEngine engine = service.engine();
        return Map.of(
                "status", "UP",
                "version", JupiEngine.ENGINE_VERSION,
                "uptimeMs", System.currentTimeMillis() - engine.startedAtMs(),
                "databaseCount", engine.listDatabaseNames().size(),
                "wirePort", service.wirePort()
        );
    }

    @GetMapping("/metrics")
    public Map<String, Object> metrics(@RequestParam(defaultValue = "default") String database) {
        JupiEngine engine = service.engine();
        JupiDatabaseInstance db = service.requireDb(database);
        BufferPoolManager.BufferPoolStats bp = db.bufferPool().stats();
        WalManager.WalStatus wal = db.walManager().status();

        var queries = engine.eventLog().listQueryHistory(100);
        double avgLatencyMs = queries.isEmpty() ? 0.0
                : queries.stream().mapToDouble(EngineEventLog.QueryHistoryEntry::durationMs).average().orElse(0.0);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("database", db.name());
        res.put("engineVersion", JupiEngine.ENGINE_VERSION);
        res.put("uptimeMs", System.currentTimeMillis() - engine.startedAtMs());
        res.put("wirePort", service.wirePort());
        res.put("databaseCount", engine.listDatabaseNames().size());
        res.put("tableCount", db.catalog().listTables().size());
        res.put("databaseSizeBytes", db.sizeBytes());
        res.put("activeSessions", engine.listSessions().size());
        res.put("sessions", engine.listSessions());
        res.put("activeTransactions", db.transactionManager().activeTransactions().size());
        res.put("activeLocks", db.lockManager().activeLocks().size());
        res.put("deadlockCount", db.lockManager().deadlockHistory().size());
        res.put("avgQueryLatencyMs", Math.round(avgLatencyMs * 100.0) / 100.0);
        res.put("recentQueryCount", queries.size());

        res.put("bufferPool", Map.of(
                "capacity", bp.capacity(),
                "usedFrames", bp.usedFrames(),
                "pinnedFrames", bp.pinnedFrames(),
                "dirtyFrames", bp.dirtyFrames(),
                "hits", bp.hits(),
                "misses", bp.misses(),
                "hitRatio", Math.round(bp.hitRatio() * 10000.0) / 10000.0,
                "evictions", bp.evictions(),
                "flushes", bp.flushes(),
                "totalDiskPages", bp.totalDiskPages()
        ));

        res.put("wal", Map.of(
                "currentSegment", wal.currentSegment(),
                "currentLsn", wal.currentLsn(),
                "flushedLsn", wal.flushedLsn(),
                "lastCheckpointLsn", wal.lastCheckpointLsn(),
                "segmentCount", wal.segmentCount(),
                "totalWalBytes", wal.totalWalBytes(),
                "syncOnCommit", wal.syncOnCommit()
        ));
        return res;
    }

    @GetMapping("/settings")
    public JupiEngine.RuntimeSettings getSettings() {
        return service.engine().runtimeSettings();
    }

    @PutMapping("/settings")
    public JupiEngine.RuntimeSettings updateSettings(
            HttpServletRequest request,
            @Valid @RequestBody ApiDtos.UpdateSettingsRequest req) {
        BearerAuthFilter.requireRole(request, AuthManager.Role.ADMIN);
        return service.engine().updateRuntimeSettings(
                req.syncOnCommit(), req.lockTimeoutMs(), req.queryTimeoutMs(), req.maxQueryRows());
    }

    @GetMapping("/logs")
    public List<EngineEventLog.LogEntry> listLogs(
            @RequestParam(required = false) String level,
            @RequestParam(required = false) String category,
            @RequestParam(defaultValue = "200") int limit) {
        EngineEventLog.Level lvl = (level == null || level.isBlank()) ? null
                : EngineEventLog.Level.valueOf(level.toUpperCase(Locale.ROOT));
        EngineEventLog.Category cat = (category == null || category.isBlank()) ? null
                : EngineEventLog.Category.valueOf(category.toUpperCase(Locale.ROOT));
        return service.engine().eventLog().listLogs(lvl, cat, Math.min(500, Math.max(1, limit)));
    }

    @GetMapping(value = "/logs/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamLogs() {
        SseEmitter emitter = new SseEmitter(0L);
        Consumer<EngineEventLog.LogEntry> listener = entry -> {
            try {
                emitter.send(SseEmitter.event().name("log").data(entry));
            } catch (IOException e) {
                emitter.complete();
            }
        };
        service.engine().eventLog().subscribe(listener);
        emitter.onCompletion(() -> service.engine().eventLog().unsubscribe(listener));
        emitter.onTimeout(() -> {
            service.engine().eventLog().unsubscribe(listener);
            emitter.complete();
        });
        emitter.onError(ex -> service.engine().eventLog().unsubscribe(listener));
        return emitter;
    }

    @GetMapping("/queries/history")
    public List<EngineEventLog.QueryHistoryEntry> queryHistory(@RequestParam(defaultValue = "100") int limit) {
        return service.engine().eventLog().listQueryHistory(Math.min(200, Math.max(1, limit)));
    }
}
