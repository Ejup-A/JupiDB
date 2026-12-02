package io.jupidb.btree;

import java.util.List;

/**
 * Structural inspection snapshot of a persistent B+ tree read directly from pages.
 */
public record BTreeStructureSnapshot(
        int rootPageId,
        int height,
        long totalEntries,
        int leafPages,
        int internalPages,
        boolean truncated,
        List<NodeSnapshot> nodes
) {
    public record NodeSnapshot(
            int pageId,
            String nodeType,
            int level,
            int parentPageId,
            int prevLeafPageId,
            int nextLeafPageId,
            int keyCount,
            List<String> keys,
            List<Integer> childPageIds,
            int fillBytes,
            int capacityBytes
    ) {}
}
