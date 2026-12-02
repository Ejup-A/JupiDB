package io.jupidb.storage;

import io.jupidb.core.JupiException;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.locks.ReentrantLock;

/**
 * File-backed fixed-size page storage manager.
 * Owns the .jdb database file, validates headers and page checksums on read,
 * and manages page allocation/deallocation via an on-disk free-list.
 */
public final class DiskManager implements AutoCloseable {
    private final Path dbFile;
    private final int pageSize;
    private final FileChannel channel;
    private final ReentrantLock ioLock = new ReentrantLock();
    private volatile int totalPages;
    private volatile boolean closed = false;

    public DiskManager(Path dbFile, int pageSize) {
        this.dbFile = dbFile;
        this.pageSize = pageSize;
        try {
            if (dbFile.getParent() != null) {
                Files.createDirectories(dbFile.getParent());
            }
            boolean isNew = !Files.exists(dbFile) || Files.size(dbFile) == 0;
            this.channel = FileChannel.open(dbFile,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.READ,
                    StandardOpenOption.WRITE);

            if (isNew) {
                Page header = new Page(pageSize);
                FileHeaderPage.initialize(header, pageSize, System.currentTimeMillis());
                writeRawPage(0, header.rawBytes());
                channel.force(true);
                this.totalPages = 1;
            } else {
                long fileBytes = Files.size(dbFile);
                if (fileBytes % pageSize != 0) {
                    throw new JupiException.CorruptionException(
                            "Database file size " + fileBytes + " is not a multiple of pageSize " + pageSize);
                }
                Page header = new Page(pageSize);
                readRawPage(0, header.rawBytes());
                FileHeaderPage.validate(header, pageSize);
                this.totalPages = FileHeaderPage.totalPages(header);
                if (this.totalPages * (long) pageSize > fileBytes) {
                    throw new JupiException.CorruptionException(
                            "Truncated database file: header reports " + this.totalPages + " pages");
                }
            }
        } catch (IOException e) {
            throw new JupiException.StorageException("Failed to open database file: " + dbFile, e);
        }
    }

    public int pageSize() {
        return pageSize;
    }

    public Path dbFile() {
        return dbFile;
    }

    public int totalPages() {
        return totalPages;
    }

    public long fileSizeBytes() {
        ioLock.lock();
        try {
            return channel.size();
        } catch (IOException e) {
            throw new JupiException.StorageException("Failed to read file size", e);
        } finally {
            ioLock.unlock();
        }
    }

    public Page readPage(int pageId) {
        ensureOpen();
        if (pageId < 0 || pageId >= totalPages) {
            throw new JupiException.StorageException("Page ID out of bounds: " + pageId + " (total=" + totalPages + ")");
        }
        Page page = new Page(pageSize);
        ioLock.lock();
        try {
            readRawPage(pageId, page.rawBytes());
        } catch (IOException e) {
            throw new JupiException.StorageException("Failed to read page " + pageId, e);
        } finally {
            ioLock.unlock();
        }
        page.verifyIntegrity(pageId);
        return page;
    }

    public void writePage(Page page) {
        ensureOpen();
        int pageId = page.pageId();
        if (pageId < 0) {
            throw new JupiException.StorageException("Invalid negative pageId: " + pageId);
        }
        page.updateChecksum();
        ioLock.lock();
        try {
            writeRawPage(pageId, page.rawBytes());
            if (pageId >= totalPages) {
                totalPages = pageId + 1;
            }
        } catch (IOException e) {
            throw new JupiException.StorageException("Failed to write page " + pageId, e);
        } finally {
            ioLock.unlock();
        }
    }

    /**
     * Allocates a new page ID, extending the file if no free pages are available.
     * Caller should initialize and flush via BufferPoolManager.
     */
    public int allocatePageId() {
        ensureOpen();
        ioLock.lock();
        try {
            int allocated = totalPages;
            totalPages = allocated + 1;
            // Extend file physically with zeroed page placeholder so bounds stay valid
            byte[] zero = new byte[pageSize];
            writeRawPage(allocated, zero);
            return allocated;
        } catch (IOException e) {
            throw new JupiException.StorageException("Failed to allocate page", e);
        } finally {
            ioLock.unlock();
        }
    }

    public void sync() {
        ensureOpen();
        ioLock.lock();
        try {
            channel.force(true);
        } catch (IOException e) {
            throw new JupiException.StorageException("Failed to fsync database file", e);
        } finally {
            ioLock.unlock();
        }
    }

    private void readRawPage(int pageId, byte[] dest) throws IOException {
        long offset = (long) pageId * pageSize;
        ByteBuffer buf = ByteBuffer.wrap(dest);
        while (buf.hasRemaining()) {
            int read = channel.read(buf, offset + buf.position());
            if (read < 0) {
                throw new JupiException.CorruptionException("Unexpected EOF reading page " + pageId);
            }
        }
    }

    private void writeRawPage(int pageId, byte[] src) throws IOException {
        long offset = (long) pageId * pageSize;
        ByteBuffer buf = ByteBuffer.wrap(src);
        while (buf.hasRemaining()) {
            channel.write(buf, offset + buf.position());
        }
    }

    private void ensureOpen() {
        if (closed) {
            throw new JupiException.StorageException("DiskManager is closed");
        }
    }

    @Override
    public void close() {
        ioLock.lock();
        try {
            if (!closed) {
                channel.force(true);
                channel.close();
                closed = true;
            }
        } catch (IOException e) {
            throw new JupiException.StorageException("Failed to close DiskManager", e);
        } finally {
            ioLock.unlock();
        }
    }
}
