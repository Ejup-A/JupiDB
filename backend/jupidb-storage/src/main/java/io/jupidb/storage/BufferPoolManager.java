package io.jupidb.storage;

import io.jupidb.core.JupiException;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Thread-safe Buffer Pool Manager implementing Clock page replacement,
 * explicit pin counting, dirty tracking, and WAL-before-data enforcement.
 */
public final class BufferPoolManager implements AutoCloseable {
    private static final class Frame {
        int pageId = -1;
        Page page;
        int pinCount = 0;
        boolean dirty = false;
        boolean referenced = false;
    }

    public record BufferPoolStats(
            int capacity,
            int usedFrames,
            int pinnedFrames,
            int dirtyFrames,
            long hits,
            long misses,
            long evictions,
            long flushes,
            int totalDiskPages
    ) {
        public double hitRatio() {
            long total = hits + misses;
            return total == 0 ? 1.0 : (double) hits / total;
        }
    }

    public record PageInspection(
            int pageId,
            PageType pageType,
            int slotCount,
            int freeSpaceOffset,
            long pageLsn,
            int nextPageId,
            int checksum,
            boolean checksumValid,
            boolean inBufferPool,
            boolean dirty,
            int pinCount,
            byte[] headerAndPreviewBytes
    ) {}

    private final DiskManager diskManager;
    private final Frame[] frames;
    private final Map<Integer, Integer> pageTable = new HashMap<>();
    private final ReentrantLock poolLock = new ReentrantLock();
    private volatile WalFlushCallback walFlushCallback = WalFlushCallback.NO_OP;
    private int clockHand = 0;

    private final AtomicLong hits = new AtomicLong();
    private final AtomicLong misses = new AtomicLong();
    private final AtomicLong evictions = new AtomicLong();
    private final AtomicLong flushes = new AtomicLong();

    public BufferPoolManager(DiskManager diskManager, int poolCapacityPages) {
        if (poolCapacityPages < 4) {
            throw new IllegalArgumentException("Buffer pool capacity must be >= 4");
        }
        this.diskManager = diskManager;
        this.frames = new Frame[poolCapacityPages];
        for (int i = 0; i < poolCapacityPages; i++) {
            frames[i] = new Frame();
        }
    }

    public void setWalFlushCallback(WalFlushCallback callback) {
        this.walFlushCallback = callback == null ? WalFlushCallback.NO_OP : callback;
    }

    public DiskManager diskManager() {
        return diskManager;
    }

    public int pageSize() {
        return diskManager.pageSize();
    }

    public Page fetchPage(int pageId) {
        poolLock.lock();
        try {
            Integer existingFrame = pageTable.get(pageId);
            if (existingFrame != null) {
                Frame f = frames[existingFrame];
                f.pinCount++;
                f.referenced = true;
                hits.incrementAndGet();
                return f.page;
            }
            misses.incrementAndGet();
            int frameIdx = acquireVictimFrame();
            Frame f = frames[frameIdx];
            Page loaded = diskManager.readPage(pageId);
            f.pageId = pageId;
            f.page = loaded;
            f.pinCount = 1;
            f.dirty = false;
            f.referenced = true;
            pageTable.put(pageId, frameIdx);
            return loaded;
        } finally {
            poolLock.unlock();
        }
    }

    /**
     * Allocates a new page (reusing the on-disk free-list when non-empty) and pins it in the pool.
     */
    public Page newPage(PageType type) {
        poolLock.lock();
        try {
            int allocatedId = allocateOrPopFreePageAndUpdateHeader();
            int frameIdx = acquireVictimFrame();
            Frame f = frames[frameIdx];
            Page page = new Page(diskManager.pageSize());
            page.initHeader(allocatedId, type);
            f.pageId = allocatedId;
            f.page = page;
            f.pinCount = 1;
            f.dirty = true;
            f.referenced = true;
            pageTable.put(allocatedId, frameIdx);
            return page;
        } finally {
            poolLock.unlock();
        }
    }

    public void unpinPage(int pageId, boolean isDirty) {
        poolLock.lock();
        try {
            Integer frameIdx = pageTable.get(pageId);
            if (frameIdx == null) {
                return;
            }
            Frame f = frames[frameIdx];
            if (isDirty) {
                f.dirty = true;
                f.page.updateChecksum();
            }
            if (f.pinCount > 0) {
                f.pinCount--;
            }
        } finally {
            poolLock.unlock();
        }
    }

    public void markDirty(int pageId) {
        poolLock.lock();
        try {
            Integer frameIdx = pageTable.get(pageId);
            if (frameIdx != null) {
                frames[frameIdx].dirty = true;
                frames[frameIdx].page.updateChecksum();
            }
        } finally {
            poolLock.unlock();
        }
    }

    /**
     * Pushes a page onto the on-disk free-list (caller must ensure page is unreferenced).
     */
    public void freePage(int pageId) {
        if (pageId == 0) {
            throw new JupiException.StorageException("Cannot free file header page 0");
        }
        Page header = fetchPage(0);
        try {
            int oldHead = FileHeaderPage.freeListHead(header);
            Page target = fetchPage(pageId);
            try {
                target.initHeader(pageId, PageType.FREE);
                target.setNextPageId(oldHead);
                target.updateChecksum();
            } finally {
                unpinPage(pageId, true);
            }
            FileHeaderPage.setFreeListHead(header, pageId);
        } finally {
            unpinPage(0, true);
        }
    }

    public void flushPage(int pageId) {
        poolLock.lock();
        try {
            Integer frameIdx = pageTable.get(pageId);
            if (frameIdx == null) {
                return;
            }
            Frame f = frames[frameIdx];
            if (f.dirty) {
                flushFrame(f);
            }
        } finally {
            poolLock.unlock();
        }
    }

    public void flushAllPages() {
        poolLock.lock();
        try {
            for (Frame f : frames) {
                if (f.pageId >= 0 && f.dirty) {
                    flushFrame(f);
                }
            }
            diskManager.sync();
        } finally {
            poolLock.unlock();
        }
    }

    public BufferPoolStats stats() {
        poolLock.lock();
        try {
            int used = 0;
            int pinned = 0;
            int dirty = 0;
            for (Frame f : frames) {
                if (f.pageId >= 0) {
                    used++;
                    if (f.pinCount > 0) pinned++;
                    if (f.dirty) dirty++;
                }
            }
            return new BufferPoolStats(
                    frames.length,
                    used,
                    pinned,
                    dirty,
                    hits.get(),
                    misses.get(),
                    evictions.get(),
                    flushes.get(),
                    diskManager.totalPages()
            );
        } finally {
            poolLock.unlock();
        }
    }

    public PageInspection inspectPage(int pageId) {
        boolean inPool;
        boolean dirty = false;
        int pinCount = 0;
        Page page;
        poolLock.lock();
        try {
            Integer idx = pageTable.get(pageId);
            inPool = idx != null;
            if (inPool) {
                Frame f = frames[idx];
                dirty = f.dirty;
                pinCount = f.pinCount;
                page = new Page(f.page.rawBytes().clone());
            } else {
                page = diskManager.readPage(pageId);
            }
        } finally {
            poolLock.unlock();
        }
        int previewLen = Math.min(256, page.pageSize());
        byte[] preview = new byte[previewLen];
        System.arraycopy(page.rawBytes(), 0, preview, 0, previewLen);
        boolean crcOk = page.computeChecksum() == page.storedChecksum();
        return new PageInspection(
                page.pageId(),
                page.pageType(),
                page.slotCount(),
                page.freeSpaceOffset(),
                page.pageLsn(),
                page.nextPageId(),
                page.storedChecksum(),
                crcOk,
                inPool,
                dirty,
                pinCount,
                preview
        );
    }

    public List<Integer> cachedPageIds() {
        poolLock.lock();
        try {
            return new ArrayList<>(pageTable.keySet());
        } finally {
            poolLock.unlock();
        }
    }

    private int allocateOrPopFreePageAndUpdateHeader() {
        Page header = fetchPage(0);
        try {
            int freeHead = FileHeaderPage.freeListHead(header);
            if (freeHead > 0) {
                Page freePage = fetchPage(freeHead);
                int nextFree;
                try {
                    nextFree = freePage.nextPageId();
                } finally {
                    unpinPage(freeHead, false);
                }
                FileHeaderPage.setFreeListHead(header, nextFree);
                return freeHead;
            }
            int newId = diskManager.allocatePageId();
            FileHeaderPage.setTotalPages(header, diskManager.totalPages());
            return newId;
        } finally {
            unpinPage(0, true);
        }
    }

    private int acquireVictimFrame() {
        // First look for an empty slot
        for (int i = 0; i < frames.length; i++) {
            if (frames[i].pageId < 0) {
                return i;
            }
        }

        // Clock eviction sweep (at most 2 full sweeps)
        int maxSteps = frames.length * 2;
        for (int step = 0; step < maxSteps; step++) {
            Frame f = frames[clockHand];
            int candidate = clockHand;
            clockHand = (clockHand + 1) % frames.length;
            if (f.pinCount > 0) {
                continue;
            }
            if (f.referenced) {
                f.referenced = false;
                continue;
            }
            if (f.dirty) {
                flushFrame(f);
            }
            pageTable.remove(f.pageId);
            evictions.incrementAndGet();
            f.pageId = -1;
            f.page = null;
            f.dirty = false;
            f.referenced = false;
            return candidate;
        }
        throw new JupiException.StorageException(
                "Buffer pool exhausted: all " + frames.length + " frames are pinned");
    }

    private void flushFrame(Frame f) {
        long lsn = f.page.pageLsn();
        if (lsn > 0) {
            walFlushCallback.ensureFlushed(lsn);
        }
        diskManager.writePage(f.page);
        f.dirty = false;
        flushes.incrementAndGet();
    }

    @Override
    public void close() {
        flushAllPages();
        diskManager.close();
    }
}
