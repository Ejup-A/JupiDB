# ADR-0001: Storage Format, Concurrency, and Recovery Model

- **Status**: Accepted
- **Date**: 2026-12-01

## Context

JupiDB requires an independent, verifiable, crash-safe relational storage engine written in Java 21 without delegating persistence, indexing, or recovery to any third-party database library.

## Decisions

### 1. Fixed-Size Page Storage & Slotted Page Layout
- Default page size is **16 KiB (16,384 bytes)** (configurable at database creation between 4 KiB and 64 KiB, power of two).
- Every database file starts with Page 0 (**File Header Page**) containing a 4-byte magic (`JPDB`), format version (`1`), page size, page count, free-list head page ID, catalog root page ID, and last checkpoint LSN.
- Every page contains a 32-byte common header (`magic/flags`, `pageId`, `pageType`, `pageLsn`, `freeSpaceOffset`, `slotCount`, `checksum` CRC32C) validated on every disk read.
- Table data pages use a **Slotted Page** layout: slot directory grows forward from byte 32 (`offset`, `length`), tuple payloads grow backward from the end of the page. Deleted slots are marked with tombstone length `-1` and reclaimed on page compaction.
- Buffer pool uses a **Clock** eviction policy with explicit pin counts (`pinCount > 0` prevents eviction) and enforces the **WAL-before-data** invariant (`pageLsn <= flushedWalLsn` before dirty page eviction or flush).

### 2. Write-Ahead Logging & Redo/Undo Recovery
- Append-only segmented WAL files (`wal-00000001.log`, etc.) with monotonic 64-bit LSNs and per-record CRC32C checksums.
- Physical-logical page modification records (`BEFORE_IMAGE` and `AFTER_IMAGE` at byte offsets or full page image on new allocation) plus `BEGIN`, `COMMIT`, `ABORT`, and `CHECKPOINT` records.
- Force-at-commit policy (`fsync` via `FileChannel.force(true)` when `syncOnCommit=true`) guarantees committed transactions survive process crash.
- **Recovery Algorithm (3-Phase Analysis -> Redo -> Undo)**:
  1. **Scan / Analysis**: Read WAL from the latest valid checkpoint (or start of WAL), validating record checksums and truncating any partial/corrupt tail at the first invalid record. Identify committed transactions vs active (uncommitted) transactions at crash time.
  2. **Redo**: Replay `PAGE_WRITE` after-images in LSN order for pages whose on-disk `pageLsn < record.lsn`.
  3. **Undo**: For all uncommitted transactions (in reverse LSN order), apply `BEFORE_IMAGE`s to restore pre-transaction page contents, append compensating `ABORT` records, and flush dirty pages.

### 3. Concurrency & Isolation Model
- **Two-Phase Locking with Table/Database Granularity & Multiple Readers / Single Writer**:
  - Shared (`S`) locks for reads and Exclusive (`X`) locks for writes, managed by an explicit `LockManager`.
  - Deadlock prevention/detection via wait-for cycle detection and configurable lock timeout (`lockTimeoutMs`).
  - Supports **Read Committed** (short-duration read locks or release on statement end; write locks held until commit/abort) and **Serializable** (strict 2PL: both read and write locks held until commit/abort).
  - *Explicit non-claim*: JupiDB does not claim lock-free MVCC snapshot isolation in v0.1; concurrency semantics are explicitly strict 2PL / read-committed locking.

### 4. Persistent B+ Tree Indexes
- B+ tree nodes map 1:1 to fixed-size database pages (`BTREE_INTERNAL` and `BTREE_LEAF`).
- Keys are typed composite binary keys (`KeyCodec`) preserving lexicographical unsigned byte ordering for `INT`, `BIGINT`, `DOUBLE`, `BOOLEAN`, `VARCHAR`, `TIMESTAMP`.
- Leaf pages store `(Key, RID(pageId, slotIndex))` entries and maintain `prevLeafPageId` / `nextLeafPageId` doubly-linked pointers for forward/backward range scans.
- Full support for leaf split, internal split, underflow redistribution, sibling merge, and root collapse.

## Consequences
- Every module below `jupidb-server` has zero dependency on Spring or HTTP.
- File format changes increment the format version and reject incompatible headers cleanly rather than silently corrupting data.
