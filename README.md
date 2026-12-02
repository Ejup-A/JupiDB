# JupiDB

**JupiDB** is a crash-safe, ACID-compliant relational database management system implemented in **Java 21** with zero third-party embedded SQL or storage engine dependencies, paired with a **Spring Boot 3.4** REST/SSE server, a **binary TCP wire protocol**, a **JDBC driver**, an **interactive CLI**, and a **Next.js 15 App Router Management Studio**.

## Architecture Overview

- **Storage Engine (`jupidb-core`, `jupidb-storage`)**: Fixed-size 16 KiB slotted pages (`FILE_HEADER`, `HEAP_DATA`, `BTREE_INTERNAL`, `BTREE_LEAF`, `CATALOG_META`, `FREE`) with 32-byte headers, per-page `CRC32C` verification on read, and a Clock-policy buffer pool enforcing the WAL-before-data invariant (`pageLsn <= flushedWalLsn`).
- **B+ Tree Indexing (`jupidb-btree`)**: Persistent page-backed B+ tree with lexicographical binary `KeyCodec` for single and composite multi-column keys (`INT`, `BIGINT`, `DOUBLE`, `BOOLEAN`, `VARCHAR`, `VARBINARY`, `TIMESTAMP`), doubly-linked leaf chains, and full split/merge/redistribution/root-collapse support.
- **WAL & Recovery (`jupidb-wal`)**: Segmented append-only WAL (`wal-00000001.log`, etc.) with 64-bit monotonic LSNs, per-record `CRC32C` checksums, force-at-commit `fsync` (`syncOnCommit`), and 3-phase Analysis → Redo → Undo crash recovery.
- **Transactions & Concurrency (`jupidb-transaction`)**: Two-Phase Locking (`LockManager` with Shared/Exclusive locks, wait-for graph cycle deadlock detection, and `lockTimeoutMs`) supporting `READ COMMITTED` and `SERIALIZABLE` isolation levels.
- **SQL & Query Engine (`jupidb-catalog`, `jupidb-sql`, `jupidb-query`)**: Hand-written lexer, recursive-descent parser, typed AST, persistent catalog, Volcano iterator physical operators (`IndexScanNode`, `SeqScanNode`, `FilterNode`, `NestedLoopJoinNode`, `AggregateNode`, `ProjectNode`, `SortNode`, `LimitOffsetNode`), `EXPLAIN` plans, and parameterized `?` queries.
- **Embedded Engine (`jupidb-engine`)**: Zero-Spring embedded Java API (`JupiEngine`, `JupiDatabaseInstance`, `JupiSession`) managing multi-database lifecycles, salted PBKDF2-HMAC-SHA256 user auth, RBAC (`ADMIN`, `READ_WRITE`, `READ_ONLY`), runtime configuration, and event logging.
- **Wire Protocol, JDBC & CLI (`jupidb-protocol`, `jupidb-jdbc`, `jupidb-cli`)**: Virtual-thread TCP server (`JPWP` v1 on port `5439`), `java.sql.Driver` (`jdbc:jupidb://host:port/database`), and terminal REPL (`\dt`, `\d`, `\explain`, `\timing`, `\quit`).
- **REST/SSE Server (`jupidb-server`)**: Spring Boot 3.4 API under `/api/v1/*`, Swagger/OpenAPI docs, Micrometer metrics, and real-time Server-Sent Events log streaming.
- **Management Studio (Next.js 15)**: Server-side `/api/v1/*` proxy on port `3000` with Auth/Admin Bootstrap Gate, Overview telemetry, CodeMirror 6 SQL Workspace, Schema Explorer, Data Browser, B+ Tree Inspector, Transaction & Lock Monitor, Storage & Page Hex/CRC32C Inspector, SSE Event Logs, and Runtime Settings/RBAC Console.

See [docs/architecture.md](docs/architecture.md) and [docs/adr/0001-storage-and-concurrency-model.md](docs/adr/0001-storage-and-concurrency-model.md) for deep technical details.

## Prerequisites

- **Java 21+**
- **Maven 3.9+**
- **Node.js 20+** and `npm`

## Quick Start (Local Development)

### 1. Build & Test the Java Backend

```bash
mvn -f backend/pom.xml package
```

This compiles all 15 modules, runs unit, property-based, MockMvc integration, JDBC, wire protocol, and crash-recovery/concurrency tests, and builds `backend/jupidb-server/target/jupidb-server-0.1.0.jar`.

### 2. Start `jupidb-server`

```bash
export JUPIDB_DATA_DIR=./data/jupidb
java -jar backend/jupidb-server/target/jupidb-server-0.1.0.jar
```

By default:
- HTTP REST + OpenAPI UI: `http://127.0.0.1:8081`
- Binary TCP Wire Protocol (`JPWP`): `127.0.0.1:5433`

### 3. Start JupiDB Studio (Port 3000)

```bash
npm install
npm run dev
```

Open `http://localhost:3000` in your browser. On first startup (when no users exist yet), Studio presents the **Initial Admin Account Claim** screen so you can bootstrap the first `ADMIN` credentials with zero hardcoded default passwords.

## Connecting via CLI or JDBC

### Interactive CLI

```bash
java -jar backend/jupidb-cli/target/jupidb-cli-0.1.0.jar \
  --host 127.0.0.1 --port 5433 --user admin --database default
```

### JDBC Driver (`jupidb-jdbc`)

```java
String url = "jdbc:jupidb://127.0.0.1:5433/default";
try (Connection conn = DriverManager.getConnection(url, "admin", "YourStrongPassword1");
     PreparedStatement ps = conn.prepareStatement("SELECT id, name FROM customers WHERE id = ?")) {
    ps.setLong(1, 1L);
    try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
            System.out.println(rs.getLong("id") + ": " + rs.getString("name"));
        }
    }
}
```

## Docker & Production Deployment

```bash
export JUPIDB_ADMIN_PASSWORD="<strong-admin-password-min-8-chars>"
docker compose -f deployment/docker-compose.yml up --build
```

`JUPIDB_ADMIN_PASSWORD` must be provided via runtime environment/secrets (never baked into images or committed to `.env`). Both `scripts/start-jupidb.sh` and `deployment/docker-compose.yml` fail fast if `JUPIDB_ADMIN_PASSWORD` is missing or shorter than 8 characters, and pass it directly into `jupidb-server` via process environment so `admin` credentials update cleanly without wiping existing databases or users.

## Key Environment Variables

See `.env.example` for all supported variables (`JUPIDB_ADMIN_PASSWORD`, `JUPIDB_REQUIRE_ADMIN_PASSWORD`, `JUPIDB_API_URL`, `JUPIDB_DATA_DIR`, `JUPIDB_HTTP_PORT`, `JUPIDB_WIRE_PORT`, `JUPIDB_PAGE_SIZE`, `JUPIDB_BUFFER_POOL_PAGES`, `JUPIDB_SYNC_ON_COMMIT`, `JUPIDB_LOCK_TIMEOUT_MS`, `JUPIDB_QUERY_TIMEOUT_MS`, `JUPIDB_MAX_QUERY_ROWS`).
