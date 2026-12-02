package io.jupidb.wal;

import io.jupidb.core.JupiException;
import io.jupidb.storage.BufferPoolManager;
import io.jupidb.storage.FileHeaderPage;
import io.jupidb.storage.Page;
import io.jupidb.storage.WalFlushCallback;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Append-only segmented Write-Ahead Log manager.
 * Guarantees monotonic LSNs, CRC32C checksums per record, segment rotation,
 * and fsync durability prior to commit acknowledgement or dirty-page eviction.
 */
public final class WalManager implements WalFlushCallback, AutoCloseable {
    public record WalStatus(
            String currentSegment,
            long currentLsn,
            long flushedLsn,
            long lastCheckpointLsn,
            int segmentCount,
            long totalWalBytes,
            boolean syncOnCommit
    ) {}

    public record ReadResult(List<WalRecord> records, int truncatedTailRecords, long truncatedBytes) {}

    private final Path walDir;
    private final long maxSegmentBytes;
    private final boolean syncOnCommit;
    private final ReentrantLock writeLock = new ReentrantLock();
    private volatile WalFaultInjector faultInjector = WalFaultInjector.NONE;

    private final AtomicLong nextLsn = new AtomicLong(1);
    private volatile long flushedLsn = 0;
    private volatile long lastCheckpointLsn = 0;

    private int currentSegmentNumber = 1;
    private Path currentSegmentPath;
    private FileChannel currentChannel;
    private long currentSegmentSize = 0;
    private boolean closed = false;

    public WalManager(Path walDir, long maxSegmentBytes, boolean syncOnCommit) {
        this.walDir = walDir;
        this.maxSegmentBytes = maxSegmentBytes;
        this.syncOnCommit = syncOnCommit;
        try {
            Files.createDirectories(walDir);
            List<Path> segments = listSegments();
            if (segments.isEmpty()) {
                this.currentSegmentNumber = 1;
                openSegment(1);
            } else {
                Path last = segments.getLast();
                this.currentSegmentNumber = parseSegmentNumber(last);
                openSegment(this.currentSegmentNumber);
                this.currentSegmentSize = currentChannel.size();
            }
        } catch (IOException e) {
            throw new JupiException.StorageException("Failed to initialize WAL directory: " + walDir, e);
        }
    }

    public void setFaultInjector(WalFaultInjector injector) {
        this.faultInjector = injector == null ? WalFaultInjector.NONE : injector;
    }

    public void initializeLsnFloor(long highestSeenLsn, long checkpointLsn) {
        writeLock.lock();
        try {
            if (highestSeenLsn >= nextLsn.get()) {
                nextLsn.set(highestSeenLsn + 1);
            }
            this.flushedLsn = Math.max(this.flushedLsn, highestSeenLsn);
            this.lastCheckpointLsn = checkpointLsn;
        } finally {
            writeLock.unlock();
        }
    }

    public long appendBegin(long txId) {
        return appendRecord(txId, -1L, WalRecordType.BEGIN, -1, 0, null, null, null);
    }

    public long appendPageWrite(long txId, long prevLsn, int pageId, int offset, byte[] beforeBytes, byte[] afterBytes) {
        return appendRecord(txId, prevLsn, WalRecordType.PAGE_WRITE, pageId, offset, beforeBytes, afterBytes, null);
    }

    public long appendClrPageWrite(long txId, long prevLsn, int pageId, int offset, byte[] afterBytes) {
        return appendRecord(txId, prevLsn, WalRecordType.CLR_PAGE_WRITE, pageId, offset, new byte[0], afterBytes, null);
    }

    public long appendCommit(long txId, long prevLsn) {
        faultInjector.check(WalFaultInjector.CrashPoint.BEFORE_COMMIT_WRITE);
        long lsn = appendRecord(txId, prevLsn, WalRecordType.COMMIT, -1, 0, null, null, null);
        if (syncOnCommit) {
            ensureFlushed(lsn);
        }
        return lsn;
    }

    public long appendAbort(long txId, long prevLsn) {
        long lsn = appendRecord(txId, prevLsn, WalRecordType.ABORT, -1, 0, null, null, null);
        if (syncOnCommit) {
            ensureFlushed(lsn);
        }
        return lsn;
    }

    public long checkpoint(BufferPoolManager bpm, long[] activeTxIds) {
        writeLock.lock();
        try {
            long lsn = appendRecord(0L, -1L, WalRecordType.CHECKPOINT, -1, 0, null, null, activeTxIds);
            flushInternal(lsn);
            bpm.flushAllPages();
            faultInjector.check(WalFaultInjector.CrashPoint.MID_CHECKPOINT_BEFORE_HEADER_UPDATE);
            Page header = bpm.fetchPage(0);
            try {
                FileHeaderPage.setLastCheckpointLsn(header, lsn);
                header.setPageLsn(lsn);
            } finally {
                bpm.unpinPage(0, true);
            }
            bpm.flushPage(0);
            bpm.diskManager().sync();
            this.lastCheckpointLsn = lsn;
            return lsn;
        } finally {
            writeLock.unlock();
        }
    }

    private long appendRecord(long txId, long prevLsn, WalRecordType type, int pageId, int offset,
                              byte[] before, byte[] after, long[] activeTxIds) {
        writeLock.lock();
        try {
            if (closed) {
                throw new JupiException.StorageException("WalManager is closed");
            }
            if (currentSegmentSize >= maxSegmentBytes) {
                rotateSegment();
            }
            long lsn = nextLsn.getAndIncrement();
            WalRecord rec = new WalRecord(
                    lsn, prevLsn, txId, type, System.currentTimeMillis(),
                    pageId, offset, before, after, activeTxIds);
            byte[] encoded = rec.serialize();

            ByteBuffer buf = ByteBuffer.wrap(encoded);
            while (buf.hasRemaining()) {
                currentChannel.write(buf);
            }
            currentSegmentSize += encoded.length;
            return lsn;
        } catch (IOException e) {
            throw new JupiException.StorageException("Failed to append WAL record", e);
        } finally {
            writeLock.unlock();
        }
    }

    @Override
    public void ensureFlushed(long requiredLsn) {
        if (flushedLsn >= requiredLsn) {
            return;
        }
        writeLock.lock();
        try {
            flushInternal(requiredLsn);
        } finally {
            writeLock.unlock();
        }
    }

    public void flush() {
        writeLock.lock();
        try {
            flushInternal(nextLsn.get() - 1);
        } finally {
            writeLock.unlock();
        }
    }

    private void flushInternal(long targetLsn) {
        try {
            faultInjector.check(WalFaultInjector.CrashPoint.BEFORE_WAL_FLUSH);
            if (currentChannel != null && currentChannel.isOpen()) {
                currentChannel.force(true);
            }
            flushedLsn = Math.max(flushedLsn, Math.max(targetLsn, nextLsn.get() - 1));
            faultInjector.check(WalFaultInjector.CrashPoint.AFTER_WAL_FLUSH_BEFORE_PAGE_WRITE);
        } catch (IOException e) {
            throw new JupiException.StorageException("Failed to fsync WAL segment", e);
        }
    }

    /**
     * Reads all valid WAL records across segments in order.
     * Any partial or CRC-corrupt tail record at the end of a segment is safely truncated.
     */
    public ReadResult readAllAndRepairTail() {
        writeLock.lock();
        try {
            List<Path> segments = listSegments();
            List<WalRecord> records = new ArrayList<>();
            int truncatedRecords = 0;
            long truncatedBytes = 0;

            for (Path seg : segments) {
                byte[] all = Files.readAllBytes(seg);
                int pos = 0;
                int lastValidEnd = 0;
                while (pos + 8 <= all.length) {
                    ByteBuffer header = ByteBuffer.wrap(all, pos, 8).order(ByteOrder.BIG_ENDIAN);
                    int magic = header.getInt();
                    int len = header.getInt();
                    if (magic != WalRecord.WAL_MAGIC || len < WalRecord.FIXED_HEADER_SIZE + WalRecord.TRAILER_SIZE
                            || pos + len > all.length) {
                        // Partial/corrupted tail detected
                        truncatedRecords++;
                        truncatedBytes += (all.length - pos);
                        truncateSegment(seg, lastValidEnd);
                        break;
                    }
                    byte[] slice = Arrays.copyOfRange(all, pos, pos + len);
                    try {
                        WalRecord rec = WalRecord.deserialize(slice);
                        records.add(rec);
                        pos += len;
                        lastValidEnd = pos;
                    } catch (WalRecord.CorruptWalException e) {
                        truncatedRecords++;
                        truncatedBytes += (all.length - pos);
                        truncateSegment(seg, lastValidEnd);
                        break;
                    }
                }
                if (pos < all.length && pos == lastValidEnd) {
                    // Trailing < 8 partial bytes
                    truncatedRecords++;
                    truncatedBytes += (all.length - pos);
                    truncateSegment(seg, lastValidEnd);
                }
            }
            return new ReadResult(records, truncatedRecords, truncatedBytes);
        } catch (IOException e) {
            throw new JupiException.StorageException("Failed reading WAL segments", e);
        } finally {
            writeLock.unlock();
        }
    }

    public WalStatus status() {
        writeLock.lock();
        try {
            List<Path> segs = listSegments();
            long totalBytes = 0;
            for (Path s : segs) {
                totalBytes += Files.size(s);
            }
            return new WalStatus(
                    currentSegmentPath.getFileName().toString(),
                    nextLsn.get() - 1,
                    flushedLsn,
                    lastCheckpointLsn,
                    segs.size(),
                    totalBytes,
                    syncOnCommit
            );
        } catch (IOException e) {
            throw new JupiException.StorageException("Failed to inspect WAL status", e);
        } finally {
            writeLock.unlock();
        }
    }

    private void truncateSegment(Path seg, long validSize) throws IOException {
        if (seg.equals(currentSegmentPath) && currentChannel != null && currentChannel.isOpen()) {
            currentChannel.truncate(validSize);
            currentChannel.position(validSize);
            currentChannel.force(true);
            currentSegmentSize = validSize;
        } else {
            try (FileChannel ch = FileChannel.open(seg, StandardOpenOption.WRITE)) {
                ch.truncate(validSize);
                ch.force(true);
            }
        }
    }

    private void rotateSegment() throws IOException {
        if (currentChannel != null) {
            currentChannel.force(true);
            currentChannel.close();
        }
        currentSegmentNumber++;
        openSegment(currentSegmentNumber);
        currentSegmentSize = 0;
    }

    private void openSegment(int segNum) throws IOException {
        String name = String.format("wal-%08d.log", segNum);
        currentSegmentPath = walDir.resolve(name);
        currentChannel = FileChannel.open(currentSegmentPath,
                StandardOpenOption.CREATE,
                StandardOpenOption.READ,
                StandardOpenOption.WRITE);
        currentChannel.position(currentChannel.size());
    }

    private List<Path> listSegments() throws IOException {
        if (!Files.exists(walDir)) {
            return List.of();
        }
        try (var stream = Files.list(walDir)) {
            return stream
                    .filter(p -> p.getFileName().toString().startsWith("wal-")
                            && p.getFileName().toString().endsWith(".log"))
                    .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                    .toList();
        }
    }

    private static int parseSegmentNumber(Path p) {
        String name = p.getFileName().toString();
        String num = name.substring("wal-".length(), name.length() - ".log".length());
        return Integer.parseInt(num);
    }

    @Override
    public void close() {
        writeLock.lock();
        try {
            if (!closed) {
                if (currentChannel != null && currentChannel.isOpen()) {
                    currentChannel.force(true);
                    currentChannel.close();
                }
                closed = true;
            }
        } catch (IOException e) {
            throw new JupiException.StorageException("Failed to close WalManager", e);
        } finally {
            writeLock.unlock();
        }
    }
}
