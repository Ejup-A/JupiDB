package io.jupidb.core;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RecordAndKeyCodecTest {

    @Test
    void roundTripsAllSupportedTypesIncludingNulls() {
        RecordSchema schema = new RecordSchema(List.of(
                ColumnDefinition.primaryKey("id", DataType.BIGINT),
                ColumnDefinition.of("age", DataType.INT),
                ColumnDefinition.of("score", DataType.DOUBLE),
                ColumnDefinition.of("active", DataType.BOOLEAN),
                ColumnDefinition.of("name", DataType.VARCHAR),
                ColumnDefinition.of("payload", DataType.VARBINARY),
                ColumnDefinition.of("created_at", DataType.TIMESTAMP)
        ));

        Tuple original = new Tuple(List.of(
                new Value.BigIntValue(42L),
                Value.NullValue.INSTANCE,
                new Value.DoubleValue(-123.456),
                new Value.BooleanValue(true),
                new Value.VarcharValue("JupiDB Engine Ω"),
                new Value.VarBinaryValue(new byte[]{0x00, 0x01, (byte) 0xFF}),
                new Value.TimestampValue(1733000000000L)
        ));

        byte[] encoded = RecordCodec.encode(schema, original);
        Tuple decoded = RecordCodec.decode(schema, encoded, new RecordId(7, 3));

        assertThat(decoded).isEqualTo(original);
        assertThat(decoded.recordId()).isEqualTo(new RecordId(7, 3));
    }

    @Test
    void rejectsNullForNotNullColumn() {
        RecordSchema schema = new RecordSchema(List.of(
                ColumnDefinition.primaryKey("id", DataType.INT)
        ));

        assertThatThrownBy(() -> RecordCodec.encode(schema, new Tuple(List.of(Value.NullValue.INSTANCE))))
                .isInstanceOf(JupiException.ConstraintViolationException.class);
    }

    @Test
    void keyCodecPreservesNumericAndStringOrdering() {
        List<Integer> ints = List.of(Integer.MIN_VALUE, -1000, -1, 0, 1, 42, Integer.MAX_VALUE);
        for (int i = 0; i < ints.size() - 1; i++) {
            byte[] a = KeyCodec.encodeSingle(DataType.INT, new Value.IntValue(ints.get(i)));
            byte[] b = KeyCodec.encodeSingle(DataType.INT, new Value.IntValue(ints.get(i + 1)));
            assertThat(KeyCodec.compareUnsigned(a, b)).isLessThan(0);
            assertThat(KeyCodec.decodeSingle(DataType.INT, a)).isEqualTo(new Value.IntValue(ints.get(i)));
        }

        List<Double> doubles = List.of(-1e12, -1.5, -0.0001, 0.0, 0.0001, 3.14159, 1e12);
        for (int i = 0; i < doubles.size() - 1; i++) {
            byte[] a = KeyCodec.encodeSingle(DataType.DOUBLE, new Value.DoubleValue(doubles.get(i)));
            byte[] b = KeyCodec.encodeSingle(DataType.DOUBLE, new Value.DoubleValue(doubles.get(i + 1)));
            assertThat(KeyCodec.compareUnsigned(a, b)).isLessThan(0);
            assertThat(KeyCodec.decodeSingle(DataType.DOUBLE, a)).isEqualTo(new Value.DoubleValue(doubles.get(i)));
        }

        byte[] sNull = KeyCodec.encodeSingle(DataType.VARCHAR, Value.NullValue.INSTANCE);
        byte[] sA = KeyCodec.encodeSingle(DataType.VARCHAR, new Value.VarcharValue("a\0b"));
        byte[] sB = KeyCodec.encodeSingle(DataType.VARCHAR, new Value.VarcharValue("a\0c"));
        assertThat(KeyCodec.compareUnsigned(sNull, sA)).isLessThan(0);
        assertThat(KeyCodec.compareUnsigned(sA, sB)).isLessThan(0);
        assertThat(KeyCodec.decodeSingle(DataType.VARCHAR, sA)).isEqualTo(new Value.VarcharValue("a\0b"));
    }

    @Test
    void compositeKeysPreserveLexicographicalOrder() {
        List<DataType> types = List.of(DataType.VARCHAR, DataType.INT);
        byte[] k1 = KeyCodec.encodeComposite(types, List.of(new Value.VarcharValue("alpha"), new Value.IntValue(10)));
        byte[] k2 = KeyCodec.encodeComposite(types, List.of(new Value.VarcharValue("alpha"), new Value.IntValue(20)));
        byte[] k3 = KeyCodec.encodeComposite(types, List.of(new Value.VarcharValue("alpha0"), new Value.IntValue(-5)));

        assertThat(KeyCodec.compareUnsigned(k1, k2)).isLessThan(0);
        assertThat(KeyCodec.compareUnsigned(k2, k3)).isLessThan(0);
        assertThat(KeyCodec.decodeComposite(types, k1))
                .containsExactly(new Value.VarcharValue("alpha"), new Value.IntValue(10));
        assertThat("ok".getBytes(StandardCharsets.UTF_8)).hasSize(2);
    }
}
