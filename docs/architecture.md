# JupiDB Architecture

JupiDB is an independent relational database management system written in Java 21 with zero third-party embedded SQL or storage dependencies, paired with a Spring Boot 3.4 server and a Next.js 15 App Router management studio.

## Layered Module Architecture

```
+-----------------------------------------------------------------------+
|  Next.js 15 Studio UI (port 3000)  <-- /api/v1/[...path] Proxy -->    |
+-----------------------------------------------------------------------+
                                          | HTTP / SSE (JSON)
                                          v
+-------------------------------+   +-----------------------------------+
|  JDBC Driver (jupidb-jdbc)    |   |  Spring Boot Server (jupidb-server)|
|  & Interactive CLI (jupidb-cli)|   |  REST + OpenAPI + Micrometer + SSE |
+---------------+---------------+   +-----------------+-----------------+
                | Binary TCP ("JPWP" v1, port 5433)   |
                +------------------+------------------+
                                   |
                                   v
+-----------------------------------------------------------------------+
|              jupidb-protocol (Virtual-Thread TCP Server)              |
+-----------------------------------------------------------------------+
                                   |
                                   v
+-----------------------------------------------------------------------+
|        jupidb-engine (Facade, Multi-DB, RBAC, Config, EventLog)       |
+-----------------------+-----------------------+-----------------------+
|   jupidb-sql          |   jupidb-query        |   jupidb-catalog      |
|   Lexer, Recursive-   |   Logical/Physical    |   Persistent Table/   |
|   Descent Parser, AST |   Planner, Volcano    |   Index Metadata      |
+-----------------------+-----------------------+-----------------------+
|   jupidb-transaction  |   jupidb-wal          |   jupidb-btree        |
|   2PL LockManager,    |   Segmented WAL,      |   On-Disk B+ Tree     |
|   Wait-For Deadlocks  |   Analysis/Redo/Undo  |   Split/Merge/Scan    |
+-----------------------+-----------------------+-----------------------+
|   jupidb-storage (16 KiB Slotted Pages, CRC32C, Clock Buffer Pool)    |
+-----------------------------------------------------------------------+
|   jupidb-core (DataType, Value, RecordCodec, KeyCodec, Exceptions)    |
+-----------------------------------------------------------------------+
```

## Storage & Page Format (`jupidb-storage`)

Each database maps to a single `.jdb` file divided into fixed-size 16 KiB pages (configurable 4 KiB – 64 KiB, power of two).

- **Page 0 (`FILE_HEADER`)**: Stores magic `JPDB`, format version (`1`), page size, allocated page count, free-list head page ID, catalog root page ID, and last checkpoint LSN.
- **Common 32-Byte Page Header**: `magic/flags`, `pageId`, `pageType` (`FREE`, `FILE_HEADER`, `HEAP_DATA`, `BTREE_INTERNAL`, `BTREE_LEAF`, `CATALOG_META`), `pageLsn`, `freeSpaceOffset`, `slotCount`, and `CRC32C` checksum verified on every read from disk.
- **Slotted Heap Pages**: Slot pointers (`offset`, `length`) grow forward from byte 32 while serialized tuple payloads grow backward from the page end. Deleted records leave a `-1` tombstone length and are compacted in-place when space is needed.
- **Clock Buffer Pool**: Tracks `pinCount`, `dirty` flag, `referenceBit`, and `pageLsn`. Enforces the **WAL-before-data** invariant (`pageLsn <= flushedWalLsn`) before any dirty page eviction or flush.

## Persistent B+ Tree (`jupidb-btree`)

- Every B+ tree node maps 1:1 to a database page (`BTREE_INTERNAL` or `BTREE_LEAF`).
- `KeyCodec` produces lexicographically comparable unsigned byte encodings for single and composite multi-column keys across `INT`, `BIGINT`, `DOUBLE`, `BOOLEAN`, `VARCHAR`, `VARBINARY`, and `TIMESTAMP` (null-first flag byte).
- Leaf pages form a doubly-linked list (`prevLeafPageId` / `nextLeafPageId`) supporting forward and backward ordered range scans (`=`, `<`, `<=`, `>`, `>=`, `BETWEEN`).
- Supports full structural mutations: leaf split, internal node split, underflow redistribution (borrow from sibling), sibling merge, and root height collapse.

## Write-Ahead Logging & Recovery (`jupidb-wal`)

- Segmented append-only WAL files (`wal-00000001.log`, etc.) with monotonic 64-bit LSNs and per-record `CRC32C` checksums.
- Record types: `BEGIN`, `COMMIT`, `ABORT`, `CHECKPOINT`, and physical-logical `PAGE_WRITE` carrying both `beforeImage` and `afterImage` at page byte offsets.
- **Crash Recovery (Analysis → Redo → Undo)**:
  1. Scans WAL from the latest valid checkpoint (or start of log), verifying checksums and truncating any partial/corrupt tail at the first invalid record.
  2. **Redo**: Replays `PAGE_WRITE` after-images in forward LSN order whenever the on-disk `pageLsn < record.lsn`.
  3. **Undo**: Rolls back uncommitted transactions in reverse LSN order using `beforeImage` payloads and emits compensating `ABORT` records.

## Concurrency Control (`jupidb-transaction`)

- Explicit `LockManager` supporting Shared (`S`) and Exclusive (`X`) table/database locks with configurable `lockTimeoutMs`.
- **Deadlock Detection**: Maintains an active wait-for graph and runs cycle detection before blocking, aborting the victim transaction immediately with `DeadlockException` (`40P01`) when a cycle forms.
- **Isolation Levels**:
  - `READ COMMITTED`: Read locks released after statement completion; write locks held until `COMMIT`/`ROLLBACK`.
  - `SERIALIZABLE`: Strict Two-Phase Locking (`S` and `X` locks held until transaction termination).

## SQL Pipeline (`jupidb-sql`, `jupidb-query`)

- Hand-written `Lexer` and recursive-descent `Parser` producing typed AST statements (`CREATE/DROP DATABASE|TABLE|INDEX`, `ALTER TABLE`, `INSERT`, `UPDATE`, `DELETE`, `SELECT`, `EXPLAIN`, `BEGIN/COMMIT/ROLLBACK`, `SET TRANSACTION ISOLATION LEVEL`, `SHOW DATABASES|TABLES`).
- Supports parameterized `?` placeholders via prepared execution across REST, TCP wire protocol, and JDBC.
- Volcano iterator execution tree (`IndexScanNode`, `SeqScanNode`, `FilterNode`, `NestedLoopJoinNode`, `AggregateNode`, `ProjectNode`, `SortNode`, `LimitOffsetNode`) with cost/rule-based index selection and full `EXPLAIN` output.

## Wire Protocol, JDBC, REST & Studio

- **`jupidb-protocol`**: Framed binary TCP protocol (`JPWP` v1) running on Java 21 virtual threads (`port 5439` by default).
- **`jupidb-jdbc`**: Standard `java.sql.Driver` (`jdbc:jupidb://host:port/database`) registered via `META-INF/services/java.sql.Driver`.
- **`jupidb-server`**: Spring Boot 3.4 REST API under `/api/v1/*`, Bearer token authentication with PBKDF2-HMAC-SHA256 salted password hashing, role-based access control (`ADMIN`, `READ_WRITE`, `READ_ONLY`), Micrometer gauges, and real-time Server-Sent Events (`/api/v1/logs/stream`).
- **Next.js 15 Studio**: Proxies `/api/v1/*` on port 3000 to `JUPIDB_API_URL`, keeps Bearer tokens strictly in memory, and provides live visual inspection of tables, rows, B+ tree pages, hex/CRC32C disk pages, WAL state, locks, and logs.
