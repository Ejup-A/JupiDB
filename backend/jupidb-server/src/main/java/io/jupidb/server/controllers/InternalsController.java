package io.jupidb.server.controllers;

import io.jupidb.engine.AuthManager;
import io.jupidb.engine.EngineEventLog;
import io.jupidb.engine.JupiDatabaseInstance;
import io.jupidb.server.BearerAuthFilter;
import io.jupidb.server.JupiEngineService;
import io.jupidb.storage.BufferPoolManager;
import io.jupidb.tx.LockManager;
import io.jupidb.tx.Transaction;
import io.jupidb.wal.WalManager;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api/v1/databases/{db}")
public class InternalsController {
    private final JupiEngineService service;

    public InternalsController(JupiEngineService service) {
        this.service = service;
    }

    @GetMapping("/transactions")
    public Map<String, Object> transactions(@PathVariable String db) {
        JupiDatabaseInstance inst = service.requireDb(db);
        List<Map<String, Object>> active = inst.transactionManager().activeTransactions().stream().map(tx -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("txId", tx.txId());
            m.put("state", tx.state().name());
            m.put("isolationLevel", tx.isolationLevel().name());
            m.put("startedAtMs", tx.startedAtMs());
            m.put("lastLsn", tx.lastLsn());
            m.put("undoEntryCount", tx.undoLog().size());
            return m;
        }).toList();

        return Map.of(
                "activeTransactions", active,
                "activeLocks", inst.lockManager().activeLocks(),
                "deadlockHistory", inst.lockManager().deadlockHistory()
        );
    }

    @PostMapping("/transactions/{txId}/rollback")
    public Map<String, Object> forceRollback(
            HttpServletRequest request,
            @PathVariable String db,
            @PathVariable long txId) {
        BearerAuthFilter.requireRole(request, AuthManager.Role.ADMIN);
        JupiDatabaseInstance inst = service.requireDb(db);
        Transaction target = inst.transactionManager().activeTransactions().stream()
                .filter(t -> t.txId() == txId)
                .findFirst()
                .orElseThrow(() -> new io.jupidb.core.JupiException.TransactionException(
                        "Active transaction not found: " + txId));
        inst.transactionManager().rollback(target);
        service.engine().eventLog().record(EngineEventLog.Level.WARN, EngineEventLog.Category.TRANSACTION, db,
                "Administrator rolled back transaction " + txId);
        return Map.of("txId", txId, "state", target.state().name());
    }

    @GetMapping("/locks")
    public List<LockManager.LockGrantInfo> locks(@PathVariable String db) {
        return service.requireDb(db).lockManager().activeLocks();
    }

    @GetMapping("/deadlocks")
    public List<LockManager.DeadlockEvent> deadlocks(@PathVariable String db) {
        return service.requireDb(db).lockManager().deadlockHistory();
    }

    @GetMapping("/storage")
    public Map<String, Object> storageStatus(@PathVariable String db) {
        JupiDatabaseInstance inst = service.requireDb(db);
        BufferPoolManager.BufferPoolStats bp = inst.bufferPool().stats();
        WalManager.WalStatus wal = inst.walManager().status();

        return Map.of(
                "database", inst.name(),
                "pageSize", inst.diskManager().pageSize(),
                "totalPages", inst.diskManager().totalPages(),
                "dataFileBytes", inst.diskManager().fileSizeBytes(),
                "cachedPageIds", inst.bufferPool().cachedPageIds().stream().sorted().toList(),
                "bufferPool", Map.of(
                        "capacity", bp.capacity(),
                        "usedFrames", bp.usedFrames(),
                        "pinnedFrames", bp.pinnedFrames(),
                        "dirtyFrames", bp.dirtyFrames(),
                        "hits", bp.hits(),
                        "misses", bp.misses(),
                        "hitRatio", bp.hitRatio(),
                        "evictions", bp.evictions(),
                        "flushes", bp.flushes()
                ),
                "wal", wal,
                "startupRecovery", inst.startupRecovery()
        );
    }

    @GetMapping("/pages/{pageId}")
    public Map<String, Object> inspectPage(@PathVariable String db, @PathVariable int pageId) {
        JupiDatabaseInstance inst = service.requireDb(db);
        BufferPoolManager.PageInspection pi = inst.bufferPool().inspectPage(pageId);
        byte[] preview = pi.headerAndPreviewBytes();

        List<String> hexLines = new ArrayList<>();
        for (int off = 0; off < preview.length; off += 16) {
            StringBuilder hex = new StringBuilder();
            StringBuilder ascii = new StringBuilder();
            for (int i = 0; i < 16; i++) {
                if (off + i < preview.length) {
                    int b = preview[off + i] & 0xFF;
                    hex.append(String.format("%02X ", b));
                    ascii.append(b >= 32 && b < 127 ? (char) b : '.');
                } else {
                    hex.append("   ");
                }
            }
            hexLines.add(String.format("%04X  %s |%s|", off, hex, ascii));
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("pageId", pi.pageId());
        out.put("pageType", pi.pageType().name());
        out.put("slotCount", pi.slotCount());
        out.put("freeSpaceOffset", pi.freeSpaceOffset());
        out.put("pageLsn", pi.pageLsn());
        out.put("nextPageId", pi.nextPageId());
        out.put("checksumHex", String.format("0x%08X", pi.checksum()));
        out.put("checksumValid", pi.checksumValid());
        out.put("inBufferPool", pi.inBufferPool());
        out.put("dirty", pi.dirty());
        out.put("pinCount", pi.pinCount());
        out.put("hexLines", hexLines);
        return out;
    }

    @PostMapping("/checkpoint")
    public Map<String, Object> checkpoint(HttpServletRequest request, @PathVariable String db) {
        BearerAuthFilter.requireRole(request, AuthManager.Role.ADMIN);
        JupiDatabaseInstance inst = service.requireDb(db);
        long lsn = inst.checkpoint();
        service.engine().eventLog().record(EngineEventLog.Level.INFO, EngineEventLog.Category.STORAGE, db,
                "Manual checkpoint completed at LSN " + lsn);
        return Map.of(
                "checkpointLsn", lsn,
                "wal", inst.walManager().status()
        );
    }
}
