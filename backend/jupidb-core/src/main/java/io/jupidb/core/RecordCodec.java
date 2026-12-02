package io.jupidb.core;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Deterministic binary serializer and deserializer for relational tuples.
 * Layout:
 *   [2 bytes: columnCount (unsigned short)]
 *   [ceil(columnCount / 8) bytes: NULL bitmap, bit i=1 means column i is NULL]
 *   [payload for each non-NULL column in schema order]:
 *     INT: 4 bytes big-endian
 *     BIGINT / TIMESTAMP: 8 bytes big-endian
 *     DOUBLE: 8 bytes IEEE-754 big-endian
 *     BOOLEAN: 1 byte (0 or 1)
 *     VARCHAR / VARBINARY: 4-byte length + raw bytes
 */
public final class RecordCodec {
    private static final int MAX_FIELD_BYTES = 16 * 1024 * 1024;

    private RecordCodec() {}

    public static byte[] encode(RecordSchema schema, Tuple tuple) {
        int colCount = schema.size();
        if (tuple.size() != colCount) {
            throw new JupiException.StorageException(
                    "Tuple arity " + tuple.size() + " does not match schema column count " + colCount);
        }

        int bitmapBytes = (colCount + 7) / 8;
        byte[] bitmap = new byte[bitmapBytes];
        int payloadSize = 0;

        byte[][] encodedVar = new byte[colCount][];
        for (int i = 0; i < colCount; i++) {
            Value v = tuple.get(i);
            ColumnDefinition col = schema.column(i);
            if (v == null || v.isNull()) {
                if (!col.nullable()) {
                    throw new JupiException.ConstraintViolationException(
                            "Column '" + col.name() + "' cannot be NULL");
                }
                bitmap[i / 8] |= (byte) (1 << (i % 8));
            } else {
                Value coerced = v.type() == col.type() ? v : v.coerceTo(col.type());
                switch (col.type()) {
                    case INT -> payloadSize += 4;
                    case BIGINT, DOUBLE, TIMESTAMP -> payloadSize += 8;
                    case BOOLEAN -> payloadSize += 1;
                    case VARCHAR -> {
                        byte[] utf8 = ((Value.VarcharValue) coerced).value().getBytes(StandardCharsets.UTF_8);
                        if (utf8.length > MAX_FIELD_BYTES) {
                            throw new JupiException.StorageException("VARCHAR exceeds max field size");
                        }
                        encodedVar[i] = utf8;
                        payloadSize += 4 + utf8.length;
                    }
                    case VARBINARY -> {
                        byte[] raw = ((Value.VarBinaryValue) coerced).value();
                        if (raw.length > MAX_FIELD_BYTES) {
                            throw new JupiException.StorageException("VARBINARY exceeds max field size");
                        }
                        encodedVar[i] = raw;
                        payloadSize += 4 + raw.length;
                    }
                    case NULL -> {
                        bitmap[i / 8] |= (byte) (1 << (i % 8));
                    }
                }
            }
        }

        ByteBuffer buf = ByteBuffer.allocate(2 + bitmapBytes + payloadSize).order(ByteOrder.BIG_ENDIAN);
        buf.putShort((short) colCount);
        buf.put(bitmap);

        for (int i = 0; i < colCount; i++) {
            if ((bitmap[i / 8] & (1 << (i % 8))) != 0) {
                continue;
            }
            ColumnDefinition col = schema.column(i);
            Value v = tuple.get(i);
            Value coerced = v.type() == col.type() ? v : v.coerceTo(col.type());
            switch (col.type()) {
                case INT -> buf.putInt(((Value.IntValue) coerced).value());
                case BIGINT -> buf.putLong(((Value.BigIntValue) coerced).value());
                case DOUBLE -> buf.putDouble(((Value.DoubleValue) coerced).value());
                case BOOLEAN -> buf.put((byte) (((Value.BooleanValue) coerced).value() ? 1 : 0));
                case TIMESTAMP -> buf.putLong(((Value.TimestampValue) coerced).epochMillis());
                case VARCHAR, VARBINARY -> {
                    buf.putInt(encodedVar[i].length);
                    buf.put(encodedVar[i]);
                }
                case NULL -> {}
            }
        }
        return buf.array();
    }

    public static Tuple decode(RecordSchema schema, byte[] bytes, RecordId rid) {
        if (bytes == null || bytes.length < 2) {
            throw new JupiException.CorruptionException("Corrupt record payload: too short");
        }
        ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN);
        int storedCols = Short.toUnsignedInt(buf.getShort());
        if (storedCols > schema.size()) {
            throw new JupiException.CorruptionException(
                    "Stored column count " + storedCols + " exceeds schema size " + schema.size());
        }
        int bitmapBytes = (storedCols + 7) / 8;
        if (buf.remaining() < bitmapBytes) {
            throw new JupiException.CorruptionException("Corrupt record payload: truncated null bitmap");
        }
        byte[] bitmap = new byte[bitmapBytes];
        buf.get(bitmap);

        List<Value> values = new ArrayList<>(schema.size());
        for (int i = 0; i < storedCols; i++) {
            boolean isNull = (bitmap[i / 8] & (1 << (i % 8))) != 0;
            if (isNull) {
                values.add(Value.NullValue.INSTANCE);
                continue;
            }
            DataType type = schema.column(i).type();
            switch (type) {
                case INT -> {
                    ensureRemaining(buf, 4);
                    values.add(new Value.IntValue(buf.getInt()));
                }
                case BIGINT -> {
                    ensureRemaining(buf, 8);
                    values.add(new Value.BigIntValue(buf.getLong()));
                }
                case DOUBLE -> {
                    ensureRemaining(buf, 8);
                    values.add(new Value.DoubleValue(buf.getDouble()));
                }
                case BOOLEAN -> {
                    ensureRemaining(buf, 1);
                    values.add(new Value.BooleanValue(buf.get() != 0));
                }
                case TIMESTAMP -> {
                    ensureRemaining(buf, 8);
                    values.add(new Value.TimestampValue(buf.getLong()));
                }
                case VARCHAR -> {
                    ensureRemaining(buf, 4);
                    int len = buf.getInt();
                    if (len < 0 || len > buf.remaining()) {
                        throw new JupiException.CorruptionException("Invalid VARCHAR length: " + len);
                    }
                    byte[] raw = new byte[len];
                    buf.get(raw);
                    values.add(new Value.VarcharValue(new String(raw, StandardCharsets.UTF_8)));
                }
                case VARBINARY -> {
                    ensureRemaining(buf, 4);
                    int len = buf.getInt();
                    if (len < 0 || len > buf.remaining()) {
                        throw new JupiException.CorruptionException("Invalid VARBINARY length: " + len);
                    }
                    byte[] raw = new byte[len];
                    buf.get(raw);
                    values.add(new Value.VarBinaryValue(raw));
                }
                case NULL -> values.add(Value.NullValue.INSTANCE);
            }
        }
        // If schema evolved with added nullable/default columns
        for (int i = storedCols; i < schema.size(); i++) {
            values.add(schema.column(i).defaultValue());
        }
        return new Tuple(values, rid);
    }

    private static void ensureRemaining(ByteBuffer buf, int needed) {
        if (buf.remaining() < needed) {
            throw new JupiException.CorruptionException("Truncated record field: expected " + needed + " bytes");
        }
    }
}
