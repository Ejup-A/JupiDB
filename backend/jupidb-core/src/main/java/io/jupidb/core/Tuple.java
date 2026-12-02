package io.jupidb.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Immutable row/tuple of typed values.
 */
public final class Tuple {
    private final List<Value> values;
    private final RecordId recordId;

    public Tuple(List<Value> values) {
        this(values, RecordId.INVALID);
    }

    public Tuple(List<Value> values, RecordId recordId) {
        Objects.requireNonNull(values, "Values cannot be null");
        this.values = Collections.unmodifiableList(new ArrayList<>(values));
        this.recordId = recordId == null ? RecordId.INVALID : recordId;
    }

    public List<Value> values() {
        return values;
    }

    public int size() {
        return values.size();
    }

    public Value get(int index) {
        return values.get(index);
    }

    public RecordId recordId() {
        return recordId;
    }

    public Tuple withRecordId(RecordId rid) {
        return new Tuple(values, rid);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Tuple other && values.equals(other.values);
    }

    @Override
    public int hashCode() {
        return values.hashCode();
    }

    @Override
    public String toString() {
        return "Tuple" + values;
    }
}
