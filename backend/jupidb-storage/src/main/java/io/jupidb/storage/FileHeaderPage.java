package io.jupidb.storage;

import io.jupidb.core.JupiException;

import java.nio.ByteBuffer;

/**
 * Page 0 metadata header for a JupiDB database file.
 * Payload starts at byte 32:
 *   [32..35] int fileMagic ("JPDB" = 0x4A504442)
 *   [36..39] int formatVersion (1)
 *   [40..43] int pageSize
 *   [44..47] int totalPages
 *   [48..51] int freeListHeadPageId
 *   [52..55] int catalogRootPageId
 *   [56..63] long lastCheckpointLsn
 *   [64..71] long createdAtEpochMs
 */
public final class FileHeaderPage {
    public static final int FILE_MAGIC = 0x4A504442; // "JPDB"
    public static final int FORMAT_VERSION = 1;

    private static final int OFF_FILE_MAGIC = Page.HEADER_SIZE;
    private static final int OFF_VERSION = Page.HEADER_SIZE + 4;
    private static final int OFF_PAGE_SIZE = Page.HEADER_SIZE + 8;
    private static final int OFF_TOTAL_PAGES = Page.HEADER_SIZE + 12;
    private static final int OFF_FREE_HEAD = Page.HEADER_SIZE + 16;
    private static final int OFF_CATALOG_ROOT = Page.HEADER_SIZE + 20;
    private static final int OFF_CHECKPOINT_LSN = Page.HEADER_SIZE + 24;
    private static final int OFF_CREATED_AT = Page.HEADER_SIZE + 32;

    private FileHeaderPage() {}

    public static void initialize(Page page, int pageSize, long createdAtEpochMs) {
        page.initHeader(0, PageType.FILE_HEADER);
        ByteBuffer buf = page.buffer();
        buf.putInt(OFF_FILE_MAGIC, FILE_MAGIC);
        buf.putInt(OFF_VERSION, FORMAT_VERSION);
        buf.putInt(OFF_PAGE_SIZE, pageSize);
        buf.putInt(OFF_TOTAL_PAGES, 1);
        buf.putInt(OFF_FREE_HEAD, -1);
        buf.putInt(OFF_CATALOG_ROOT, -1);
        buf.putLong(OFF_CHECKPOINT_LSN, 0L);
        buf.putLong(OFF_CREATED_AT, createdAtEpochMs);
        page.updateChecksum();
    }

    public static void validate(Page page, int expectedPageSize) {
        page.verifyIntegrity(0);
        if (page.pageType() != PageType.FILE_HEADER) {
            throw new JupiException.CorruptionException("Page 0 is not a FILE_HEADER page");
        }
        ByteBuffer buf = page.buffer();
        int magic = buf.getInt(OFF_FILE_MAGIC);
        if (magic != FILE_MAGIC) {
            throw new JupiException.CorruptionException("Invalid JupiDB file magic: 0x" + Integer.toHexString(magic));
        }
        int version = buf.getInt(OFF_VERSION);
        if (version != FORMAT_VERSION) {
            throw new JupiException.StorageException(
                    "Incompatible JupiDB storage format version " + version + " (expected " + FORMAT_VERSION + ")");
        }
        int diskPageSize = buf.getInt(OFF_PAGE_SIZE);
        if (diskPageSize != expectedPageSize) {
            throw new JupiException.StorageException(
                    "Configured pageSize " + expectedPageSize + " does not match file pageSize " + diskPageSize);
        }
    }

    public static int totalPages(Page page) {
        return page.buffer().getInt(OFF_TOTAL_PAGES);
    }

    public static void setTotalPages(Page page, int totalPages) {
        page.buffer().putInt(OFF_TOTAL_PAGES, totalPages);
    }

    public static int freeListHead(Page page) {
        return page.buffer().getInt(OFF_FREE_HEAD);
    }

    public static void setFreeListHead(Page page, int headPageId) {
        page.buffer().putInt(OFF_FREE_HEAD, headPageId);
    }

    public static int catalogRootPageId(Page page) {
        return page.buffer().getInt(OFF_CATALOG_ROOT);
    }

    public static void setCatalogRootPageId(Page page, int rootPageId) {
        page.buffer().putInt(OFF_CATALOG_ROOT, rootPageId);
    }

    public static long lastCheckpointLsn(Page page) {
        return page.buffer().getLong(OFF_CHECKPOINT_LSN);
    }

    public static void setLastCheckpointLsn(Page page, long lsn) {
        page.buffer().putLong(OFF_CHECKPOINT_LSN, lsn);
    }

    public static long createdAtEpochMs(Page page) {
        return page.buffer().getLong(OFF_CREATED_AT);
    }
}
