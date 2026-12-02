package io.jupidb.query;

import io.jupidb.btree.BPlusTree;
import io.jupidb.catalog.IndexMetadata;
import io.jupidb.catalog.SystemCatalog;
import io.jupidb.catalog.TableMetadata;
import io.jupidb.core.*;
import io.jupidb.storage.*;
import io.jupidb.tx.Transaction;
import io.jupidb.tx.TransactionManager;

import java.util.*;

/**
 * Physical heap and index access layer for relational tables.
 * Coordinates SlottedPage storage, B+ tree index maintenance, constraint checking,
 * and WAL logging of every data page mutation.
 */
public final class TableHeapAccess {
    private final BufferPoolManager bpm;
    private final TransactionManager txMgr;
    private final SystemCatalog catalog;

    public TableHeapAccess(BufferPoolManager bpm, TransactionManager txMgr, SystemCatalog catalog) {
        this.bpm = bpm;
        this.txMgr = txMgr;
        this.catalog = catalog;
    }

    public BufferPoolManager bufferPool() {
        return bpm;
    }

    public SystemCatalog catalog() {
        return catalog;
    }

    public RecordId insertRow(Transaction tx, TableMetadata table, Tuple tuple) {
        RecordSchema schema = table.schema();
        byte[] encoded = RecordCodec.encode(schema, tuple);

        // Enforce unique / primary key constraints and prepare index keys BEFORE mutating heap
        List<Map.Entry<IndexMetadata, byte[]>> indexKeys = new ArrayList<>();
        for (IndexMetadata idx : table.indexes().values()) {
            byte[] keyBytes = encodeIndexKey(schema, idx, tuple);
            if (idx.unique()) {
                BPlusTree tree = openTree(tx, table, idx);
                if (!tree.search(keyBytes).isEmpty()) {
                    throw new JupiException.ConstraintViolationException(
                            "Duplicate value violates unique constraint on index '" + idx.name() + "'");
                }
            }
            indexKeys.add(Map.entry(idx, keyBytes));
        }

        // Insert into lastHeapPageId, or allocate a new linked TABLE_HEAP page if full
        int targetPageId = table.lastHeapPageId();
        Page page = bpm.fetchPage(targetPageId);
        int slot;
        try {
            byte[] before = page.rawBytes().clone();
            SlottedPage sp = new SlottedPage(page);
            slot = sp.insertTuple(encoded);
            if (slot >= 0) {
                page.updateChecksum();
                txMgr.logPageWrite(tx, page, 0, before, page.rawBytes().clone());
                bpm.unpinPage(targetPageId, true);
            } else {
                bpm.unpinPage(targetPageId, false);
                Page newHeap = bpm.newPage(PageType.TABLE_HEAP);
                int newPageId = newHeap.pageId();
                try {
                    byte[] zeroBefore = new byte[bpm.pageSize()];
                    SlottedPage.initialize(newHeap, newPageId);
                    SlottedPage newSp = new SlottedPage(newHeap);
                    slot = newSp.insertTuple(encoded);
                    if (slot < 0) {
                        throw new JupiException.StorageException("Record exceeds single page capacity");
                    }
                    newHeap.updateChecksum();
                    txMgr.logPageWrite(tx, newHeap, 0, zeroBefore, newHeap.rawBytes().clone());
                } finally {
                    bpm.unpinPage(newPageId, true);
                }

                // Link old lastHeapPageId -> newPageId
                Page prevLast = bpm.fetchPage(targetPageId);
                try {
                    byte[] prevBefore = prevLast.rawBytes().clone();
                    prevLast.setNextPageId(newPageId);
                    prevLast.updateChecksum();
                    txMgr.logPageWrite(tx, prevLast, 0, prevBefore, prevLast.rawBytes().clone());
                } finally {
                    bpm.unpinPage(targetPageId, true);
                }
                targetPageId = newPageId;
                TableMetadata updatedMeta = table.withHeapRange(table.firstHeapPageId(), newPageId);
                catalog.putTable(tx, updatedMeta);
                table = updatedMeta;
            }
        } catch (RuntimeException e) {
            throw e;
        }

        RecordId rid = new RecordId(targetPageId, slot);
        for (var entry : indexKeys) {
            IndexMetadata idx = entry.getKey();
            BPlusTree tree = openTree(tx, table, idx);
            byte[] keyBytes = entry.getValue();
            tree.insert(keyBytes, rid);
            tx.addRollbackCallback(() -> tree.delete(keyBytes, rid));
        }

        catalog.updateRowCountQuietly(tx, table.name(), 1);
        return rid;
    }

    public boolean deleteRow(Transaction tx, TableMetadata table, RecordId rid, Tuple oldTuple) {
        Page page = bpm.fetchPage(rid.pageId());
        boolean deleted = false;
        try {
            byte[] before = page.rawBytes().clone();
            SlottedPage sp = new SlottedPage(page);
            deleted = sp.deleteTuple(rid.slotIndex());
            if (deleted) {
                page.updateChecksum();
                txMgr.logPageWrite(tx, page, 0, before, page.rawBytes().clone());
            }
        } finally {
            bpm.unpinPage(rid.pageId(), deleted);
        }

        if (deleted) {
            for (IndexMetadata idx : table.indexes().values()) {
                byte[] keyBytes = encodeIndexKey(table.schema(), idx, oldTuple);
                BPlusTree tree = openTree(tx, table, idx);
                tree.delete(keyBytes, rid);
                tx.addRollbackCallback(() -> tree.insert(keyBytes, rid));
            }
            catalog.updateRowCountQuietly(tx, table.name(), -1);
        }
        return deleted;
    }

    public RecordId updateRow(Transaction tx, TableMetadata table, RecordId oldRid, Tuple oldTuple, Tuple newTuple) {
        byte[] encoded = RecordCodec.encode(table.schema(), newTuple);

        // Validate unique indexes first
        for (IndexMetadata idx : table.indexes().values()) {
            if (!idx.unique()) continue;
            byte[] oldKey = encodeIndexKey(table.schema(), idx, oldTuple);
            byte[] newKey = encodeIndexKey(table.schema(), idx, newTuple);
            if (KeyCodec.compareUnsigned(oldKey, newKey) != 0) {
                BPlusTree tree = openTree(tx, table, idx);
                if (!tree.search(newKey).isEmpty()) {
                    throw new JupiException.ConstraintViolationException(
                            "Duplicate value violates unique constraint on index '" + idx.name() + "'");
                }
            }
        }

        // Try in-page update; if it doesn't fit, delete + re-insert at new RID
        boolean updatedInPlace = false;
        Page page = bpm.fetchPage(oldRid.pageId());
        try {
            byte[] before = page.rawBytes().clone();
            SlottedPage sp = new SlottedPage(page);
            updatedInPlace = sp.tryUpdateTuple(oldRid.slotIndex(), encoded);
            if (updatedInPlace) {
                page.updateChecksum();
                txMgr.logPageWrite(tx, page, 0, before, page.rawBytes().clone());
            }
        } finally {
            bpm.unpinPage(oldRid.pageId(), updatedInPlace);
        }

        if (updatedInPlace) {
            for (IndexMetadata idx : table.indexes().values()) {
                byte[] oldKey = encodeIndexKey(table.schema(), idx, oldTuple);
                byte[] newKey = encodeIndexKey(table.schema(), idx, newTuple);
                if (KeyCodec.compareUnsigned(oldKey, newKey) != 0) {
                    BPlusTree tree = openTree(tx, table, idx);
                    tree.update(oldKey, oldRid, newKey, oldRid);
                    tx.addRollbackCallback(() -> tree.update(newKey, oldRid, oldKey, oldRid));
                }
            }
            return oldRid;
        } else {
            deleteRow(tx, table, oldRid, oldTuple);
            return insertRow(tx, catalog.requireTable(table.name()), newTuple);
        }
    }

    public List<Tuple> scanAll(TableMetadata table) {
        List<Tuple> tuples = new ArrayList<>();
        int pageId = table.firstHeapPageId();
        Set<Integer> visited = new HashSet<>();
        while (pageId >= 0) {
            if (!visited.add(pageId)) {
                throw new JupiException.CorruptionException("Cycle in table heap pages for " + table.name());
            }
            Page page = bpm.fetchPage(pageId);
            int nextId;
            try {
                SlottedPage sp = new SlottedPage(page);
                int slots = sp.slotCount();
                for (int s = 0; s < slots; s++) {
                    byte[] raw = sp.getTuple(s);
                    if (raw != null) {
                        tuples.add(RecordCodec.decode(table.schema(), raw, new RecordId(pageId, s)));
                    }
                }
                nextId = page.nextPageId();
            } finally {
                bpm.unpinPage(pageId, false);
            }
            pageId = nextId;
        }
        return tuples;
    }

    public Tuple fetchByRid(TableMetadata table, RecordId rid) {
        Page page = bpm.fetchPage(rid.pageId());
        try {
            SlottedPage sp = new SlottedPage(page);
            byte[] raw = sp.getTuple(rid.slotIndex());
            if (raw == null) {
                return null;
            }
            return RecordCodec.decode(table.schema(), raw, rid);
        } finally {
            bpm.unpinPage(rid.pageId(), false);
        }
    }

    public BPlusTree openTree(Transaction tx, TableMetadata table, IndexMetadata idx) {
        return BPlusTree.open(bpm, idx.rootPageId(),
                newRoot -> catalog.updateIndexRootPage(tx, table.name(), idx.name(), newRoot),
                idx.unique());
    }

    public BPlusTree createAndPopulateIndex(Transaction tx, TableMetadata table, String indexName,
                                            List<String> colNames, boolean unique, boolean primaryKey) {
        int[] rootHolder = {-1};
        BPlusTree tree = BPlusTree.create(bpm, root -> rootHolder[0] = root, unique);
        List<Tuple> existing = scanAll(table);
        for (Tuple t : existing) {
            byte[] keyBytes = encodeIndexKey(table.schema(), colNames, t);
            tree.insert(keyBytes, t.recordId());
        }
        return BPlusTree.open(bpm, tree.rootPageId(),
                newRoot -> catalog.updateIndexRootPage(tx, table.name(), indexName, newRoot),
                unique);
    }

    public static byte[] encodeIndexKey(RecordSchema schema, IndexMetadata idx, Tuple tuple) {
        return encodeIndexKey(schema, idx.columnNames(), tuple);
    }

    public static byte[] encodeIndexKey(RecordSchema schema, List<String> colNames, Tuple tuple) {
        List<DataType> types = new ArrayList<>(colNames.size());
        List<Value> values = new ArrayList<>(colNames.size());
        for (String colName : colNames) {
            int colIdx = schema.indexOf(colName);
            if (colIdx < 0) {
                throw new JupiException.SemanticException("Unknown index column: " + colName);
            }
            types.add(schema.column(colIdx).type());
            values.add(tuple.get(colIdx));
        }
        return KeyCodec.encodeComposite(types, values);
    }
}
