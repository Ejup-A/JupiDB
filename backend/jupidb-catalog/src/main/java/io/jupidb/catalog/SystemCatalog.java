package io.jupidb.catalog;

import io.jupidb.core.*;
import io.jupidb.storage.BufferPoolManager;
import io.jupidb.storage.FileHeaderPage;
import io.jupidb.storage.Page;
import io.jupidb.storage.PageType;
import io.jupidb.tx.Transaction;
import io.jupidb.tx.TransactionManager;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Persistent transactional system catalog stored directly inside JupiDB pages
 * starting at FileHeaderPage.catalogRootPageId.
 * Supports multi-page catalog payloads, transactional DDL rollback, and restart recovery.
 */
public final class SystemCatalog {
    private static final int CATALOG_MAGIC = 0x4A434154; // "JCAT"
    private static final int CATALOG_FORMAT_VERSION = 1;
    private static final int CHUNK_HEADER_OFFSET = Page.HEADER_SIZE;
    private static final int CHUNK_DATA_OFFSET = Page.HEADER_SIZE + 4; // [32..35] int chunkLength

    private final BufferPoolManager bpm;
    private final TransactionManager txMgr;
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
    private final Map<String, TableMetadata> tables = new LinkedHashMap<>();

    public SystemCatalog(BufferPoolManager bpm, TransactionManager txMgr) {
        this.bpm = bpm;
        this.txMgr = txMgr;
        loadFromDisk();
    }

    public void loadFromDisk() {
        lock.writeLock().lock();
        try {
            tables.clear();
            int rootPageId;
            Page header = bpm.fetchPage(0);
            try {
                rootPageId = FileHeaderPage.catalogRootPageId(header);
            } finally {
                bpm.unpinPage(0, false);
            }
            if (rootPageId < 0) {
                return;
            }
            byte[] payload = readCatalogBytes(rootPageId);
            if (payload.length == 0) {
                return;
            }
            decodeCatalog(payload);
        } finally {
            lock.writeLock().unlock();
        }
    }

    public List<TableMetadata> listTables() {
        lock.readLock().lock();
        try {
            return List.copyOf(tables.values());
        } finally {
            lock.readLock().unlock();
        }
    }

    public Optional<TableMetadata> findTable(String tableName) {
        if (tableName == null) return Optional.empty();
        lock.readLock().lock();
        try {
            return Optional.ofNullable(tables.get(tableName.toLowerCase(Locale.ROOT)));
        } finally {
            lock.readLock().unlock();
        }
    }

    public TableMetadata requireTable(String tableName) {
        return findTable(tableName).orElseThrow(() ->
                new JupiException.SemanticException("Table does not exist: " + tableName));
    }

    public Optional<IndexMetadata> findIndex(String indexName) {
        if (indexName == null) return Optional.empty();
        String key = indexName.toLowerCase(Locale.ROOT);
        lock.readLock().lock();
        try {
            for (TableMetadata t : tables.values()) {
                IndexMetadata idx = t.indexes().get(key);
                if (idx != null) return Optional.of(idx);
            }
            return Optional.empty();
        } finally {
            lock.readLock().unlock();
        }
    }

    public void putTable(Transaction tx, TableMetadata table) {
        lock.writeLock().lock();
        try {
            String key = table.name().toLowerCase(Locale.ROOT);
            TableMetadata previous = tables.put(key, table);
            if (tx != null) {
                tx.addRollbackCallback(() -> {
                    lock.writeLock().lock();
                    try {
                        if (previous == null) {
                            tables.remove(key);
                        } else {
                            tables.put(key, previous);
                        }
                    } finally {
                        lock.writeLock().unlock();
                    }
                });
            }
            persist(tx);
        } finally {
            lock.writeLock().unlock();
        }
    }

    public TableMetadata removeTable(Transaction tx, String tableName) {
        lock.writeLock().lock();
        try {
            String key = tableName.toLowerCase(Locale.ROOT);
            TableMetadata removed = tables.remove(key);
            if (removed == null) {
                throw new JupiException.SemanticException("Table does not exist: " + tableName);
            }
            if (tx != null) {
                tx.addRollbackCallback(() -> {
                    lock.writeLock().lock();
                    try {
                        tables.put(key, removed);
                    } finally {
                        lock.writeLock().unlock();
                    }
                });
            }
            persist(tx);
            return removed;
        } finally {
            lock.writeLock().unlock();
        }
    }

    public void updateRowCountQuietly(Transaction tx, String tableName, long delta) {
        lock.writeLock().lock();
        try {
            String key = tableName.toLowerCase(Locale.ROOT);
            TableMetadata cur = tables.get(key);
            if (cur == null) return;
            TableMetadata updated = cur.withRowCount(cur.rowCount() + delta);
            tables.put(key, updated);
            if (tx != null) {
                tx.addRollbackCallback(() -> {
                    lock.writeLock().lock();
                    try {
                        tables.put(key, cur);
                    } finally {
                        lock.writeLock().unlock();
                    }
                });
            }
            persist(tx);
        } finally {
            lock.writeLock().unlock();
        }
    }

    public void updateIndexRootPage(Transaction tx, String tableName, String indexName, int newRootPageId) {
        lock.writeLock().lock();
        try {
            String tKey = tableName.toLowerCase(Locale.ROOT);
            TableMetadata cur = tables.get(tKey);
            if (cur == null) return;
            String iKey = indexName.toLowerCase(Locale.ROOT);
            IndexMetadata idx = cur.indexes().get(iKey);
            if (idx == null || idx.rootPageId() == newRootPageId) return;

            Map<String, IndexMetadata> copy = new LinkedHashMap<>(cur.indexes());
            copy.put(iKey, idx.withRootPageId(newRootPageId));
            // Preserve schemaVersion when only rootPageId splits
            TableMetadata updated = new TableMetadata(
                    cur.name(), cur.schema(), cur.firstHeapPageId(), cur.lastHeapPageId(),
                    copy, cur.rowCount(), cur.schemaVersion(), cur.createdAtMs());
            tables.put(tKey, updated);
            if (tx != null) {
                tx.addRollbackCallback(() -> {
                    lock.writeLock().lock();
                    try {
                        tables.put(tKey, cur);
                    } finally {
                        lock.writeLock().unlock();
                    }
                });
            }
            persist(tx);
        } finally {
            lock.writeLock().unlock();
        }
    }

    public void persist(Transaction tx) {
        byte[] payload = encodeCatalog();
        int maxChunk = bpm.pageSize() - CHUNK_DATA_OFFSET;

        Page header = bpm.fetchPage(0);
        int rootId;
        try {
            rootId = FileHeaderPage.catalogRootPageId(header);
        } finally {
            bpm.unpinPage(0, false);
        }

        if (rootId < 0) {
            Page p = bpm.newPage(PageType.TABLE_HEAP);
            rootId = p.pageId();
            bpm.unpinPage(rootId, true);

            Page hdr = bpm.fetchPage(0);
            try {
                byte[] beforeHdr = hdr.rawBytes().clone();
                FileHeaderPage.setCatalogRootPageId(hdr, rootId);
                hdr.updateChecksum();
                if (tx != null && txMgr != null) {
                    txMgr.logPageWrite(tx, hdr, 0, beforeHdr, hdr.rawBytes().clone());
                }
            } finally {
                bpm.unpinPage(0, true);
            }
        }

        int pos = 0;
        int curPageId = rootId;
        while (true) {
            int chunkLen = Math.min(maxChunk, payload.length - pos);
            Page page = bpm.fetchPage(curPageId);
            try {
                byte[] before = page.rawBytes().clone();
                int nextId = page.nextPageId();
                boolean hasMore = (pos + chunkLen) < payload.length;
                if (hasMore && nextId < 0) {
                    Page nextPage = bpm.newPage(PageType.TABLE_HEAP);
                    nextId = nextPage.pageId();
                    bpm.unpinPage(nextId, true);
                }

                page.setPageType(PageType.TABLE_HEAP);
                page.setNextPageId(hasMore ? nextId : -1);
                page.buffer().putInt(CHUNK_HEADER_OFFSET, chunkLen);
                System.arraycopy(payload, pos, page.rawBytes(), CHUNK_DATA_OFFSET, chunkLen);
                page.updateChecksum();
                if (tx != null && txMgr != null) {
                    txMgr.logPageWrite(tx, page, 0, before, page.rawBytes().clone());
                }
                pos += chunkLen;
                if (!hasMore) {
                    break;
                }
                curPageId = nextId;
            } finally {
                bpm.unpinPage(curPageId, true);
            }
        }
    }

    private byte[] readCatalogBytes(int rootPageId) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int curId = rootPageId;
        Set<Integer> visited = new HashSet<>();
        while (curId >= 0) {
            if (!visited.add(curId)) {
                throw new JupiException.CorruptionException("Cycle detected in catalog page chain");
            }
            Page page = bpm.fetchPage(curId);
            try {
                int len = page.buffer().getInt(CHUNK_HEADER_OFFSET);
                int maxChunk = bpm.pageSize() - CHUNK_DATA_OFFSET;
                if (len < 0 || len > maxChunk) {
                    throw new JupiException.CorruptionException("Invalid catalog chunk length: " + len);
                }
                out.write(page.rawBytes(), CHUNK_DATA_OFFSET, len);
                curId = page.nextPageId();
            } finally {
                bpm.unpinPage(page.pageId(), false);
            }
        }
        return out.toByteArray();
    }

    private byte[] encodeCatalog() {
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(baos);
            out.writeInt(CATALOG_MAGIC);
            out.writeInt(CATALOG_FORMAT_VERSION);
            out.writeInt(tables.size());
            for (TableMetadata table : tables.values()) {
                writeString(out, table.name());
                out.writeInt(table.firstHeapPageId());
                out.writeInt(table.lastHeapPageId());
                out.writeLong(table.rowCount());
                out.writeInt(table.schemaVersion());
                out.writeLong(table.createdAtMs());

                List<ColumnDefinition> cols = table.schema().columns();
                out.writeInt(cols.size());
                for (ColumnDefinition col : cols) {
                    writeString(out, col.name());
                    out.writeInt(col.type().typeId());
                    out.writeBoolean(col.nullable());
                    out.writeBoolean(col.primaryKey());
                    out.writeBoolean(col.unique());
                    writeDefaultValue(out, col.defaultValue());
                }

                out.writeInt(table.indexes().size());
                for (IndexMetadata idx : table.indexes().values()) {
                    writeString(out, idx.name());
                    writeString(out, idx.tableName());
                    out.writeBoolean(idx.unique());
                    out.writeBoolean(idx.primaryKey());
                    out.writeInt(idx.rootPageId());
                    out.writeInt(idx.columnNames().size());
                    for (String cn : idx.columnNames()) {
                        writeString(out, cn);
                    }
                }
            }
            out.flush();
            return baos.toByteArray();
        } catch (IOException e) {
            throw new JupiException.StorageException("Failed to encode catalog", e);
        }
    }

    private void decodeCatalog(byte[] payload) {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload))) {
            int magic = in.readInt();
            if (magic != CATALOG_MAGIC) {
                throw new JupiException.CorruptionException("Invalid catalog magic: 0x" + Integer.toHexString(magic));
            }
            int version = in.readInt();
            if (version != CATALOG_FORMAT_VERSION) {
                throw new JupiException.StorageException("Unsupported catalog version: " + version);
            }
            int tableCount = in.readInt();
            for (int t = 0; t < tableCount; t++) {
                String name = readString(in);
                int firstHeap = in.readInt();
                int lastHeap = in.readInt();
                long rowCount = in.readLong();
                int schemaVersion = in.readInt();
                long createdAt = in.readLong();

                int colCount = in.readInt();
                List<ColumnDefinition> cols = new ArrayList<>(colCount);
                for (int c = 0; c < colCount; c++) {
                    String colName = readString(in);
                    DataType type = DataType.fromTypeId(in.readInt());
                    boolean nullable = in.readBoolean();
                    boolean pk = in.readBoolean();
                    boolean unique = in.readBoolean();
                    Value def = readDefaultValue(in);
                    cols.add(new ColumnDefinition(colName, type, nullable, pk, unique, def));
                }

                int idxCount = in.readInt();
                Map<String, IndexMetadata> idxMap = new LinkedHashMap<>();
                for (int i = 0; i < idxCount; i++) {
                    String idxName = readString(in);
                    String tblName = readString(in);
                    boolean unique = in.readBoolean();
                    boolean pk = in.readBoolean();
                    int rootPage = in.readInt();
                    int keyColCount = in.readInt();
                    List<String> keyCols = new ArrayList<>(keyColCount);
                    for (int k = 0; k < keyColCount; k++) {
                        keyCols.add(readString(in));
                    }
                    idxMap.put(idxName.toLowerCase(Locale.ROOT),
                            new IndexMetadata(idxName, tblName, keyCols, unique, pk, rootPage));
                }

                TableMetadata tm = new TableMetadata(
                        name, new RecordSchema(cols), firstHeap, lastHeap, idxMap, rowCount, schemaVersion, createdAt);
                tables.put(name.toLowerCase(Locale.ROOT), tm);
            }
        } catch (IOException e) {
            throw new JupiException.CorruptionException("Failed to decode catalog: " + e.getMessage());
        }
    }

    private static void writeString(DataOutputStream out, String s) throws IOException {
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    private static String readString(DataInputStream in) throws IOException {
        int len = in.readInt();
        if (len < 0 || len > 1_000_000) throw new IOException("Invalid string length: " + len);
        byte[] bytes = in.readNBytes(len);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static void writeDefaultValue(DataOutputStream out, Value val) throws IOException {
        if (val == null || val.isNull()) {
            out.writeByte(DataType.NULL.typeId());
            return;
        }
        out.writeByte(val.type().typeId());
        switch (val) {
            case Value.IntValue v -> out.writeInt(v.value());
            case Value.BigIntValue v -> out.writeLong(v.value());
            case Value.DoubleValue v -> out.writeDouble(v.value());
            case Value.BooleanValue v -> out.writeBoolean(v.value());
            case Value.VarcharValue v -> writeString(out, v.value());
            case Value.VarBinaryValue v -> {
                byte[] b = v.value();
                out.writeInt(b.length);
                out.write(b);
            }
            case Value.TimestampValue v -> out.writeLong(v.epochMillis());
            case Value.NullValue ignored -> {}
        }
    }

    private static Value readDefaultValue(DataInputStream in) throws IOException {
        DataType type = DataType.fromTypeId(Byte.toUnsignedInt(in.readByte()));
        return switch (type) {
            case NULL -> Value.NullValue.INSTANCE;
            case INT -> new Value.IntValue(in.readInt());
            case BIGINT -> new Value.BigIntValue(in.readLong());
            case DOUBLE -> new Value.DoubleValue(in.readDouble());
            case BOOLEAN -> new Value.BooleanValue(in.readBoolean());
            case VARCHAR -> new Value.VarcharValue(readString(in));
            case VARBINARY -> {
                int len = in.readInt();
                yield new Value.VarBinaryValue(in.readNBytes(len));
            }
            case TIMESTAMP -> new Value.TimestampValue(in.readLong());
        };
    }
}
