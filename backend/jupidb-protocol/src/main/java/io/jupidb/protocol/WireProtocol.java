package io.jupidb.protocol;

import io.jupidb.core.DataType;
import io.jupidb.core.JupiException;
import io.jupidb.core.Value;
import io.jupidb.query.QueryResult;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Framed binary TCP wire protocol ("JPWP" v1) for JupiDB remote clients, JDBC driver, and CLI.
 */
public final class WireProtocol {
    public static final int MAGIC = 0x4A505750; // "JPWP"
    public static final byte VERSION = 1;
    public static final int MAX_FRAME_BYTES = 32 * 1024 * 1024;

    public enum FrameType {
        AUTH_REQ((byte) 0x01),
        AUTH_OK((byte) 0x02),
        QUERY_REQ((byte) 0x03),
        QUERY_RES((byte) 0x04),
        PING((byte) 0x05),
        PONG((byte) 0x06),
        CLOSE((byte) 0x07),
        CLOSED((byte) 0x08),
        ERROR((byte) 0x7F);

        private final byte code;

        FrameType(byte code) { this.code = code; }
        public byte code() { return code; }

        public static FrameType fromCode(byte b) {
            for (FrameType ft : values()) {
                if (ft.code == b) return ft;
            }
            throw new JupiException.StorageException("Unknown wire frame type: " + b);
        }
    }

    public record AuthRequest(String username, String password, String database) {}
    public record AuthOk(String sessionId, String username, String role, String database, String serverVersion) {}
    public record QueryRequest(String sql, List<Value> params) {}
    public record ErrorResponse(String errorCode, String sqlState, String message) {}

    public record Frame(FrameType type, byte[] payload) {}

    private WireProtocol() {}

    public static void writeFrame(DataOutputStream out, FrameType type, byte[] payload) throws IOException {
        if (payload.length > MAX_FRAME_BYTES) {
            throw new JupiException.ResourceLimitException("Wire frame exceeds max size: " + payload.length);
        }
        out.writeInt(MAGIC);
        out.writeByte(VERSION);
        out.writeByte(type.code());
        out.writeInt(payload.length);
        out.write(payload);
        out.flush();
    }

    public static Frame readFrame(DataInputStream in) throws IOException {
        int magic = in.readInt();
        if (magic != MAGIC) {
            throw new IOException("Invalid JupiDB wire magic: 0x" + Integer.toHexString(magic));
        }
        byte ver = in.readByte();
        if (ver != VERSION) {
            throw new IOException("Unsupported wire protocol version: " + ver);
        }
        FrameType type = FrameType.fromCode(in.readByte());
        int length = in.readInt();
        if (length < 0 || length > MAX_FRAME_BYTES) {
            throw new IOException("Invalid wire frame length: " + length);
        }
        byte[] payload = new byte[length];
        in.readFully(payload);
        return new Frame(type, payload);
    }

    public static byte[] encodeAuthRequest(AuthRequest req) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(baos);
        writeString(out, req.username());
        writeString(out, req.password());
        writeString(out, req.database() == null ? "" : req.database());
        return baos.toByteArray();
    }

    public static AuthRequest decodeAuthRequest(byte[] bytes) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
        String user = readString(in);
        String pass = readString(in);
        String db = readString(in);
        return new AuthRequest(user, pass, db.isEmpty() ? null : db);
    }

    public static byte[] encodeAuthOk(AuthOk ok) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(baos);
        writeString(out, ok.sessionId());
        writeString(out, ok.username());
        writeString(out, ok.role());
        writeString(out, ok.database());
        writeString(out, ok.serverVersion());
        return baos.toByteArray();
    }

    public static AuthOk decodeAuthOk(byte[] bytes) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
        return new AuthOk(readString(in), readString(in), readString(in), readString(in), readString(in));
    }

    public static byte[] encodeQueryRequest(QueryRequest req) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(baos);
        writeString(out, req.sql());
        List<Value> params = req.params() == null ? List.of() : req.params();
        out.writeInt(params.size());
        for (Value v : params) {
            writeValue(out, v);
        }
        return baos.toByteArray();
    }

    public static QueryRequest decodeQueryRequest(byte[] bytes) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
        String sql = readString(in);
        int count = in.readInt();
        List<Value> params = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            params.add(readValue(in));
        }
        return new QueryRequest(sql, params);
    }

    public static byte[] encodeQueryResult(QueryResult res) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(baos);
        out.writeInt(res.columns().size());
        for (QueryResult.ColumnInfo col : res.columns()) {
            writeString(out, col.name());
            out.writeByte((byte) col.type().typeId());
        }
        out.writeInt(res.rows().size());
        for (List<Value> row : res.rows()) {
            out.writeInt(row.size());
            for (Value v : row) {
                writeValue(out, v);
            }
        }
        out.writeLong(res.affectedRows());
        out.writeDouble(res.executionDurationMs());
        out.writeLong(res.rowsExamined());
        out.writeLong(res.rowsReturned());
        writeString(out, res.indexUsed() == null ? "" : res.indexUsed());
        out.writeLong(res.memoryUsedBytes());
        out.writeInt(res.explainPlan().size());
        for (String line : res.explainPlan()) {
            writeString(out, line);
        }
        writeString(out, res.message() == null ? "" : res.message());
        return baos.toByteArray();
    }

    public static QueryResult decodeQueryResult(byte[] bytes) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
        int colCount = in.readInt();
        List<QueryResult.ColumnInfo> cols = new ArrayList<>(colCount);
        for (int i = 0; i < colCount; i++) {
            cols.add(new QueryResult.ColumnInfo(readString(in), DataType.fromTypeId(Byte.toUnsignedInt(in.readByte()))));
        }
        int rowCount = in.readInt();
        List<List<Value>> rows = new ArrayList<>(rowCount);
        for (int r = 0; r < rowCount; r++) {
            int cellCount = in.readInt();
            List<Value> row = new ArrayList<>(cellCount);
            for (int c = 0; c < cellCount; c++) {
                row.add(readValue(in));
            }
            rows.add(row);
        }
        long affected = in.readLong();
        double durationMs = in.readDouble();
        long examined = in.readLong();
        long returned = in.readLong();
        String indexUsed = readString(in);
        long memBytes = in.readLong();
        int planLen = in.readInt();
        List<String> plan = new ArrayList<>(planLen);
        for (int i = 0; i < planLen; i++) {
            plan.add(readString(in));
        }
        String message = readString(in);
        return new QueryResult(cols, rows, affected, durationMs, examined, returned,
                indexUsed.isEmpty() ? null : indexUsed, memBytes, plan, message);
    }

    public static byte[] encodeError(ErrorResponse err) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(baos);
        writeString(out, err.errorCode());
        writeString(out, err.sqlState());
        writeString(out, err.message());
        return baos.toByteArray();
    }

    public static ErrorResponse decodeError(byte[] bytes) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
        return new ErrorResponse(readString(in), readString(in), readString(in));
    }

    private static void writeValue(DataOutputStream out, Value val) throws IOException {
        if (val == null || val.isNull()) {
            out.writeByte(0);
            return;
        }
        out.writeByte((byte) val.type().typeId());
        switch (val) {
            case Value.IntValue v -> out.writeInt(v.value());
            case Value.BigIntValue v -> out.writeLong(v.value());
            case Value.DoubleValue v -> out.writeDouble(v.value());
            case Value.BooleanValue v -> out.writeBoolean(v.value());
            case Value.VarcharValue v -> writeString(out, v.value());
            case Value.TimestampValue v -> out.writeLong(v.epochMillis());
            case Value.VarBinaryValue v -> {
                byte[] b = v.value();
                out.writeInt(b.length);
                out.write(b);
            }
            case Value.NullValue ignored -> {}
        }
    }

    private static Value readValue(DataInputStream in) throws IOException {
        byte code = in.readByte();
        if (code == 0) {
            return Value.NullValue.INSTANCE;
        }
        DataType type = DataType.fromTypeId(Byte.toUnsignedInt(code));
        return switch (type) {
            case INT -> new Value.IntValue(in.readInt());
            case BIGINT -> new Value.BigIntValue(in.readLong());
            case DOUBLE -> new Value.DoubleValue(in.readDouble());
            case BOOLEAN -> new Value.BooleanValue(in.readBoolean());
            case VARCHAR -> new Value.VarcharValue(readString(in));
            case TIMESTAMP -> new Value.TimestampValue(in.readLong());
            case VARBINARY -> {
                int len = in.readInt();
                if (len < 0 || len > MAX_FRAME_BYTES) {
                    throw new IOException("Invalid VARBINARY length in wire frame: " + len);
                }
                byte[] b = new byte[len];
                in.readFully(b);
                yield new Value.VarBinaryValue(b);
            }
            case NULL -> Value.NullValue.INSTANCE;
        };
    }

    private static void writeString(DataOutputStream out, String s) throws IOException {
        byte[] bytes = (s == null ? "" : s).getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    private static String readString(DataInputStream in) throws IOException {
        int len = in.readInt();
        if (len < 0 || len > MAX_FRAME_BYTES) {
            throw new IOException("Invalid string length in wire frame: " + len);
        }
        byte[] bytes = new byte[len];
        in.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
