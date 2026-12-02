package io.jupidb.wal;

import io.jupidb.storage.DiskManager;
import io.jupidb.storage.FileHeaderPage;
import io.jupidb.storage.Page;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;

/**
 * Implements 3-phase crash recovery (Analysis -> Redo -> Undo) over JupiDB WAL segments.
 *
 * Guarantees:
 * - Committed transactions (with COMMIT record persisted in WAL) are redone if their
 *   page writes had not reached the main database file before crash.
 * - Uncommitted transactions (BEGIN without COMMIT/ABORT) are undone in reverse LSN order,
 *   emitting CLR_PAGE_WRITE + ABORT records so repeated recovery remains idempotent.
 * - Partial or corrupted WAL tail records are truncated cleanly at the last valid CRC32C record.
 */
public final class RecoveryManager {
    private static final Logger log = LoggerFactory.getLogger(RecoveryManager.class);

    public record RecoveryReport(
            int totalRecordsScanned,
            int truncatedTailRecords,
            long truncatedBytes,
            int committedTxCount,
            int undoneTxCount,
            int redoPagesApplied,
            int undoPagesApplied,
            long highestLsn
    ) {}

    private enum TxOutcome { ACTIVE, COMMITTED, ABORTED }

    private RecoveryManager() {}

    public static RecoveryReport recover(DiskManager diskManager, WalManager walManager) {
        WalManager.ReadResult read = walManager.readAllAndRepairTail();
        List<WalRecord> records = read.records();

        if (records.isEmpty()) {
            Page header = diskManager.readPage(0);
            long cpLsn = FileHeaderPage.lastCheckpointLsn(header);
            walManager.initializeLsnFloor(cpLsn, cpLsn);
            return new RecoveryReport(0, read.truncatedTailRecords(), read.truncatedBytes(),
                    0, 0, 0, 0, cpLsn);
        }

        // Phase 1: Analysis
        Map<Long, TxOutcome> txStatus = new LinkedHashMap<>();
        long highestLsn = 0;
        long checkpointLsn = 0;

        for (WalRecord rec : records) {
            highestLsn = Math.max(highestLsn, rec.lsn());
            switch (rec.type()) {
                case BEGIN -> txStatus.put(rec.txId(), TxOutcome.ACTIVE);
                case COMMIT -> txStatus.put(rec.txId(), TxOutcome.COMMITTED);
                case ABORT -> txStatus.put(rec.txId(), TxOutcome.ABORTED);
                case CHECKPOINT -> checkpointLsn = Math.max(checkpointLsn, rec.lsn());
                case PAGE_WRITE, CLR_PAGE_WRITE -> txStatus.putIfAbsent(rec.txId(), TxOutcome.ACTIVE);
            }
        }

        int committedCount = 0;
        Set<Long> loserTxIds = new LinkedHashSet<>();
        for (var entry : txStatus.entrySet()) {
            if (entry.getValue() == TxOutcome.COMMITTED) {
                committedCount++;
            } else if (entry.getValue() == TxOutcome.ACTIVE) {
                loserTxIds.add(entry.getKey());
            }
        }

        // Phase 2: Redo (replay all PAGE_WRITE / CLR_PAGE_WRITE where disk pageLsn < record.lsn)
        int redoApplied = 0;
        for (WalRecord rec : records) {
            if (rec.type() != WalRecordType.PAGE_WRITE && rec.type() != WalRecordType.CLR_PAGE_WRITE) {
                continue;
            }
            int pageId = rec.pageId();
            while (diskManager.totalPages() <= pageId) {
                diskManager.allocatePageId();
            }
            Page page = loadPageSafely(diskManager, pageId);
            if (page.pageLsn() < rec.lsn()) {
                byte[] after = rec.afterBytes();
                System.arraycopy(after, 0, page.rawBytes(), rec.offset(), after.length);
                page.setPageLsn(rec.lsn());
                diskManager.writePage(page);
                redoApplied++;
            }
        }

        walManager.initializeLsnFloor(highestLsn, checkpointLsn);

        // Phase 3: Undo uncommitted transactions in reverse LSN order
        int undoApplied = 0;
        if (!loserTxIds.isEmpty()) {
            Map<Long, Long> lastLsnByTx = new HashMap<>();
            for (WalRecord rec : records) {
                if (loserTxIds.contains(rec.txId())) {
                    lastLsnByTx.put(rec.txId(), rec.lsn());
                }
            }

            for (int i = records.size() - 1; i >= 0; i--) {
                WalRecord rec = records.get(i);
                if (rec.type() != WalRecordType.PAGE_WRITE || !loserTxIds.contains(rec.txId())) {
                    continue;
                }
                int pageId = rec.pageId();
                Page page = loadPageSafely(diskManager, pageId);
                byte[] before = rec.beforeBytes();
                long prev = lastLsnByTx.getOrDefault(rec.txId(), rec.lsn());
                long clrLsn = walManager.appendClrPageWrite(rec.txId(), prev, pageId, rec.offset(), before);
                lastLsnByTx.put(rec.txId(), clrLsn);

                System.arraycopy(before, 0, page.rawBytes(), rec.offset(), before.length);
                page.setPageLsn(clrLsn);
                diskManager.writePage(page);
                undoApplied++;
                highestLsn = Math.max(highestLsn, clrLsn);
            }

            for (long txId : loserTxIds) {
                long prev = lastLsnByTx.getOrDefault(txId, -1L);
                long abortLsn = walManager.appendAbort(txId, prev);
                highestLsn = Math.max(highestLsn, abortLsn);
            }
        }

        walManager.flush();
        diskManager.sync();

        RecoveryReport report = new RecoveryReport(
                records.size(),
                read.truncatedTailRecords(),
                read.truncatedBytes(),
                committedCount,
                loserTxIds.size(),
                redoApplied,
                undoApplied,
                highestLsn
        );
        if (redoApplied > 0 || undoApplied > 0 || read.truncatedTailRecords() > 0) {
            log.info("JupiDB WAL recovery completed: {}", report);
        }
        return report;
    }

    /**
     * Reads a page during redo/undo, tolerating freshly allocated zero-filled pages
     * whose magic/checksum has not yet been written before a crash.
     */
    private static Page loadPageSafely(DiskManager diskManager, int pageId) {
        try {
            return diskManager.readPage(pageId);
        } catch (RuntimeException ex) {
            // If a crash occurred immediately after allocatePageId() before initial writePage,
            // return a blank page buffer so Redo can populate the full page image.
            return new Page(diskManager.pageSize());
        }
    }
}
