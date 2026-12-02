package io.jupidb.core;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Objects;

/**
 * Immutable typed value representation used throughout storage, indexes, and SQL execution.
 */
public sealed interface Value extends Comparable<Value>
        permits Value.NullValue, Value.IntValue, Value.BigIntValue, Value.DoubleValue,
                Value.BooleanValue, Value.VarcharValue, Value.VarBinaryValue, Value.TimestampValue {

    DataType type();

    default boolean isNull() {
        return this instanceof NullValue;
    }

    Object toJavaObject();

    String displayString();

    default Value coerceTo(DataType target) {
        if (this.isNull()) {
            return NullValue.INSTANCE;
        }
        if (this.type() == target) {
            return this;
        }
        return switch (target) {
            case INT -> switch (this) {
                case BigIntValue b -> new IntValue(Math.toIntExact(b.value()));
                case DoubleValue d -> new IntValue((int) d.value());
                case VarcharValue s -> new IntValue(Integer.parseInt(s.value().trim()));
                default -> throw new JupiException.TypeMismatchException(
                        "Cannot coerce " + type() + " to INT");
            };
            case BIGINT -> switch (this) {
                case IntValue i -> new BigIntValue(i.value());
                case DoubleValue d -> new BigIntValue((long) d.value());
                case TimestampValue t -> new BigIntValue(t.epochMillis());
                case VarcharValue s -> new BigIntValue(Long.parseLong(s.value().trim()));
                default -> throw new JupiException.TypeMismatchException(
                        "Cannot coerce " + type() + " to BIGINT");
            };
            case DOUBLE -> switch (this) {
                case IntValue i -> new DoubleValue(i.value());
                case BigIntValue b -> new DoubleValue(b.value());
                case VarcharValue s -> new DoubleValue(Double.parseDouble(s.value().trim()));
                default -> throw new JupiException.TypeMismatchException(
                        "Cannot coerce " + type() + " to DOUBLE");
            };
            case BOOLEAN -> switch (this) {
                case VarcharValue s -> {
                    String norm = s.value().trim().toLowerCase();
                    if ("true".equals(norm) || "1".equals(norm)) yield new BooleanValue(true);
                    if ("false".equals(norm) || "0".equals(norm)) yield new BooleanValue(false);
                    throw new JupiException.TypeMismatchException("Cannot parse BOOLEAN from '" + s.value() + "'");
                }
                case IntValue i -> new BooleanValue(i.value() != 0);
                case BigIntValue b -> new BooleanValue(b.value() != 0);
                default -> throw new JupiException.TypeMismatchException(
                        "Cannot coerce " + type() + " to BOOLEAN");
            };
            case VARCHAR -> new VarcharValue(this.displayString());
            case VARBINARY -> switch (this) {
                case VarcharValue s -> new VarBinaryValue(s.value().getBytes(StandardCharsets.UTF_8));
                default -> throw new JupiException.TypeMismatchException(
                        "Cannot coerce " + type() + " to VARBINARY");
            };
            case TIMESTAMP -> switch (this) {
                case BigIntValue b -> new TimestampValue(b.value());
                case IntValue i -> new TimestampValue(i.value());
                case VarcharValue s -> new TimestampValue(parseTimestamp(s.value()));
                default -> throw new JupiException.TypeMismatchException(
                        "Cannot coerce " + type() + " to TIMESTAMP");
            };
            case NULL -> NullValue.INSTANCE;
        };
    }

    private static long parseTimestamp(String raw) {
        String trimmed = raw.trim();
        try {
            return Instant.parse(trimmed).toEpochMilli();
        } catch (Exception ignored) {
            // Support "YYYY-MM-DD HH:MM:SS" or "YYYY-MM-DD"
            if (trimmed.length() == 10 && trimmed.charAt(4) == '-' && trimmed.charAt(7) == '-') {
                return Instant.parse(trimmed + "T00:00:00Z").toEpochMilli();
            }
            if (trimmed.length() >= 19 && trimmed.charAt(10) == ' ') {
                String iso = trimmed.substring(0, 10) + "T" + trimmed.substring(11)
                        + (trimmed.endsWith("Z") ? "" : "Z");
                return Instant.parse(iso).toEpochMilli();
            }
            return Long.parseLong(trimmed);
        }
    }

    @Override
    default int compareTo(Value other) {
        if (this.isNull() && other.isNull()) return 0;
        if (this.isNull()) return -1;
        if (other.isNull()) return 1;

        if (this.type().isNumeric() && other.type().isNumeric()) {
            if (this instanceof DoubleValue || other instanceof DoubleValue) {
                double a = ((Number) this.toJavaObject()).doubleValue();
                double b = ((Number) other.toJavaObject()).doubleValue();
                return Double.compare(a, b);
            }
            long a = ((Number) this.toJavaObject()).longValue();
            long b = ((Number) other.toJavaObject()).longValue();
            return Long.compare(a, b);
        }

        if (this.type() != other.type()) {
            throw new JupiException.TypeMismatchException(
                    "Cannot compare " + this.type() + " with " + other.type());
        }

        return switch (this) {
            case IntValue a -> Integer.compare(a.value(), ((IntValue) other).value());
            case BigIntValue a -> Long.compare(a.value(), ((BigIntValue) other).value());
            case DoubleValue a -> Double.compare(a.value(), ((DoubleValue) other).value());
            case BooleanValue a -> Boolean.compare(a.value(), ((BooleanValue) other).value());
            case VarcharValue a -> a.value().compareTo(((VarcharValue) other).value());
            case VarBinaryValue a -> Arrays.compareUnsigned(a.value(), ((VarBinaryValue) other).value());
            case TimestampValue a -> Long.compare(a.epochMillis(), ((TimestampValue) other).epochMillis());
            case NullValue ignored -> 0;
        };
    }

    static Value of(Object raw) {
        return switch (raw) {
            case null -> NullValue.INSTANCE;
            case Value v -> v;
            case Integer i -> new IntValue(i);
            case Long l -> new BigIntValue(l);
            case Double d -> new DoubleValue(d);
            case Float f -> new DoubleValue(f.doubleValue());
            case BigDecimal bd -> new DoubleValue(bd.doubleValue());
            case Boolean b -> new BooleanValue(b);
            case String s -> new VarcharValue(s);
            case byte[] bytes -> new VarBinaryValue(bytes);
            case Instant inst -> new TimestampValue(inst.toEpochMilli());
            default -> throw new IllegalArgumentException("Unsupported value type: " + raw.getClass());
        };
    }

    record NullValue() implements Value {
        public static final NullValue INSTANCE = new NullValue();
        @Override public DataType type() { return DataType.NULL; }
        @Override public Object toJavaObject() { return null; }
        @Override public String displayString() { return "NULL"; }
    }

    record IntValue(int value) implements Value {
        @Override public DataType type() { return DataType.INT; }
        @Override public Object toJavaObject() { return value; }
        @Override public String displayString() { return Integer.toString(value); }
    }

    record BigIntValue(long value) implements Value {
        @Override public DataType type() { return DataType.BIGINT; }
        @Override public Object toJavaObject() { return value; }
        @Override public String displayString() { return Long.toString(value); }
    }

    record DoubleValue(double value) implements Value {
        @Override public DataType type() { return DataType.DOUBLE; }
        @Override public Object toJavaObject() { return value; }
        @Override public String displayString() {
            if (value == Math.rint(value) && !Double.isInfinite(value) && Math.abs(value) < 1e15) {
                return Double.toString(value);
            }
            return Double.toString(value);
        }
    }

    record BooleanValue(boolean value) implements Value {
        @Override public DataType type() { return DataType.BOOLEAN; }
        @Override public Object toJavaObject() { return value; }
        @Override public String displayString() { return Boolean.toString(value); }
    }

    record VarcharValue(String value) implements Value {
        public VarcharValue {
            Objects.requireNonNull(value, "VARCHAR value cannot be null");
        }
        @Override public DataType type() { return DataType.VARCHAR; }
        @Override public Object toJavaObject() { return value; }
        @Override public String displayString() { return value; }
    }

    record VarBinaryValue(byte[] value) implements Value {
        public VarBinaryValue {
            Objects.requireNonNull(value, "VARBINARY value cannot be null");
            value = value.clone();
        }
        @Override public byte[] value() { return value.clone(); }
        @Override public DataType type() { return DataType.VARBINARY; }
        @Override public Object toJavaObject() { return value(); }
        @Override public String displayString() { return "0x" + HexFormat.of().formatHex(value); }
        @Override public boolean equals(Object o) {
            return o instanceof VarBinaryValue other && Arrays.equals(this.value, other.value);
        }
        @Override public int hashCode() { return Arrays.hashCode(value); }
    }

    record TimestampValue(long epochMillis) implements Value {
        @Override public DataType type() { return DataType.TIMESTAMP; }
        @Override public Object toJavaObject() { return Instant.ofEpochMilli(epochMillis).toString(); }
        @Override public String displayString() { return Instant.ofEpochMilli(epochMillis).toString(); }
    }
}
