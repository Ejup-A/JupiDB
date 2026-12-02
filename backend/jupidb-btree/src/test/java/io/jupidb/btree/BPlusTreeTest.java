package io.jupidb.btree;

import io.jupidb.core.DataType;
import io.jupidb.core.JupiException;
import io.jupidb.core.KeyCodec;
import io.jupidb.core.RecordId;
import io.jupidb.core.Value;
import io.jupidb.storage.BufferPoolManager;
import io.jupidb.storage.DiskManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BPlusTreeTest {

    @TempDir
    Path tempDir;

    @Test
    void cascadingSplitsMergesAndRestartPersistence() {
        Path dbFile = tempDir.resolve("btree.jdb");
        AtomicInteger rootRef = new AtomicInteger(-1);

        // Use small maxPayloadBytes (160) to force deep 3-4 level splits & merges
        try (DiskManager disk = new DiskManager(dbFile, 4096);
             BufferPoolManager bpm = new BufferPoolManager(disk, 64)) {
            BPlusTree tree = BPlusTree.create(bpm, rootRef::set, true, 160);

            for (int i = 0; i < 400; i++) {
                byte[] k = KeyCodec.encodeSingle(DataType.INT, new Value.IntValue(i * 3));
                tree.insert(k, new RecordId(1, i));
            }
            tree.verifyInvariants();

            BTreeStructureSnapshot snap = tree.snapshot(500, List.of(DataType.INT));
            assertThat(snap.height()).isGreaterThanOrEqualTo(3);
            assertThat(snap.totalEntries()).isEqualTo(400);

            // Range scan check
            byte[] low = KeyCodec.encodeSingle(DataType.INT, new Value.IntValue(90));
            byte[] high = KeyCodec.encodeSingle(DataType.INT, new Value.IntValue(150));
            List<BPlusTree.Entry> range = tree.rangeScan(low, true, high, false);
            assertThat(range).hasSize(20); // 90, 93, ..., 147

            // Delete 350 items -> triggers redistributions, merges, and root contraction
            for (int i = 0; i < 350; i++) {
                byte[] k = KeyCodec.encodeSingle(DataType.INT, new Value.IntValue(i * 3));
                assertThat(tree.delete(k, new RecordId(1, i))).isTrue();
            }
            tree.verifyInvariants();
            assertThat(tree.scanAll()).hasSize(50);

            bpm.flushAllPages();
        }

        // Reopen from disk and verify surviving 50 entries
        try (DiskManager disk = new DiskManager(dbFile, 4096);
             BufferPoolManager bpm = new BufferPoolManager(disk, 64)) {
            BPlusTree reopened = BPlusTree.open(bpm, rootRef.get(), rootRef::set, true, 160);
            reopened.verifyInvariants();
            List<BPlusTree.Entry> entries = reopened.scanAll();
            assertThat(entries).hasSize(50);
            for (int i = 0; i < 50; i++) {
                Value decoded = KeyCodec.decodeSingle(DataType.INT, entries.get(i).keyBytes());
                assertThat(decoded).isEqualTo(new Value.IntValue((350 + i) * 3));
            }
        }
    }

    @Test
    void enforcesUniqueConstraintAndSupportsDuplicateKeysWhenNonUnique() {
        Path dbFile = tempDir.resolve("dup.jdb");
        try (DiskManager disk = new DiskManager(dbFile, 4096);
             BufferPoolManager bpm = new BufferPoolManager(disk, 32)) {
            BPlusTree uniqueTree = BPlusTree.create(bpm, null, true, 200);
            byte[] k1 = KeyCodec.encodeSingle(DataType.VARCHAR, new Value.VarcharValue("alpha"));
            uniqueTree.insert(k1, new RecordId(1, 0));
            assertThatThrownBy(() -> uniqueTree.insert(k1, new RecordId(1, 1)))
                    .isInstanceOf(JupiException.ConstraintViolationException.class);

            BPlusTree nonUnique = BPlusTree.create(bpm, null, false, 140);
            for (int i = 0; i < 80; i++) {
                nonUnique.insert(k1, new RecordId(2, i));
            }
            nonUnique.verifyInvariants();
            assertThat(nonUnique.search(k1)).hasSize(80);
            assertThat(nonUnique.delete(k1, new RecordId(2, 17))).isTrue();
            assertThat(nonUnique.search(k1)).hasSize(79);
            assertThat(nonUnique.delete(k1, null)).isTrue();
            assertThat(nonUnique.search(k1)).isEmpty();
            nonUnique.verifyInvariants();
        }
    }
}
