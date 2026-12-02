package io.jupidb.btree;

import io.jupidb.core.DataType;
import io.jupidb.core.KeyCodec;
import io.jupidb.core.RecordId;
import io.jupidb.core.Value;
import io.jupidb.storage.BufferPoolManager;
import io.jupidb.storage.DiskManager;
import net.jqwik.api.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Property-based tests verifying persistent B+ tree invariants and semantics
 * against an authoritative TreeMap reference model across randomized operation sequences.
 */
class BPlusTreePropertyTest {

    enum OpType { INSERT, DELETE, RANGE_SCAN }

    record RandomOp(OpType type, int key, int key2) {}

    @Provide
    Arbitrary<List<RandomOp>> operationSequences() {
        Arbitrary<RandomOp> op = Combinators.combine(
                Arbitraries.of(OpType.INSERT, OpType.INSERT, OpType.DELETE, OpType.RANGE_SCAN),
                Arbitraries.integers().between(-200, 200),
                Arbitraries.integers().between(-200, 200)
        ).as(RandomOp::new);
        return op.list().ofMinSize(40).ofMaxSize(220);
    }

    @Property(tries = 25)
    void randomizedOperationsMatchReferenceTreeMap(@ForAll("operationSequences") List<RandomOp> ops) throws Exception {
        Path tempDir = Files.createTempDirectory("jupidb-prop-");
        Path dbFile = tempDir.resolve("prop.jdb");
        try (DiskManager disk = new DiskManager(dbFile, 4096);
             BufferPoolManager bpm = new BufferPoolManager(disk, 64)) {

            BPlusTree tree = BPlusTree.create(bpm, null, true, 160);
            TreeMap<Integer, RecordId> ref = new TreeMap<>();
            int seq = 0;

            for (RandomOp op : ops) {
                byte[] kBytes = KeyCodec.encodeSingle(DataType.INT, new Value.IntValue(op.key()));
                switch (op.type()) {
                    case INSERT -> {
                        RecordId rid = new RecordId(1 + (seq / 100), seq % 100);
                        seq++;
                        if (!ref.containsKey(op.key())) {
                            ref.put(op.key(), rid);
                            tree.insert(kBytes, rid);
                        }
                    }
                    case DELETE -> {
                        RecordId existing = ref.remove(op.key());
                        boolean deleted = tree.delete(kBytes, existing == null ? new RecordId(99, 99) : existing);
                        assertThat(deleted).isEqualTo(existing != null);
                    }
                    case RANGE_SCAN -> {
                        int lo = Math.min(op.key(), op.key2());
                        int hi = Math.max(op.key(), op.key2());
                        byte[] loB = KeyCodec.encodeSingle(DataType.INT, new Value.IntValue(lo));
                        byte[] hiB = KeyCodec.encodeSingle(DataType.INT, new Value.IntValue(hi));

                        List<RecordId> actual = tree.rangeScan(loB, true, hiB, true)
                                .stream().map(BPlusTree.Entry::rid).toList();
                        List<RecordId> expected = new ArrayList<>(ref.subMap(lo, true, hi, true).values());
                        assertThat(actual).isEqualTo(expected);
                    }
                }
            }

            tree.verifyInvariants();
            List<RecordId> allActual = tree.scanAll().stream().map(BPlusTree.Entry::rid).toList();
            List<RecordId> allExpected = new ArrayList<>(ref.values());
            assertThat(allActual).isEqualTo(allExpected);
        } finally {
            Files.deleteIfExists(dbFile);
            Files.deleteIfExists(tempDir);
        }
    }
}
