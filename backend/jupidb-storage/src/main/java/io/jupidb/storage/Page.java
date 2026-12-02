package io.jupidb.storage;

import io.jupidb.core.JupiException;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.zip.CRC32C;

/**
 * Fixed-size database page backed by an explicit byte array.
 *
 * Common 32-byte Page Header Layout (Big-Endian):
 *   [0..3]   int magic          (0x4A504745 = "JPGE")
 *   [4..7]   int pageId
 *   [8]      byte pageType
 *   [9]      byte flags
 *   [10..11] short slotCount
 *   [12..15] int freeSpaceOffset (initialized to pageSize on slotted pages)
 *   [16..23] long pageLsn
 *   [24..27] int nextPageId      (-1 if none)
 *   [28..31] int checksum        (CRC32C over [0..27] + [32..pageSize-1])
 */
public final class Page {
    public static final int HEADER_SIZE = 32;
    public static final int PAGE_MAGIC = 0x4A504745; // "JPGE"

    private static final int OFF_MAGIC = 0;
    private static final int OFF_PAGE_ID = 4;
    private static final int OFF_PAGE_TYPE = 8;
    private static final int OFF_FLAGS = 9;
    private static final int OFF_SLOT_COUNT = 10;
    private static final int OFF_FREE_SPACE = 12;
    private static final int OFF_PAGE_LSN = 16;
    private static final int OFF_NEXT_PAGE = 24;
    private static final int OFF_CHECKSUM = 28;

    private final byte[] data;
    private final ReentrantReadWriteLock latch = new ReentrantReadWriteLock();

    public Page(int pageSize) {
        this.data = new byte[pageSize];
    }

    public Page(byte[] existing) {
        this.data = existing;
    }

    public void initHeader(int pageId, PageType type) {
        Arrays.fill(data, (byte) 0);
        ByteBuffer buf = buffer();
        buf.putInt(OFF_MAGIC, PAGE_MAGIC);
        buf.putInt(OFF_PAGE_ID, pageId);
        buf.put(OFF_PAGE_TYPE, type.code());
        buf.put(OFF_FLAGS, (byte) 0);
        buf.putShort(OFF_SLOT_COUNT, (short) 0);
        buf.putInt(OFF_FREE_SPACE, data.length);
        buf.putLong(OFF_PAGE_LSN, 0L);
        buf.putInt(OFF_NEXT_PAGE, -1);
        updateChecksum();
    }

    public ByteBuffer buffer() {
        return ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN);
    }

    public byte[] rawBytes() {
        return data;
    }

    public int pageSize() {
        return data.length;
    }

    public int magic() {
        return buffer().getInt(OFF_MAGIC);
    }

    public int pageId() {
        return buffer().getInt(OFF_PAGE_ID);
    }

    public PageType pageType() {
        return PageType.fromCode(data[OFF_PAGE_TYPE]);
    }

    public void setPageType(PageType type) {
        data[OFF_PAGE_TYPE] = type.code();
    }

    public byte flags() {
        return data[OFF_FLAGS];
    }

    public void setFlags(byte flags) {
        data[OFF_FLAGS] = flags;
    }

    public int slotCount() {
        return Short.toUnsignedInt(buffer().getShort(OFF_SLOT_COUNT));
    }

    public void setSlotCount(int count) {
        buffer().putShort(OFF_SLOT_COUNT, (short) count);
    }

    public int freeSpaceOffset() {
        return buffer().getInt(OFF_FREE_SPACE);
    }

    public void setFreeSpaceOffset(int offset) {
        buffer().putInt(OFF_FREE_SPACE, offset);
    }

    public long pageLsn() {
        return buffer().getLong(OFF_PAGE_LSN);
    }

    public void setPageLsn(long lsn) {
        buffer().putLong(OFF_PAGE_LSN, lsn);
    }

    public int nextPageId() {
        return buffer().getInt(OFF_NEXT_PAGE);
    }

    public void setNextPageId(int nextPageId) {
        buffer().putInt(OFF_NEXT_PAGE, nextPageId);
    }

    public int storedChecksum() {
        return buffer().getInt(OFF_CHECKSUM);
    }

    public int computeChecksum() {
        CRC32C crc = new CRC32C();
        crc.update(data, 0, OFF_CHECKSUM);
        crc.update(data, HEADER_SIZE, data.length - HEADER_SIZE);
        return (int) crc.getValue();
    }

    public void updateChecksum() {
        buffer().putInt(OFF_CHECKSUM, computeChecksum());
    }

    public void verifyIntegrity(int expectedPageId) {
        if (magic() != PAGE_MAGIC) {
            throw new JupiException.CorruptionException(
                    "Invalid page magic on page " + expectedPageId + ": 0x" + Integer.toHexString(magic()));
        }
        if (pageId() != expectedPageId) {
            throw new JupiException.CorruptionException(
                    "Page ID mismatch: expected " + expectedPageId + ", found " + pageId());
        }
        int expectedCrc = computeChecksum();
        int actualCrc = storedChecksum();
        if (expectedCrc != actualCrc) {
            throw new JupiException.CorruptionException(
                    "Checksum mismatch on page " + expectedPageId
                            + ": expected 0x" + Integer.toHexString(expectedCrc)
                            + ", found 0x" + Integer.toHexString(actualCrc));
        }
    }

    public void readLock() {
        latch.readLock().lock();
    }

    public void readUnlock() {
        latch.readLock().unlock();
    }

    public void writeLock() {
        latch.writeLock().lock();
    }

    public void writeUnlock() {
        latch.writeLock().unlock();
    }
}
