package io.jupidb.wal;

public enum WalRecordType {
    BEGIN(1),
    PAGE_WRITE(2),
    COMMIT(3),
    ABORT(4),
    CHECKPOINT(5),
    CLR_PAGE_WRITE(6);

    private final byte code;

    WalRecordType(int code) {
        this.code = (byte) code;
    }

    public byte code() {
        return code;
    }

    public static WalRecordType fromCode(byte code) {
        for (WalRecordType t : values()) {
            if (t.code == code) {
                return t;
            }
        }
        throw new IllegalArgumentException("Unknown WalRecordType code: " + code);
    }
}
