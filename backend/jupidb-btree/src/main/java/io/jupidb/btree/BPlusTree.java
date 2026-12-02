package io.jupidb.btree;

import io.jupidb.core.DataType;
import io.jupidb.core.JupiException;
import io.jupidb.core.KeyCodec;
import io.jupidb.core.RecordId;
import io.jupidb.core.Value;
import io.jupidb.storage.BufferPoolManager;
import io.jupidb.storage.Page;
import io.jupidb.storage.PageType;

import java.util.*;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.stream.Collectors;

/**
 * Persistent page-backed B+ tree supporting primary (unique) and secondary (non-unique) indexes,
 * leaf/internal splits, sibling redistribution, merging, root contraction, and ordered range scans.
 */
public final class BPlusTree {
    @FunctionalInterface
    public interface RootPageUpdater {
        void onRootChanged(int newRootPageId);
    }

    public record Entry(byte[] keyBytes, RecordId rid) {}

    private final BufferPoolManager bpm;
    private final RootPageUpdater rootUpdater;
    private final boolean unique;
    private final int maxPayloadBytes;
    private final int minPayloadBytes;
    private final ReentrantReadWriteLock rwLock = new ReentrantReadWriteLock();
    private volatile int rootPageId;

    private BPlusTree(BufferPoolManager bpm, int rootPageId, RootPageUpdater rootUpdater,
                      boolean unique, int maxPayloadBytes) {
        this.bpm = Objects.requireNonNull(bpm);
        this.rootPageId = rootPageId;
        this.rootUpdater = rootUpdater == null ? id -> {} : rootUpdater;
        this.unique = unique;
        int pageCapacity = bpm.pageSize() - BTreeNodeCodec.PAYLOAD_OFFSET;
        this.maxPayloadBytes = Math.min(maxPayloadBytes, pageCapacity);
        if (this.maxPayloadBytes < 64) {
            throw new IllegalArgumentException("maxPayloadBytes must be >= 64");
        }
        this.minPayloadBytes = this.maxPayloadBytes / 2;
    }

    public static BPlusTree create(BufferPoolManager bpm, RootPageUpdater rootUpdater, boolean unique) {
        return create(bpm, rootUpdater, unique, bpm.pageSize() - BTreeNodeCodec.PAYLOAD_OFFSET);
    }

    public static BPlusTree create(BufferPoolManager bpm, RootPageUpdater rootUpdater,
                                   boolean unique, int maxPayloadBytes) {
        Page rootPage = bpm.newPage(PageType.BTREE_LEAF);
        int rootId = rootPage.pageId();
        try {
            BTreeNodeCodec.initLeafPage(rootPage, rootId, -1);
        } finally {
            bpm.unpinPage(rootId, true);
        }
        if (rootUpdater != null) {
            rootUpdater.onRootChanged(rootId);
        }
        return new BPlusTree(bpm, rootId, rootUpdater, unique, maxPayloadBytes);
    }

    public static BPlusTree open(BufferPoolManager bpm, int rootPageId, RootPageUpdater rootUpdater, boolean unique) {
        return open(bpm, rootPageId, rootUpdater, unique, bpm.pageSize() - BTreeNodeCodec.PAYLOAD_OFFSET);
    }

    public static BPlusTree open(BufferPoolManager bpm, int rootPageId, RootPageUpdater rootUpdater,
                                 boolean unique, int maxPayloadBytes) {
        return new BPlusTree(bpm, rootPageId, rootUpdater, unique, maxPayloadBytes);
    }

    public int rootPageId() {
        return rootPageId;
    }

    public boolean isUnique() {
        return unique;
    }

    public Optional<RecordId> searchFirst(byte[] keyBytes) {
        List<RecordId> all = search(keyBytes);
        return all.isEmpty() ? Optional.empty() : Optional.of(all.getFirst());
    }

    public List<RecordId> search(byte[] keyBytes) {
        rwLock.readLock().lock();
        try {
            int leafId = findLeafPage(BTreeKey.lowerBound(keyBytes));
            List<RecordId> matches = new ArrayList<>();
            int curId = leafId;
            while (curId >= 0) {
                Page page = bpm.fetchPage(curId);
                int nextId;
                boolean done = false;
                try {
                    BTreeNodeCodec.LeafNode leaf = BTreeNodeCodec.readLeaf(page);
                    nextId = leaf.nextLeafPageId;
                    int idx = lowerBoundIndex(leaf.entries, BTreeKey.lowerBound(keyBytes));
                    for (int i = idx; i < leaf.entries.size(); i++) {
                        BTreeKey entry = leaf.entries.get(i);
                        int cmp = entry.compareKeyOnly(keyBytes);
                        if (cmp == 0) {
                            matches.add(entry.rid());
                        } else if (cmp > 0) {
                            done = true;
                            break;
                        }
                    }
                } finally {
                    bpm.unpinPage(curId, false);
                }
                if (done) break;
                curId = nextId;
            }
            return matches;
        } finally {
            rwLock.readLock().unlock();
        }
    }

    public List<Entry> rangeScan(byte[] lowKey, boolean lowInclusive, byte[] highKey, boolean highInclusive) {
        rwLock.readLock().lock();
        try {
            int startLeafId = (lowKey == null)
                    ? findLeftmostLeafPage()
                    : findLeafPage(lowInclusive ? BTreeKey.lowerBound(lowKey) : BTreeKey.upperBound(lowKey));
            List<Entry> results = new ArrayList<>();
            int curId = startLeafId;
            while (curId >= 0) {
                Page page = bpm.fetchPage(curId);
                int nextId;
                boolean stop = false;
                try {
                    BTreeNodeCodec.LeafNode leaf = BTreeNodeCodec.readLeaf(page);
                    nextId = leaf.nextLeafPageId;
                    for (BTreeKey k : leaf.entries) {
                        if (lowKey != null) {
                            int cmpLow = k.compareKeyOnly(lowKey);
                            if (cmpLow < 0 || (!lowInclusive && cmpLow == 0)) {
                                continue;
                            }
                        }
                        if (highKey != null) {
                            int cmpHigh = k.compareKeyOnly(highKey);
                            if (cmpHigh > 0 || (!highInclusive && cmpHigh == 0)) {
                                stop = true;
                                break;
                            }
                        }
                        results.add(new Entry(k.keyBytes(), k.rid()));
                    }
                } finally {
                    bpm.unpinPage(curId, false);
                }
                if (stop) break;
                curId = nextId;
            }
            return results;
        } finally {
            rwLock.readLock().unlock();
        }
    }

    public List<Entry> scanAll() {
        return rangeScan(null, true, null, true);
    }

    public void insert(byte[] keyBytes, RecordId rid) {
        Objects.requireNonNull(keyBytes);
        Objects.requireNonNull(rid);
        rwLock.writeLock().lock();
        try {
            if (unique && containsKeyOnly(keyBytes)) {
                throw new JupiException.ConstraintViolationException("Duplicate key violates unique index constraint");
            }

            BTreeKey newEntry = new BTreeKey(keyBytes, rid);
            int leafId = findLeafPage(newEntry);
            Page leafPage = bpm.fetchPage(leafId);
            boolean dirty = false;
            try {
                BTreeNodeCodec.LeafNode leaf = BTreeNodeCodec.readLeaf(leafPage);
                int pos = Collections.binarySearch(leaf.entries, newEntry);
                if (pos >= 0) {
                    return; // exact (key, rid) already present
                }
                int insIdx = -pos - 1;
                leaf.entries.add(insIdx, newEntry);
                dirty = true;

                if (leaf.serializedBytes() <= maxPayloadBytes) {
                    BTreeNodeCodec.writeLeaf(leafPage, leaf);
                    return;
                }

                // Split leaf into left (existing page) and right (new page)
                int splitIdx = computeLeafSplitIndex(leaf.entries);
                List<BTreeKey> rightEntries = new ArrayList<>(leaf.entries.subList(splitIdx, leaf.entries.size()));
                leaf.entries.subList(splitIdx, leaf.entries.size()).clear();

                Page rightPage = bpm.newPage(PageType.BTREE_LEAF);
                int rightId = rightPage.pageId();
                try {
                    BTreeNodeCodec.initLeafPage(rightPage, rightId, leaf.parentPageId);
                    int oldNextId = leaf.nextLeafPageId;
                    BTreeNodeCodec.LeafNode rightLeaf = new BTreeNodeCodec.LeafNode(
                            rightId, leaf.parentPageId, leaf.pageId, oldNextId, rightEntries);
                    leaf.nextLeafPageId = rightId;

                    BTreeNodeCodec.writeLeaf(leafPage, leaf);
                    BTreeNodeCodec.writeLeaf(rightPage, rightLeaf);

                    if (oldNextId >= 0) {
                        Page oldNextPage = bpm.fetchPage(oldNextId);
                        try {
                            BTreeNodeCodec.LeafNode oldNext = BTreeNodeCodec.readLeaf(oldNextPage);
                            oldNext.prevLeafPageId = rightId;
                            BTreeNodeCodec.writeLeaf(oldNextPage, oldNext);
                        } finally {
                            bpm.unpinPage(oldNextId, true);
                        }
                    }

                    BTreeKey promoted = rightLeaf.entries.getFirst();
                    insertIntoParent(leaf.pageId, leaf.parentPageId, promoted, rightId, 0);
                } finally {
                    bpm.unpinPage(rightId, true);
                }
            } finally {
                bpm.unpinPage(leafId, dirty);
            }
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    public boolean delete(byte[] keyBytes, RecordId rid) {
        Objects.requireNonNull(keyBytes);
        rwLock.writeLock().lock();
        try {
            if (rid == null) {
                boolean anyDeleted = false;
                while (true) {
                    List<RecordId> matches = search(keyBytes);
                    if (matches.isEmpty()) break;
                    if (deleteSingle(new BTreeKey(keyBytes, matches.getFirst()))) {
                        anyDeleted = true;
                    }
                }
                return anyDeleted;
            } else {
                return deleteSingle(new BTreeKey(keyBytes, rid));
            }
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    public void update(byte[] oldKey, RecordId oldRid, byte[] newKey, RecordId newRid) {
        rwLock.writeLock().lock();
        try {
            if (unique && KeyCodec.compareUnsigned(oldKey, newKey) != 0 && containsKeyOnly(newKey)) {
                throw new JupiException.ConstraintViolationException("Duplicate key violates unique index constraint");
            }
            delete(oldKey, oldRid);
            insert(newKey, newRid);
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    private boolean deleteSingle(BTreeKey target) {
        int leafId = findLeafPage(target);
        Page leafPage = bpm.fetchPage(leafId);
        boolean dirty = false;
        try {
            BTreeNodeCodec.LeafNode leaf = BTreeNodeCodec.readLeaf(leafPage);
            int idx = Collections.binarySearch(leaf.entries, target);
            if (idx < 0) {
                return false;
            }
            leaf.entries.remove(idx);
            dirty = true;

            if (leaf.parentPageId < 0) {
                // Root leaf can hold 0..N entries
                BTreeNodeCodec.writeLeaf(leafPage, leaf);
                return true;
            }

            if (leaf.serializedBytes() >= minPayloadBytes && !leaf.entries.isEmpty()) {
                BTreeNodeCodec.writeLeaf(leafPage, leaf);
                return true;
            }

            // Underflow on non-root leaf: write temporary state, then rebalance with parent/siblings
            BTreeNodeCodec.writeLeaf(leafPage, leaf);
        } finally {
            bpm.unpinPage(leafId, dirty);
        }

        rebalanceLeaf(leafId);
        return true;
    }

    private void rebalanceLeaf(int leafId) {
        Page leafPage = bpm.fetchPage(leafId);
        BTreeNodeCodec.LeafNode leaf;
        int parentId;
        try {
            leaf = BTreeNodeCodec.readLeaf(leafPage);
            parentId = leaf.parentPageId;
            if (parentId < 0) {
                return; // became root
            }
            if (leaf.serializedBytes() >= minPayloadBytes && !leaf.entries.isEmpty()) {
                return;
            }
        } finally {
            bpm.unpinPage(leafId, false);
        }

        Page parentPage = bpm.fetchPage(parentId);
        try {
            BTreeNodeCodec.InternalNode parent = BTreeNodeCodec.readInternal(parentPage);
            int childIdx = parent.children.indexOf(leafId);
            if (childIdx < 0) {
                throw new JupiException.CorruptionException("Leaf " + leafId + " missing from parent " + parentId);
            }

            // 1. Try redistribute from left sibling
            if (childIdx > 0) {
                int leftId = parent.children.get(childIdx - 1);
                Page leftPage = bpm.fetchPage(leftId);
                try {
                    BTreeNodeCodec.LeafNode left = BTreeNodeCodec.readLeaf(leftPage);
                    if (left.entries.size() > 1) {
                        BTreeKey borrowed = left.entries.getLast();
                        int entryCost = 2 + borrowed.keyBytes().length + 8;
                        if (left.serializedBytes() - entryCost >= minPayloadBytes
                                && leaf.serializedBytes() + entryCost <= maxPayloadBytes) {
                            left.entries.removeLast();
                            leaf.entries.addFirst(borrowed);
                            parent.keys.set(childIdx - 1, leaf.entries.getFirst());

                            BTreeNodeCodec.writeLeaf(leftPage, left);
                            Page lp = bpm.fetchPage(leafId);
                            try {
                                BTreeNodeCodec.writeLeaf(lp, leaf);
                            } finally {
                                bpm.unpinPage(leafId, true);
                            }
                            BTreeNodeCodec.writeInternal(parentPage, parent);
                            bpm.markDirty(leftId);
                            bpm.markDirty(parentId);
                            return;
                        }
                    }
                } finally {
                    bpm.unpinPage(leftId, false);
                }
            }

            // 2. Try redistribute from right sibling
            if (childIdx < parent.children.size() - 1) {
                int rightId = parent.children.get(childIdx + 1);
                Page rightPage = bpm.fetchPage(rightId);
                try {
                    BTreeNodeCodec.LeafNode right = BTreeNodeCodec.readLeaf(rightPage);
                    if (right.entries.size() > 1) {
                        BTreeKey borrowed = right.entries.getFirst();
                        int entryCost = 2 + borrowed.keyBytes().length + 8;
                        if (right.serializedBytes() - entryCost >= minPayloadBytes
                                && leaf.serializedBytes() + entryCost <= maxPayloadBytes) {
                            right.entries.removeFirst();
                            leaf.entries.addLast(borrowed);
                            parent.keys.set(childIdx, right.entries.getFirst());

                            BTreeNodeCodec.writeLeaf(rightPage, right);
                            Page lp = bpm.fetchPage(leafId);
                            try {
                                BTreeNodeCodec.writeLeaf(lp, leaf);
                            } finally {
                                bpm.unpinPage(leafId, true);
                            }
                            BTreeNodeCodec.writeInternal(parentPage, parent);
                            bpm.markDirty(rightId);
                            bpm.markDirty(parentId);
                            return;
                        }
                    }
                } finally {
                    bpm.unpinPage(rightId, false);
                }
            }

            // 3. Merge into left sibling if possible
            if (childIdx > 0) {
                int leftId = parent.children.get(childIdx - 1);
                Page leftPage = bpm.fetchPage(leftId);
                boolean merged = false;
                try {
                    BTreeNodeCodec.LeafNode left = BTreeNodeCodec.readLeaf(leftPage);
                    if (left.serializedBytes() + leaf.serializedBytes() <= maxPayloadBytes || leaf.entries.isEmpty()) {
                        left.entries.addAll(leaf.entries);
                        left.nextLeafPageId = leaf.nextLeafPageId;
                        BTreeNodeCodec.writeLeaf(leftPage, left);
                        if (leaf.nextLeafPageId >= 0) {
                            Page nextPage = bpm.fetchPage(leaf.nextLeafPageId);
                            try {
                                BTreeNodeCodec.LeafNode nextLeaf = BTreeNodeCodec.readLeaf(nextPage);
                                nextLeaf.prevLeafPageId = leftId;
                                BTreeNodeCodec.writeLeaf(nextPage, nextLeaf);
                            } finally {
                                bpm.unpinPage(leaf.nextLeafPageId, true);
                            }
                        }
                        parent.keys.remove(childIdx - 1);
                        parent.children.remove(childIdx);
                        BTreeNodeCodec.writeInternal(parentPage, parent);
                        merged = true;
                    }
                } finally {
                    bpm.unpinPage(leftId, merged);
                }
                if (merged) {
                    bpm.freePage(leafId);
                    handleInternalUnderflow(parentId);
                    return;
                }
            }

            // 4. Merge right sibling into leaf
            if (childIdx < parent.children.size() - 1) {
                int rightId = parent.children.get(childIdx + 1);
                Page rightPage = bpm.fetchPage(rightId);
                boolean merged = false;
                try {
                    BTreeNodeCodec.LeafNode right = BTreeNodeCodec.readLeaf(rightPage);
                    if (leaf.serializedBytes() + right.serializedBytes() <= maxPayloadBytes || right.entries.isEmpty()) {
                        leaf.entries.addAll(right.entries);
                        leaf.nextLeafPageId = right.nextLeafPageId;
                        Page lp = bpm.fetchPage(leafId);
                        try {
                            BTreeNodeCodec.writeLeaf(lp, leaf);
                        } finally {
                            bpm.unpinPage(leafId, true);
                        }
                        if (right.nextLeafPageId >= 0) {
                            Page nextPage = bpm.fetchPage(right.nextLeafPageId);
                            try {
                                BTreeNodeCodec.LeafNode nextLeaf = BTreeNodeCodec.readLeaf(nextPage);
                                nextLeaf.prevLeafPageId = leafId;
                                BTreeNodeCodec.writeLeaf(nextPage, nextLeaf);
                            } finally {
                                bpm.unpinPage(right.nextLeafPageId, true);
                            }
                        }
                        parent.keys.remove(childIdx);
                        parent.children.remove(childIdx + 1);
                        BTreeNodeCodec.writeInternal(parentPage, parent);
                        merged = true;
                    }
                } finally {
                    bpm.unpinPage(rightId, false);
                }
                if (merged) {
                    bpm.freePage(rightId);
                    handleInternalUnderflow(parentId);
                }
            }
        } finally {
            bpm.unpinPage(parentId, true);
        }
    }

    private void handleInternalUnderflow(int nodeId) {
        Page nodePage = bpm.fetchPage(nodeId);
        BTreeNodeCodec.InternalNode node;
        try {
            node = BTreeNodeCodec.readInternal(nodePage);
            if (node.parentPageId < 0) {
                // Root node
                if (node.keys.isEmpty()) {
                    int newRootId = node.children.getFirst();
                    Page childPage = bpm.fetchPage(newRootId);
                    try {
                        BTreeNodeCodec.writeParentPageId(childPage, -1);
                    } finally {
                        bpm.unpinPage(newRootId, true);
                    }
                    this.rootPageId = newRootId;
                    rootUpdater.onRootChanged(newRootId);
                    bpm.unpinPage(nodeId, false);
                    bpm.freePage(nodeId);
                    return;
                }
                bpm.unpinPage(nodeId, false);
                return;
            }
            if (node.serializedBytes() >= minPayloadBytes && !node.keys.isEmpty()) {
                bpm.unpinPage(nodeId, false);
                return;
            }
        } catch (RuntimeException e) {
            bpm.unpinPage(nodeId, false);
            throw e;
        }
        bpm.unpinPage(nodeId, false);

        int parentId = node.parentPageId;
        Page parentPage = bpm.fetchPage(parentId);
        try {
            BTreeNodeCodec.InternalNode parent = BTreeNodeCodec.readInternal(parentPage);
            int childIdx = parent.children.indexOf(nodeId);

            // Try borrow from left internal sibling
            if (childIdx > 0) {
                int leftId = parent.children.get(childIdx - 1);
                Page leftPage = bpm.fetchPage(leftId);
                try {
                    BTreeNodeCodec.InternalNode left = BTreeNodeCodec.readInternal(leftPage);
                    if (left.keys.size() > 1) {
                        BTreeKey pulledDown = parent.keys.get(childIdx - 1);
                        BTreeKey pushedUp = left.keys.getLast();
                        int movedChild = left.children.getLast();
                        int pulledCost = 4 + 2 + pulledDown.keyBytes().length + 8;
                        int pushedCost = 4 + 2 + pushedUp.keyBytes().length + 8;

                        if (left.serializedBytes() - pushedCost >= minPayloadBytes
                                && node.serializedBytes() + pulledCost <= maxPayloadBytes) {
                            left.keys.removeLast();
                            left.children.removeLast();
                            node.keys.addFirst(pulledDown);
                            node.children.addFirst(movedChild);
                            parent.keys.set(childIdx - 1, pushedUp);

                            updateChildParent(movedChild, nodeId);
                            BTreeNodeCodec.writeInternal(leftPage, left);
                            Page np = bpm.fetchPage(nodeId);
                            try {
                                BTreeNodeCodec.writeInternal(np, node);
                            } finally {
                                bpm.unpinPage(nodeId, true);
                            }
                            BTreeNodeCodec.writeInternal(parentPage, parent);
                            bpm.markDirty(leftId);
                            return;
                        }
                    }
                } finally {
                    bpm.unpinPage(leftId, false);
                }
            }

            // Try borrow from right internal sibling
            if (childIdx < parent.children.size() - 1) {
                int rightId = parent.children.get(childIdx + 1);
                Page rightPage = bpm.fetchPage(rightId);
                try {
                    BTreeNodeCodec.InternalNode right = BTreeNodeCodec.readInternal(rightPage);
                    if (right.keys.size() > 1) {
                        BTreeKey pulledDown = parent.keys.get(childIdx);
                        BTreeKey pushedUp = right.keys.getFirst();
                        int movedChild = right.children.getFirst();
                        int pulledCost = 4 + 2 + pulledDown.keyBytes().length + 8;
                        int pushedCost = 4 + 2 + pushedUp.keyBytes().length + 8;

                        if (right.serializedBytes() - pushedCost >= minPayloadBytes
                                && node.serializedBytes() + pulledCost <= maxPayloadBytes) {
                            right.keys.removeFirst();
                            right.children.removeFirst();
                            node.keys.addLast(pulledDown);
                            node.children.addLast(movedChild);
                            parent.keys.set(childIdx, pushedUp);

                            updateChildParent(movedChild, nodeId);
                            BTreeNodeCodec.writeInternal(rightPage, right);
                            Page np = bpm.fetchPage(nodeId);
                            try {
                                BTreeNodeCodec.writeInternal(np, node);
                            } finally {
                                bpm.unpinPage(nodeId, true);
                            }
                            BTreeNodeCodec.writeInternal(parentPage, parent);
                            bpm.markDirty(rightId);
                            return;
                        }
                    }
                } finally {
                    bpm.unpinPage(rightId, false);
                }
            }

            // Merge with left internal sibling
            if (childIdx > 0) {
                int leftId = parent.children.get(childIdx - 1);
                Page leftPage = bpm.fetchPage(leftId);
                boolean merged = false;
                try {
                    BTreeNodeCodec.InternalNode left = BTreeNodeCodec.readInternal(leftPage);
                    BTreeKey separator = parent.keys.get(childIdx - 1);
                    int sepCost = 4 + 2 + separator.keyBytes().length + 8;
                    if (left.serializedBytes() + sepCost + node.serializedBytes() <= maxPayloadBytes || node.keys.isEmpty()) {
                        left.keys.add(separator);
                        left.keys.addAll(node.keys);
                        for (int cId : node.children) {
                            updateChildParent(cId, leftId);
                        }
                        left.children.addAll(node.children);
                        BTreeNodeCodec.writeInternal(leftPage, left);

                        parent.keys.remove(childIdx - 1);
                        parent.children.remove(childIdx);
                        BTreeNodeCodec.writeInternal(parentPage, parent);
                        merged = true;
                    }
                } finally {
                    bpm.unpinPage(leftId, merged);
                }
                if (merged) {
                    bpm.freePage(nodeId);
                    handleInternalUnderflow(parentId);
                    return;
                }
            }

            // Merge right internal sibling into node
            if (childIdx < parent.children.size() - 1) {
                int rightId = parent.children.get(childIdx + 1);
                Page rightPage = bpm.fetchPage(rightId);
                boolean merged = false;
                try {
                    BTreeNodeCodec.InternalNode right = BTreeNodeCodec.readInternal(rightPage);
                    BTreeKey separator = parent.keys.get(childIdx);
                    int sepCost = 4 + 2 + separator.keyBytes().length + 8;
                    if (node.serializedBytes() + sepCost + right.serializedBytes() <= maxPayloadBytes || right.keys.isEmpty()) {
                        node.keys.add(separator);
                        node.keys.addAll(right.keys);
                        for (int cId : right.children) {
                            updateChildParent(cId, nodeId);
                        }
                        node.children.addAll(right.children);
                        Page np = bpm.fetchPage(nodeId);
                        try {
                            BTreeNodeCodec.writeInternal(np, node);
                        } finally {
                            bpm.unpinPage(nodeId, true);
                        }

                        parent.keys.remove(childIdx);
                        parent.children.remove(childIdx + 1);
                        BTreeNodeCodec.writeInternal(parentPage, parent);
                        merged = true;
                    }
                } finally {
                    bpm.unpinPage(rightId, false);
                }
                if (merged) {
                    bpm.freePage(rightId);
                    handleInternalUnderflow(parentId);
                }
            }
        } finally {
            bpm.unpinPage(parentId, true);
        }
    }

    private void insertIntoParent(int leftChildId, int parentId, BTreeKey separator, int rightChildId, int childLevel) {
        if (parentId < 0) {
            Page newRootPage = bpm.newPage(PageType.BTREE_INTERNAL);
            int newRootId = newRootPage.pageId();
            try {
                BTreeNodeCodec.initInternalPage(newRootPage, newRootId, -1, childLevel + 1);
                BTreeNodeCodec.InternalNode rootNode = new BTreeNodeCodec.InternalNode(
                        newRootId, -1, childLevel + 1,
                        new ArrayList<>(List.of(separator)),
                        new ArrayList<>(List.of(leftChildId, rightChildId)));
                BTreeNodeCodec.writeInternal(newRootPage, rootNode);
            } finally {
                bpm.unpinPage(newRootId, true);
            }
            updateChildParent(leftChildId, newRootId);
            updateChildParent(rightChildId, newRootId);
            this.rootPageId = newRootId;
            rootUpdater.onRootChanged(newRootId);
            return;
        }

        Page parentPage = bpm.fetchPage(parentId);
        try {
            BTreeNodeCodec.InternalNode parent = BTreeNodeCodec.readInternal(parentPage);
            int childIdx = parent.children.indexOf(leftChildId);
            if (childIdx < 0) {
                throw new JupiException.CorruptionException(
                        "Child " + leftChildId + " not found in parent " + parentId);
            }
            parent.keys.add(childIdx, separator);
            parent.children.add(childIdx + 1, rightChildId);

            if (parent.serializedBytes() <= maxPayloadBytes) {
                BTreeNodeCodec.writeInternal(parentPage, parent);
                return;
            }

            // Split internal node
            int mid = parent.keys.size() / 2;
            BTreeKey promoted = parent.keys.get(mid);

            List<BTreeKey> rightKeys = new ArrayList<>(parent.keys.subList(mid + 1, parent.keys.size()));
            List<Integer> rightChildren = new ArrayList<>(parent.children.subList(mid + 1, parent.children.size()));

            parent.keys.subList(mid, parent.keys.size()).clear();
            parent.children.subList(mid + 1, parent.children.size()).clear();

            Page rightPage = bpm.newPage(PageType.BTREE_INTERNAL);
            int rightId = rightPage.pageId();
            try {
                BTreeNodeCodec.initInternalPage(rightPage, rightId, parent.parentPageId, parent.level);
                BTreeNodeCodec.InternalNode rightNode = new BTreeNodeCodec.InternalNode(
                        rightId, parent.parentPageId, parent.level, rightKeys, rightChildren);
                BTreeNodeCodec.writeInternal(parentPage, parent);
                BTreeNodeCodec.writeInternal(rightPage, rightNode);

                for (int movedChild : rightChildren) {
                    updateChildParent(movedChild, rightId);
                }

                insertIntoParent(parent.pageId, parent.parentPageId, promoted, rightId, parent.level);
            } finally {
                bpm.unpinPage(rightId, true);
            }
        } finally {
            bpm.unpinPage(parentId, true);
        }
    }

    private void updateChildParent(int childPageId, int newParentId) {
        Page child = bpm.fetchPage(childPageId);
        try {
            BTreeNodeCodec.writeParentPageId(child, newParentId);
        } finally {
            bpm.unpinPage(childPageId, true);
        }
    }

    private boolean containsKeyOnly(byte[] keyBytes) {
        return !search(keyBytes).isEmpty();
    }

    private int findLeafPage(BTreeKey target) {
        int curId = rootPageId;
        while (true) {
            Page page = bpm.fetchPage(curId);
            try {
                if (page.pageType() == PageType.BTREE_LEAF) {
                    return curId;
                }
                BTreeNodeCodec.InternalNode internal = BTreeNodeCodec.readInternal(page);
                int childIdx = routeChildIndex(internal.keys, target);
                curId = internal.children.get(childIdx);
            } finally {
                bpm.unpinPage(curId, false);
            }
        }
    }

    private int findLeftmostLeafPage() {
        int curId = rootPageId;
        while (true) {
            Page page = bpm.fetchPage(curId);
            try {
                if (page.pageType() == PageType.BTREE_LEAF) {
                    return curId;
                }
                BTreeNodeCodec.InternalNode internal = BTreeNodeCodec.readInternal(page);
                curId = internal.children.getFirst();
            } finally {
                bpm.unpinPage(curId, false);
            }
        }
    }

    private int computeLeafSplitIndex(List<BTreeKey> entries) {
        int totalBytes = 0;
        for (BTreeKey k : entries) {
            totalBytes += 2 + k.keyBytes().length + 8;
        }
        int running = 0;
        for (int i = 0; i < entries.size() - 1; i++) {
            running += 2 + entries.get(i).keyBytes().length + 8;
            if (running >= totalBytes / 2 && i >= 0) {
                return Math.max(1, Math.min(entries.size() - 1, i + 1));
            }
        }
        return entries.size() / 2;
    }

    private static int routeChildIndex(List<BTreeKey> keys, BTreeKey target) {
        int lo = 0;
        int hi = keys.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (target.compareTo(keys.get(mid)) < 0) {
                hi = mid;
            } else {
                lo = mid + 1;
            }
        }
        return lo;
    }

    private static int lowerBoundIndex(List<BTreeKey> entries, BTreeKey target) {
        int lo = 0;
        int hi = entries.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (entries.get(mid).compareTo(target) < 0) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    /**
     * Verifies all B+ tree structural invariants on persistent pages:
     * - Parent pointers match children
     * - Keys within every node are strictly sorted
     * - Subtree key ranges respect separator bounds
     * - All leaves lie at identical depth
     * - Doubly-linked leaf chain matches left-to-right tree leaf order
     */
    public void verifyInvariants() {
        rwLock.readLock().lock();
        try {
            List<Integer> expectedLeafOrder = new ArrayList<>();
            int[] leafDepth = {-1};
            verifyNodeRecursive(rootPageId, -1, null, null, 0, leafDepth, expectedLeafOrder);

            // Verify forward and backward leaf sibling chain
            int cur = expectedLeafOrder.getFirst();
            int prev = -1;
            List<Integer> forwardChain = new ArrayList<>();
            while (cur >= 0) {
                int fetchedId = cur;
                forwardChain.add(fetchedId);
                Page p = bpm.fetchPage(fetchedId);
                try {
                    BTreeNodeCodec.LeafNode leaf = BTreeNodeCodec.readLeaf(p);
                    if (leaf.prevLeafPageId != prev) {
                        throw new AssertionError("Broken prevLeafPageId on leaf " + fetchedId
                                + ": expected " + prev + ", got " + leaf.prevLeafPageId);
                    }
                    prev = fetchedId;
                    cur = leaf.nextLeafPageId;
                } finally {
                    bpm.unpinPage(fetchedId, false);
                }
            }
            if (!forwardChain.equals(expectedLeafOrder)) {
                throw new AssertionError("Leaf chain " + forwardChain + " != tree leaves " + expectedLeafOrder);
            }
        } finally {
            rwLock.readLock().unlock();
        }
    }

    private void verifyNodeRecursive(int pageId, int expectedParent, BTreeKey minBound, BTreeKey maxBound,
                                     int depth, int[] expectedLeafDepth, List<Integer> leafOrder) {
        Page page = bpm.fetchPage(pageId);
        try {
            if (page.pageType() == PageType.BTREE_LEAF) {
                BTreeNodeCodec.LeafNode leaf = BTreeNodeCodec.readLeaf(page);
                if (leaf.parentPageId != expectedParent) {
                    throw new AssertionError("Leaf " + pageId + " parent mismatch: " + leaf.parentPageId + " != " + expectedParent);
                }
                if (expectedLeafDepth[0] < 0) {
                    expectedLeafDepth[0] = depth;
                } else if (expectedLeafDepth[0] != depth) {
                    throw new AssertionError("Non-uniform leaf depth at " + pageId + ": " + depth + " vs " + expectedLeafDepth[0]);
                }
                for (int i = 0; i < leaf.entries.size(); i++) {
                    BTreeKey k = leaf.entries.get(i);
                    if (i > 0 && leaf.entries.get(i - 1).compareTo(k) >= 0) {
                        throw new AssertionError("Unsorted leaf keys in page " + pageId);
                    }
                    if (minBound != null && k.compareTo(minBound) < 0) {
                        throw new AssertionError("Leaf key below minBound in page " + pageId);
                    }
                    if (maxBound != null && k.compareTo(maxBound) >= 0) {
                        throw new AssertionError("Leaf key >= maxBound in page " + pageId);
                    }
                }
                leafOrder.add(pageId);
            } else if (page.pageType() == PageType.BTREE_INTERNAL) {
                BTreeNodeCodec.InternalNode internal = BTreeNodeCodec.readInternal(page);
                if (internal.parentPageId != expectedParent) {
                    throw new AssertionError("Internal " + pageId + " parent mismatch");
                }
                if (internal.keys.isEmpty()) {
                    throw new AssertionError("Empty internal node at page " + pageId);
                }
                for (int i = 0; i < internal.keys.size(); i++) {
                    if (i > 0 && internal.keys.get(i - 1).compareTo(internal.keys.get(i)) >= 0) {
                        throw new AssertionError("Unsorted internal keys in page " + pageId);
                    }
                }
                for (int i = 0; i < internal.children.size(); i++) {
                    BTreeKey childMin = (i == 0) ? minBound : internal.keys.get(i - 1);
                    BTreeKey childMax = (i == internal.keys.size()) ? maxBound : internal.keys.get(i);
                    verifyNodeRecursive(internal.children.get(i), pageId, childMin, childMax,
                            depth + 1, expectedLeafDepth, leafOrder);
                }
            } else {
                throw new AssertionError("Unexpected page type " + page.pageType() + " in B+ tree");
            }
        } finally {
            bpm.unpinPage(pageId, false);
        }
    }

    /**
     * Captures real on-disk B+ tree structure via BFS traversal for Index Explorer diagnostics.
     */
    public BTreeStructureSnapshot snapshot(int maxNodes, List<DataType> keyTypes) {
        rwLock.readLock().lock();
        try {
            List<BTreeStructureSnapshot.NodeSnapshot> nodes = new ArrayList<>();
            Queue<int[]> queue = new ArrayDeque<>(); // [pageId, level]
            queue.add(new int[]{rootPageId, 0});
            int maxLevel = 0;
            long totalEntries = 0;
            int leafPages = 0;
            int internalPages = 0;
            boolean truncated = false;

            while (!queue.isEmpty()) {
                int[] item = queue.poll();
                int pid = item[0];
                int depth = item[1];
                if (nodes.size() >= maxNodes) {
                    truncated = true;
                    break;
                }
                Page page = bpm.fetchPage(pid);
                try {
                    maxLevel = Math.max(maxLevel, depth);
                    if (page.pageType() == PageType.BTREE_LEAF) {
                        leafPages++;
                        BTreeNodeCodec.LeafNode leaf = BTreeNodeCodec.readLeaf(page);
                        totalEntries += leaf.entries.size();
                        List<String> keyLabels = leaf.entries.stream()
                                .limit(24)
                                .map(k -> formatKey(keyTypes, k.keyBytes()))
                                .collect(Collectors.toList());
                        nodes.add(new BTreeStructureSnapshot.NodeSnapshot(
                                pid, "LEAF", depth, leaf.parentPageId,
                                leaf.prevLeafPageId, leaf.nextLeafPageId,
                                leaf.entries.size(), keyLabels, List.of(),
                                leaf.serializedBytes(), maxPayloadBytes
                        ));
                    } else {
                        internalPages++;
                        BTreeNodeCodec.InternalNode internal = BTreeNodeCodec.readInternal(page);
                        List<String> keyLabels = internal.keys.stream()
                                .limit(24)
                                .map(k -> formatKey(keyTypes, k.keyBytes()))
                                .collect(Collectors.toList());
                        nodes.add(new BTreeStructureSnapshot.NodeSnapshot(
                                pid, "INTERNAL", depth, internal.parentPageId,
                                -1, -1,
                                internal.keys.size(), keyLabels, List.copyOf(internal.children),
                                internal.serializedBytes(), maxPayloadBytes
                        ));
                        for (int cId : internal.children) {
                            queue.add(new int[]{cId, depth + 1});
                        }
                    }
                } finally {
                    bpm.unpinPage(pid, false);
                }
            }
            return new BTreeStructureSnapshot(
                    rootPageId, maxLevel + 1, totalEntries, leafPages, internalPages, truncated, nodes);
        } finally {
            rwLock.readLock().unlock();
        }
    }

    private static String formatKey(List<DataType> keyTypes, byte[] keyBytes) {
        if (keyTypes == null || keyTypes.isEmpty()) {
            return HexFormat.of().formatHex(keyBytes);
        }
        try {
            List<Value> decoded = KeyCodec.decodeComposite(keyTypes, keyBytes);
            if (decoded.size() == 1) {
                return decoded.getFirst().displayString();
            }
            return "(" + decoded.stream().map(Value::displayString).collect(Collectors.joining(", ")) + ")";
        } catch (Exception e) {
            return HexFormat.of().formatHex(keyBytes);
        }
    }
}
