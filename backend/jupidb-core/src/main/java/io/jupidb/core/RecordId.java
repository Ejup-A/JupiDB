package io.jupidb.core;

/**
 * Physical Record Identifier (RID) locating a tuple inside a slotted heap page.
 */
public record RecordId(int pageId, int slotIndex) implements Comparable<RecordId> {
    public static final RecordId INVALID = new RecordId(-1, -1);

    public boolean isValid() {
        return pageId >= 0 && slotIndex >= 0;
    }

    @Override
    public int compareTo(RecordId other) {
        int cmp = Integer.compare(this.pageId, other.pageId);
        return cmp != 0 ? cmp : Integer.compare(this.slotIndex, other.slotIndex);
    }

    public long toPackedLong() {
        return (((long) pageId) << 32) | (slotIndex & 0xFFFFFFFFL);
    }

    public static RecordId fromPackedLong(long packed) {
        return new RecordId((int) (packed >>> 32), (int) packed);
    }
}
