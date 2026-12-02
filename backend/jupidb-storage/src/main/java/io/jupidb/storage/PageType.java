package io.jupidb.storage;

/**
 * Discriminator for fixed-size JupiDB on-disk pages.
 */
public enum PageType {
    FREE(0),
    FILE_HEADER(1),
    TABLE_HEAP(2),
    BTREE_INTERNAL(3),
    BTREE_LEAF(4),
    OVERFLOW(5);

    private final byte code;

    PageType(int code) {
        this.code = (byte) code;
    }

    public byte code() {
        return code;
    }

    public static PageType fromCode(byte code) {
        for (PageType t : values()) {
            if (t.code == code) {
                return t;
            }
        }
        throw new IllegalArgumentException("Unknown PageType code: " + code);
    }
}
