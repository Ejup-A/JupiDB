package io.jupidb.wal;

import io.jupidb.core.*;
import io.jupidb.storage.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WalAndRecoveryTest {

    @TempDir
    Path tempDir;

    @Test
    void redoRestoresCommittedWriteNotFlushedToDataFile() {
        Path dbFile = tempDir.resolve("redo.jdb");
        Path walDir = tempDir.resolve("wal");
        int pageSize = 4096;
        int dataPageId;

        // 1. Create initial committed page and flush
        try (DiskManager disk = new DiskManager(dbFile, pageSize);
             BufferPoolManager bpm = new BufferPoolManager(disk, 16);
             WalManager wal = new WalManager(walDir, 1024 * 1024, true)) {
            Page p = bpm.newPage(PageType.TABLE_HEAP);
            dataPageId = p.pageId();
            SlottedPage.initialize(p, dataPageId);
            p.updateChecksum();
            bpm.unpinPage(dataPageId, true);
            bpm.flushAllPages();

            // Tx 1 writes a tuple, logs WAL + COMMIT, but CRASHES before flushing dirty page!
            long lsn1 = wal.appendBegin(1L);
            Page dirty = bpm.fetchPage(dataPageId);
            byte[] before = dirty.rawBytes().clone();
            SlottedPage sp = new SlottedPage(dirty);
            sp.insertTuple("committed-before-crash".getBytes());
            dirty.updateChecksum();
            byte[] after = dirty.rawBytes().clone();
            long lsn2 = wal.appendPageWrite(1L, lsn1, dataPageId, 0, before, after);
            dirty.setPageLsn(lsn2);
            wal.appendCommit(1L, lsn2);
            // Intentionally DO NOT call bpm.flushAllPages() -> simulate sudden kill!
            bpm.unpinPage(dataPageId, false);
        }

        // Verify disk data page alone does NOT yet have the tuple before recovery
        try (DiskManager rawDisk = new DiskManager(dbFile, pageSize)) {
            Page raw = rawDisk.readPage(dataPageId);
            assertThat(new SlottedPage(raw).liveTupleCount()).isZero();
        }

        // 2. Reopen and run RecoveryManager
        try (DiskManager disk = new DiskManager(dbFile, pageSize);
             WalManager wal = new WalManager(walDir, 1024 * 1024, true)) {
            RecoveryManager.RecoveryReport report = RecoveryManager.recover(disk, wal);
            assertThat(report.committedTxCount()).isEqualTo(1);
            assertThat(report.redoPagesApplied()).isGreaterThanOrEqualTo(1);

            Page recovered = disk.readPage(dataPageId);
            SlottedPage sp = new SlottedPage(recovered);
            assertThat(sp.liveTupleCount()).isEqualTo(1);
            assertThat(new String(sp.getTuple(0))).isEqualTo("committed-before-crash");

            // Idempotent repeated recovery
            RecoveryManager.RecoveryReport second = RecoveryManager.recover(disk, wal);
            assertThat(second.redoPagesApplied()).isZero();
            assertThat(second.undoPagesApplied()).isZero();
        }
    }

    @Test
    void undoRollsBackUncommittedDirtyPagesStolenToDisk() {
        Path dbFile = tempDir.resolve("undo.jdb");
        Path walDir = tempDir.resolve("wal");
        int pageSize = 4096;
        int dataPageId;

        try (DiskManager disk = new DiskManager(dbFile, pageSize);
             BufferPoolManager bpm = new BufferPoolManager(disk, 16);
             WalManager wal = new WalManager(walDir, 1024 * 1024, true)) {
            bpm.setWalFlushCallback(wal);

            Page p = bpm.newPage(PageType.TABLE_HEAP);
            dataPageId = p.pageId();
            SlottedPage.initialize(p, dataPageId);
            long tx1Begin = wal.appendBegin(1L);
            byte[] emptyBefore = new byte[pageSize];
            SlottedPage sp = new SlottedPage(p);
            sp.insertTuple("tx1-durable".getBytes());
            p.updateChecksum();
            long tx1Write = wal.appendPageWrite(1L, tx1Begin, dataPageId, 0, emptyBefore, p.rawBytes().clone());
            p.setPageLsn(tx1Write);
            wal.appendCommit(1L, tx1Write);
            bpm.unpinPage(dataPageId, true);
            bpm.flushAllPages();

            // Tx 2 modifies the page and its dirty page IS flushed/evicted to disk, then crash before COMMIT!
            long tx2Begin = wal.appendBegin(2L);
            Page dirty = bpm.fetchPage(dataPageId);
            byte[] beforeTx2 = dirty.rawBytes().clone();
            new SlottedPage(dirty).insertTuple("tx2-uncommitted".getBytes());
            dirty.updateChecksum();
            long tx2Write = wal.appendPageWrite(2L, tx2Begin, dataPageId, 0, beforeTx2, dirty.rawBytes().clone());
            dirty.setPageLsn(tx2Write);
            bpm.unpinPage(dataPageId, true);
            bpm.flushAllPages(); // STEAL: dirty page reached disk, but Tx 2 never committed!
        }

        // Recover: Tx 2 must be undone, Tx 1 preserved!
        try (DiskManager disk = new DiskManager(dbFile, pageSize);
             WalManager wal = new WalManager(walDir, 1024 * 1024, true)) {
            RecoveryManager.RecoveryReport report = RecoveryManager.recover(disk, wal);
            assertThat(report.undoneTxCount()).isEqualTo(1);
            assertThat(report.undoPagesApplied()).isEqualTo(1);

            Page recovered = disk.readPage(dataPageId);
            SlottedPage sp = new SlottedPage(recovered);
            assertThat(sp.liveTupleCount()).isEqualTo(1);
            assertThat(new String(sp.getTuple(0))).isEqualTo("tx1-durable");

            // Repeated recovery must do zero additional work
            RecoveryManager.RecoveryReport second = RecoveryManager.recover(disk, wal);
            assertThat(second.undoneTxCount()).isZero();
            assertThat(second.undoPagesApplied()).isZero();
        }
    }

    @Test
    void truncatesCorruptedWalTailAndHandlesFaultInjection() throws Exception {
        Path dbFile = tempDir.resolve("fault.jdb");
        Path walDir = tempDir.resolve("wal");
        int pageSize = 4096;

        try (DiskManager disk = new DiskManager(dbFile, pageSize);
             BufferPoolManager bpm = new BufferPoolManager(disk, 16);
             WalManager wal = new WalManager(walDir, 64 * 1024, true)) {
            long b1 = wal.appendBegin(10L);
            wal.appendCommit(10L, b1);

            // Inject crash before COMMIT record is written for tx 11
            wal.setFaultInjector(point -> {
                if (point == WalFaultInjector.CrashPoint.BEFORE_COMMIT_WRITE) {
                    throw new WalFaultInjector.SimulatedCrashException(point);
                }
            });
            long b11 = wal.appendBegin(11L);
            assertThatThrownBy(() -> wal.appendCommit(11L, b11))
                    .isInstanceOf(WalFaultInjector.SimulatedCrashException.class);
        }

        // Append garbage bytes to WAL tail simulating partial torn write
        Path seg = Files.list(walDir).findFirst().orElseThrow();
        try (FileChannel ch = FileChannel.open(seg, StandardOpenOption.WRITE, StandardOpenOption.APPEND)) {
            ch.write(ByteBuffer.wrap(new byte[]{0x4A, 0x57, 0x41, 0x4C, 0x00, 0x00, 0x01, 0x00, 0x7F}));
        }

        try (DiskManager disk = new DiskManager(dbFile, pageSize);
             WalManager wal = new WalManager(walDir, 64 * 1024, true)) {
            RecoveryManager.RecoveryReport report = RecoveryManager.recover(disk, wal);
            assertThat(report.truncatedTailRecords()).isGreaterThanOrEqualTo(1);
            assertThat(report.truncatedBytes()).isGreaterThan(0);
            assertThat(report.committedTxCount()).isEqualTo(1);
            assertThat(report.undoneTxCount()).isEqualTo(1);
        }
    }
}
