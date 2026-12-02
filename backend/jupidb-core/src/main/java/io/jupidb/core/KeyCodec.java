package io.jupidb.core;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Order-preserving binary key encoder/decoder for B+ tree indexes.
 * Encoded byte arrays sort identically under unsigned lexicographical byte comparison
 * as Value.compareTo() across INT, BIGINT, DOUBLE, BOOLEAN, TIMESTAMP, VARCHAR, VARBINARY, and NULL.
 */
public final class KeyCodec {
    private static final byte TAG_NULL = 0x00;
    private static final byte TAG_VALUE = 0x01;

    private KeyCodec() {}

    public static byte[] encodeComposite(List<DataType> types, List<Value> values) {
        if (types.size() != values.size()) {
            throw new IllegalArgumentException("Key types count != values count");
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(32);
        for (int i = 0; i < types.size(); i++) {
            encodeSingleInto(out, types.get(i), values.get(i));
        }
        return out.toByteArray();
    }

    public static byte[] encodeSingle(DataType type, Value value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(16);
        encodeSingleInto(out, type, value);
        return out.toByteArray();
    }

    private static void encodeSingleInto(ByteArrayOutputStream out, DataType type, Value value) {
        if (value == null || value.isNull()) {
            out.write(TAG_NULL);
            return;
        }
        out.write(TAG_VALUE);
        Value coerced = value.type() == type ? value : value.coerceTo(type);
        switch (type) {
            case INT -> {
                int flipped = ((Value.IntValue) coerced).value() ^ Integer.MIN_VALUE;
                writeInt(out, flipped);
            }
            case BIGINT -> {
                long flipped = ((Value.BigIntValue) coerced).value() ^ Long.MIN_VALUE;
                writeLong(out, flipped);
            }
            case TIMESTAMP -> {
                long flipped = ((Value.TimestampValue) coerced).epochMillis() ^ Long.MIN_VALUE;
                writeLong(out, flipped);
            }
            case DOUBLE -> {
                double d = ((Value.DoubleValue) coerced).value();
                if (d == 0.0) d = 0.0; // normalize -0.0
                long bits = Double.doubleToLongBits(d);
                long ordered = (bits < 0) ? ~bits : (bits ^ Long.MIN_VALUE);
                writeLong(out, ordered);
            }
            case BOOLEAN -> out.write(((Value.BooleanValue) coerced).value() ? 1 : 0);
            case VARCHAR -> writeEscapedBytes(out, ((Value.VarcharValue) coerced).value().getBytes(StandardCharsets.UTF_8));
            case VARBINARY -> writeEscapedBytes(out, ((Value.VarBinaryValue) coerced).value());
            case NULL -> {}
        }
    }

    public static List<Value> decodeComposite(List<DataType> types, byte[] encoded) {
        List<Value> result = new ArrayList<>(types.size());
        int[] pos = {0};
        for (DataType type : types) {
            result.add(decodeSingleAt(type, encoded, pos));
        }
        return result;
    }

    public static Value decodeSingle(DataType type, byte[] encoded) {
        int[] pos = {0};
        return decodeSingleAt(type, encoded, pos);
    }

    private static Value decodeSingleAt(DataType type, byte[] data, int[] pos) {
        if (pos[0] >= data.length) {
            throw new JupiException.CorruptionException("Truncated B+ tree key");
        }
        byte tag = data[pos[0]++];
        if (tag == TAG_NULL) {
            return Value.NullValue.INSTANCE;
        }
        return switch (type) {
            case INT -> new Value.IntValue(readInt(data, pos) ^ Integer.MIN_VALUE);
            case BIGINT -> new Value.BigIntValue(readLong(data, pos) ^ Long.MIN_VALUE);
            case TIMESTAMP -> new Value.TimestampValue(readLong(data, pos) ^ Long.MIN_VALUE);
            case DOUBLE -> {
                long ordered = readLong(data, pos);
                long bits = (ordered < 0) ? (ordered ^ Long.MIN_VALUE) : ~ordered;
                yield new Value.DoubleValue(Double.longBitsToDouble(bits));
            }
            case BOOLEAN -> new Value.BooleanValue(data[pos[0]++] != 0);
            case VARCHAR -> new Value.VarcharValue(new String(readEscapedBytes(data, pos), StandardCharsets.UTF_8));
            case VARBINARY -> new Value.VarBinaryValue(readEscapedBytes(data, pos));
            case NULL -> Value.NullValue.INSTANCE;
        };
    }

    public static int compareUnsigned(byte[] a, byte[] b) {
        return Arrays.compareUnsigned(a, b);
    }

    private static void writeInt(ByteArrayOutputStream out, int v) {
        out.write((v >>> 24) & 0xFF);
        out.write((v >>> 16) & 0xFF);
        out.write((v >>> 8) & 0xFF);
        out.write(v & 0xFF);
    }

    private static void writeLong(ByteArrayOutputStream out, long v) {
        for (int shift = 56; shift >= 0; shift -= 8) {
            out.write((int) ((v >>> shift) & 0xFF));
        }
    }

    private static int readInt(byte[] data, int[] pos) {
        if (pos[0] + 4 > data.length) {
            throw new JupiException.CorruptionException("Truncated INT key");
        }
        int i = pos[0];
        pos[0] += 4;
        return ((data[i] & 0xFF) << 24)
                | ((data[i + 1] & 0xFF) << 16)
                | ((data[i + 2] & 0xFF) << 8)
                | (data[i + 3] & 0xFF);
    }

    private static long readLong(byte[] data, int[] pos) {
        if (pos[0] + 8 > data.length) {
            throw new JupiException.CorruptionException("Truncated LONG key");
        }
        long v = 0;
        for (int k = 0; k < 8; k++) {
            v = (v << 8) | (data[pos[0]++] & 0xFFL);
        }
        return v;
    }

    /**
     * Escapes 0x00 bytes as 0x00 0x01 and terminates with 0x00 0x00 so composite
     * variable-length keys preserve strict prefix-free lexicographical ordering.
     */
    private static void writeEscapedBytes(ByteArrayOutputStream out, byte[] bytes) {
        for (byte b : bytes) {
            if (b == 0x00) {
                out.write(0x00);
                out.write(0x01);
            } else {
                out.write(b);
            }
        }
        out.write(0x00);
        out.write(0x00);
    }

    private static byte[] readEscapedBytes(byte[] data, int[] pos) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (pos[0] < data.length) {
            byte b = data[pos[0]++];
            if (b == 0x00) {
                if (pos[0] >= data.length) {
                    throw new JupiException.CorruptionException("Unterminated escaped key bytes");
                }
                byte next = data[pos[0]++];
                if (next == 0x00) {
                    return out.toByteArray();
                } else if (next == 0x01) {
                    out.write(0x00);
                } else {
                    throw new JupiException.CorruptionException("Invalid key escape sequence");
                }
            } else {
                out.write(b);
            }
        }
        throw new JupiException.CorruptionException("Unterminated escaped key bytes");
    }
}
