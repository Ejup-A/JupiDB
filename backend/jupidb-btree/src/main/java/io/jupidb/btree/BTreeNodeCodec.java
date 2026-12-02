package io.jupidb.btree;

import io.jupidb.core.JupiException;
import io.jupidb.core.RecordId;
import io.jupidb.storage.Page;
import io.jupidb.storage.PageType;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Serializes and deserializes B+ tree leaf and internal nodes onto fixed-size Pages.
 *
 * Node Header (bytes 32..47, 16 bytes after Page.HEADER_SIZE):
 *   [32..35] int parentPageId        (-1 if root)
 *   [36..39] int prevLeafPageId      (-1 if leftmost or internal)
 *   [40..43] int rightmostChildPageId (-1 if leaf)
 *   [44..47] int level               (0 = leaf, >=1 = internal)
 *
 * Leaf Entry layout:
 *   [2 bytes unsigned short keyLen][keyLen bytes key][8 bytes packed RecordId]
 *
 * Internal Entry layout (N entries + 1 rightmostChild in header):
 *   [4 bytes int leftChildPageId][2 bytes unsigned short keyLen][keyLen bytes key][8 bytes packed RecordId]
 */
public final class BTreeNodeCodec {
    public static final int NODE_HEADER_SIZE = 16;
    public static final int PAYLOAD_OFFSET = Page.HEADER_SIZE + NODE_HEADER_SIZE;

    private static final int OFF_PARENT = Page.HEADER_SIZE;
    private static final int OFF_PREV_LEAF = Page.HEADER_SIZE + 4;
    private static final int OFF_RIGHTMOST_CHILD = Page.HEADER_SIZE + 8;
    private static final int OFF_LEVEL = Page.HEADER_SIZE + 12;

    private BTreeNodeCodec() {}

    public static final class LeafNode {
        public final int pageId;
        public int parentPageId;
        public int prevLeafPageId;
        public int nextLeafPageId;
        public final List<BTreeKey> entries;

        public LeafNode(int pageId, int parentPageId, int prevLeafPageId, int nextLeafPageId, List<BTreeKey> entries) {
            this.pageId = pageId;
            this.parentPageId = parentPageId;
            this.prevLeafPageId = prevLeafPageId;
            this.nextLeafPageId = nextLeafPageId;
            this.entries = entries;
        }

        public int serializedBytes() {
            int sum = 0;
            for (BTreeKey k : entries) {
                sum += 2 + k.keyBytes().length + 8;
            }
            return sum;
        }
    }

    public static final class InternalNode {
        public final int pageId;
        public int parentPageId;
        public int level;
        public final List<BTreeKey> keys;
        public final List<Integer> children; // size == keys.size() + 1

        public InternalNode(int pageId, int parentPageId, int level, List<BTreeKey> keys, List<Integer> children) {
            this.pageId = pageId;
            this.parentPageId = parentPageId;
            this.level = level;
            this.keys = keys;
            this.children = children;
        }

        public int serializedBytes() {
            int sum = 0;
            for (BTreeKey k : keys) {
                sum += 4 + 2 + k.keyBytes().length + 8;
            }
            return sum;
        }
    }

    public static void initLeafPage(Page page, int pageId, int parentPageId) {
        page.initHeader(pageId, PageType.BTREE_LEAF);
        ByteBuffer buf = page.buffer();
        buf.putInt(OFF_PARENT, parentPageId);
        buf.putInt(OFF_PREV_LEAF, -1);
        buf.putInt(OFF_RIGHTMOST_CHILD, -1);
        buf.putInt(OFF_LEVEL, 0);
        page.setNextPageId(-1);
        page.setSlotCount(0);
        page.setFreeSpaceOffset(PAYLOAD_OFFSET);
        page.updateChecksum();
    }

    public static void initInternalPage(Page page, int pageId, int parentPageId, int level) {
        page.initHeader(pageId, PageType.BTREE_INTERNAL);
        ByteBuffer buf = page.buffer();
        buf.putInt(OFF_PARENT, parentPageId);
        buf.putInt(OFF_PREV_LEAF, -1);
        buf.putInt(OFF_RIGHTMOST_CHILD, -1);
        buf.putInt(OFF_LEVEL, level);
        page.setNextPageId(-1);
        page.setSlotCount(0);
        page.setFreeSpaceOffset(PAYLOAD_OFFSET);
        page.updateChecksum();
    }

    public static LeafNode readLeaf(Page page) {
        if (page.pageType() != PageType.BTREE_LEAF) {
            throw new JupiException.CorruptionException("Expected BTREE_LEAF at page " + page.pageId());
        }
        ByteBuffer buf = page.buffer();
        int count = page.slotCount();
        int parent = buf.getInt(OFF_PARENT);
        int prev = buf.getInt(OFF_PREV_LEAF);
        int next = page.nextPageId();

        List<BTreeKey> entries = new ArrayList<>(count);
        buf.position(PAYLOAD_OFFSET);
        for (int i = 0; i < count; i++) {
            int keyLen = Short.toUnsignedInt(buf.getShort());
            byte[] keyBytes = new byte[keyLen];
            buf.get(keyBytes);
            RecordId rid = RecordId.fromPackedLong(buf.getLong());
            entries.add(new BTreeKey(keyBytes, rid));
        }
        return new LeafNode(page.pageId(), parent, prev, next, entries);
    }

    public static void writeLeaf(Page page, LeafNode node) {
        int needed = node.serializedBytes();
        int capacity = page.pageSize() - PAYLOAD_OFFSET;
        if (needed > capacity) {
            throw new JupiException.StorageException(
                    "Leaf node payload " + needed + " exceeds page capacity " + capacity);
        }
        ByteBuffer buf = page.buffer();
        page.setPageType(PageType.BTREE_LEAF);
        page.setSlotCount(node.entries.size());
        page.setNextPageId(node.nextLeafPageId);
        page.setFreeSpaceOffset(PAYLOAD_OFFSET + needed);
        buf.putInt(OFF_PARENT, node.parentPageId);
        buf.putInt(OFF_PREV_LEAF, node.prevLeafPageId);
        buf.putInt(OFF_RIGHTMOST_CHILD, -1);
        buf.putInt(OFF_LEVEL, 0);

        buf.position(PAYLOAD_OFFSET);
        for (BTreeKey entry : node.entries) {
            byte[] kb = entry.keyBytes();
            buf.putShort((short) kb.length);
            buf.put(kb);
            buf.putLong(entry.rid().toPackedLong());
        }
        page.updateChecksum();
    }

    public static InternalNode readInternal(Page page) {
        if (page.pageType() != PageType.BTREE_INTERNAL) {
            throw new JupiException.CorruptionException("Expected BTREE_INTERNAL at page " + page.pageId());
        }
        ByteBuffer buf = page.buffer();
        int count = page.slotCount();
        int parent = buf.getInt(OFF_PARENT);
        int rightmost = buf.getInt(OFF_RIGHTMOST_CHILD);
        int level = buf.getInt(OFF_LEVEL);

        List<BTreeKey> keys = new ArrayList<>(count);
        List<Integer> children = new ArrayList<>(count + 1);
        buf.position(PAYLOAD_OFFSET);
        for (int i = 0; i < count; i++) {
            int childPage = buf.getInt();
            int keyLen = Short.toUnsignedInt(buf.getShort());
            byte[] keyBytes = new byte[keyLen];
            buf.get(keyBytes);
            RecordId rid = RecordId.fromPackedLong(buf.getLong());
            children.add(childPage);
            keys.add(new BTreeKey(keyBytes, rid));
        }
        children.add(rightmost);
        return new InternalNode(page.pageId(), parent, level, keys, children);
    }

    public static void writeInternal(Page page, InternalNode node) {
        if (node.children.size() != node.keys.size() + 1) {
            throw new IllegalStateException("InternalNode children.size() must equal keys.size() + 1");
        }
        int needed = node.serializedBytes();
        int capacity = page.pageSize() - PAYLOAD_OFFSET;
        if (needed > capacity) {
            throw new JupiException.StorageException(
                    "Internal node payload " + needed + " exceeds page capacity " + capacity);
        }
        ByteBuffer buf = page.buffer();
        page.setPageType(PageType.BTREE_INTERNAL);
        page.setSlotCount(node.keys.size());
        page.setNextPageId(-1);
        page.setFreeSpaceOffset(PAYLOAD_OFFSET + needed);
        buf.putInt(OFF_PARENT, node.parentPageId);
        buf.putInt(OFF_PREV_LEAF, -1);
        buf.putInt(OFF_RIGHTMOST_CHILD, node.children.getLast());
        buf.putInt(OFF_LEVEL, node.level);

        buf.position(PAYLOAD_OFFSET);
        for (int i = 0; i < node.keys.size(); i++) {
            BTreeKey entry = node.keys.get(i);
            byte[] kb = entry.keyBytes();
            buf.putInt(node.children.get(i));
            buf.putShort((short) kb.length);
            buf.put(kb);
            buf.putLong(entry.rid().toPackedLong());
        }
        page.updateChecksum();
    }

    public static int readParentPageId(Page page) {
        return page.buffer().getInt(OFF_PARENT);
    }

    public static void writeParentPageId(Page page, int parentPageId) {
        page.buffer().putInt(OFF_PARENT, parentPageId);
        page.updateChecksum();
    }
}
