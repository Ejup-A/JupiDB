package io.jupidb.wal;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.zip.CRC32C;

/**
 * Immutable write-ahead log record with deterministic binary encoding and CRC32C checksum.
 *
 * Binary layout:
 *   [0..3]   int magic ("JWAL" = 0x4A57414C)
 *   [4..7]   int totalLength
 *   [8..15]  long lsn
 *   [16..23] long prevLsn
 *   [24..31] long txId
 *   [32]     byte recordType
 *   [33..40] long timestampMs
 *   [41 .. totalLength-5] type-specific payload
 *   [totalLength-4 .. totalLength-1] int crc32c
 */
public record WalRecord(
        long lsn,
        long prevLsn,
        long txId,
        WalRecordType type,
        long timestampMs,
        int pageId,
        int offset,
        byte[] beforeBytes,
        byte[] afterBytes,
        long[] activeTxIds
) {
    public static final int WAL_MAGIC = 0x4A57414C;
    public static final int FIXED_HEADER_SIZE = 41;
    public static final int TRAILER_SIZE = 4;

    public WalRecord {
        beforeBytes = beforeBytes == null ? new byte[0] : beforeBytes.clone();
        afterBytes = afterBytes == null ? new byte[0] : afterBytes.clone();
        activeTxIds = activeTxIds == null ? new long[0] : activeTxIds.clone();
    }

    @Override
    public byte[] beforeBytes() { return beforeBytes.clone(); }

    @Override
    public byte[] afterBytes() { return afterBytes.clone(); }

    @Override
    public long[] activeTxIds() { return activeTxIds.clone(); }

    public byte[] serialize() {
        int payloadLen = switch (type) {
            case BEGIN, COMMIT, ABORT -> 0;
            case PAGE_WRITE, CLR_PAGE_WRITE -> 4 + 4 + 4 + beforeBytes.length + 4 + afterBytes.length;
            case CHECKPOINT -> 4 + activeTxIds.length * 8;
        };
        int totalLen = FIXED_HEADER_SIZE + payloadLen + TRAILER_SIZE;
        ByteBuffer buf = ByteBuffer.allocate(totalLen).order(ByteOrder.BIG_ENDIAN);
        buf.putInt(WAL_MAGIC);
        buf.putInt(totalLen);
        buf.putLong(lsn);
        buf.putLong(prevLsn);
        buf.putLong(txId);
        buf.put(type.code());
        buf.putLong(timestampMs);

        switch (type) {
            case PAGE_WRITE, CLR_PAGE_WRITE -> {
                buf.putInt(pageId);
                buf.putInt(offset);
                buf.putInt(beforeBytes.length);
                buf.put(beforeBytes);
                buf.putInt(afterBytes.length);
                buf.put(afterBytes);
            }
            case CHECKPOINT -> {
                buf.putInt(activeTxIds.length);
                for (long id : activeTxIds) {
                    buf.putLong(id);
                }
            }
            case BEGIN, COMMIT, ABORT -> {}
        }

        byte[] raw = buf.array();
        CRC32C crc = new CRC32C();
        crc.update(raw, 0, totalLen - TRAILER_SIZE);
        buf.putInt(totalLen - TRAILER_SIZE, (int) crc.getValue());
        return raw;
    }

    public static WalRecord deserialize(byte[] raw) {
        if (raw.length < FIXED_HEADER_SIZE + TRAILER_SIZE) {
            throw new CorruptWalException("WAL record shorter than minimum header size");
        }
        ByteBuffer buf = ByteBuffer.wrap(raw).order(ByteOrder.BIG_ENDIAN);
        int magic = buf.getInt();
        if (magic != WAL_MAGIC) {
            throw new CorruptWalException("Invalid WAL magic: 0x" + Integer.toHexString(magic));
        }
        int totalLen = buf.getInt();
        if (totalLen != raw.length) {
            throw new CorruptWalException("WAL length mismatch: " + totalLen + " != " + raw.length);
        }

        CRC32C crc = new CRC32C();
        crc.update(raw, 0, totalLen - TRAILER_SIZE);
        int expectedCrc = (int) crc.getValue();
        int actualCrc = buf.getInt(totalLen - TRAILER_SIZE);
        if (expectedCrc != actualCrc) {
            throw new CorruptWalException("WAL record CRC32C mismatch");
        }

        long lsn = buf.getLong();
        long prevLsn = buf.getLong();
        long txId = buf.getLong();
        WalRecordType type = WalRecordType.fromCode(buf.get());
        long ts = buf.getLong();

        int pageId = -1;
        int offset = 0;
        byte[] before = new byte[0];
        byte[] after = new byte[0];
        long[] activeTx = new long[0];

        switch (type) {
            case PAGE_WRITE, CLR_PAGE_WRITE -> {
                pageId = buf.getInt();
                offset = buf.getInt();
                int bLen = buf.getInt();
                if (bLen < 0 || bLen > totalLen) throw new CorruptWalException("Invalid beforeLen: " + bLen);
                before = new byte[bLen];
                buf.get(before);
                int aLen = buf.getInt();
                if (aLen < 0 || aLen > totalLen) throw new CorruptWalException("Invalid afterLen: " + aLen);
                after = new byte[aLen];
                buf.get(after);
            }
            case CHECKPOINT -> {
                int count = buf.getInt();
                if (count < 0 || count * 8 > totalLen) throw new CorruptWalException("Invalid activeTx count");
                activeTx = new long[count];
                for (int i = 0; i < count; i++) {
                    activeTx[i] = buf.getLong();
                }
            }
            case BEGIN, COMMIT, ABORT -> {}
        }

        return new WalRecord(lsn, prevLsn, txId, type, ts, pageId, offset, before, after, activeTx);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof WalRecord other
                && lsn == other.lsn
                && prevLsn == other.prevLsn
                && txId == other.txId
                && type == other.type
                && timestampMs == other.timestampMs
                && pageId == other.pageId
                && offset == other.offset
                && Arrays.equals(beforeBytes, other.beforeBytes)
                && Arrays.equals(afterBytes, other.afterBytes)
                && Arrays.equals(activeTxIds, other.activeTxIds);
    }

    @Override
    public int hashCode() {
        return Long.hashCode(lsn);
    }

    public static final class CorruptWalException extends RuntimeException {
        public CorruptWalException(String message) {
            super(message);
        }
    }
}
