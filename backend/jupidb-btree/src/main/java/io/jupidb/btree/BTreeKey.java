package io.jupidb.btree;

import io.jupidb.core.KeyCodec;
import io.jupidb.core.RecordId;

import java.util.Arrays;
import java.util.Objects;

/**
 * Composite B+ tree key pairing encoded column bytes with a physical RecordId tie-breaker.
 * Every (keyBytes, rid) pair has a strict total order even for non-unique secondary indexes.
 */
public record BTreeKey(byte[] keyBytes, RecordId rid) implements Comparable<BTreeKey> {
    public BTreeKey {
        Objects.requireNonNull(keyBytes, "keyBytes cannot be null");
        Objects.requireNonNull(rid, "rid cannot be null");
        keyBytes = keyBytes.clone();
    }

    @Override
    public byte[] keyBytes() {
        return keyBytes.clone();
    }

    public int compareKeyOnly(byte[] otherKey) {
        return KeyCodec.compareUnsigned(this.keyBytes, otherKey);
    }

    @Override
    public int compareTo(BTreeKey other) {
        int cmp = KeyCodec.compareUnsigned(this.keyBytes, other.keyBytes);
        return cmp != 0 ? cmp : this.rid.compareTo(other.rid);
    }

    public static BTreeKey lowerBound(byte[] keyBytes) {
        return new BTreeKey(keyBytes, new RecordId(Integer.MIN_VALUE, Integer.MIN_VALUE));
    }

    public static BTreeKey upperBound(byte[] keyBytes) {
        return new BTreeKey(keyBytes, new RecordId(Integer.MAX_VALUE, Integer.MAX_VALUE));
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof BTreeKey other
                && Arrays.equals(this.keyBytes, other.keyBytes)
                && this.rid.equals(other.rid);
    }

    @Override
    public int hashCode() {
        return 31 * Arrays.hashCode(keyBytes) + rid.hashCode();
    }
}
