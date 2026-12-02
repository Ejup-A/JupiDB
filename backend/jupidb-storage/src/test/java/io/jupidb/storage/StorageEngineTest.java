package io.jupidb.storage;

import io.jupidb.core.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StorageEngineTest {

    @TempDir
    Path tempDir;

    @Test
    void slottedPagePersistsAcrossCloseAndReopen() {
        Path dbFile = tempDir.resolve("test.jdb");
        RecordSchema schema = new RecordSchema(List.of(
                ColumnDefinition.primaryKey("id", DataType.INT),
                ColumnDefinition.of("label", DataType.VARCHAR)
        ));

        int heapPageId;
        List<RecordId> rids = new ArrayList<>();

        try (DiskManager disk = new DiskManager(dbFile, 4096);
             BufferPoolManager bpm = new BufferPoolManager(disk, 8)) {
            Page page = bpm.newPage(PageType.TABLE_HEAP);
            heapPageId = page.pageId();
            SlottedPage slotted = new SlottedPage(page);
            for (int i = 0; i < 25; i++) {
                Tuple t = new Tuple(List.of(new Value.IntValue(i), new Value.VarcharValue("row-" + i)));
                int slot = slotted.insertTuple(RecordCodec.encode(schema, t));
                assertThat(slot).isGreaterThanOrEqualTo(0);
                rids.add(new RecordId(heapPageId, slot));
            }
            bpm.unpinPage(heapPageId, true);
            bpm.flushAllPages();
        }

        try (DiskManager disk = new DiskManager(dbFile, 4096);
             BufferPoolManager bpm = new BufferPoolManager(disk, 8)) {
            Page page = bpm.fetchPage(heapPageId);
            SlottedPage slotted = new SlottedPage(page);
            assertThat(slotted.liveTupleCount()).isEqualTo(25);
            for (int i = 0; i < 25; i++) {
                byte[] raw = slotted.getTuple(rids.get(i).slotIndex());
                Tuple decoded = RecordCodec.decode(schema, raw, rids.get(i));
                assertThat(decoded.get(0)).isEqualTo(new Value.IntValue(i));
                assertThat(decoded.get(1)).isEqualTo(new Value.VarcharValue("row-" + i));
            }
            bpm.unpinPage(heapPageId, false);
        }
    }

    @Test
    void slottedPageCompactionReclaimsDeletedSpace() {
        Page page = new Page(4096);
        SlottedPage.initialize(page, 1);
        SlottedPage sp = new SlottedPage(page);

        byte[] payload = new byte[300];
        List<Integer> slots = new ArrayList<>();
        while (true) {
            int s = sp.insertTuple(payload);
            if (s < 0) break;
            slots.add(s);
        }
        assertThat(slots.size()).isGreaterThan(10);

        for (int i = 0; i < slots.size(); i += 2) {
            assertThat(sp.deleteTuple(slots.get(i))).isTrue();
        }
        int newSlot = sp.insertTuple(new byte[500]);
        assertThat(newSlot).isGreaterThanOrEqualTo(0);
    }

    @Test
    void detectsCorruptedPageChecksumOnRead() throws Exception {
        Path dbFile = tempDir.resolve("corrupt.jdb");
        int pageId;
        try (DiskManager disk = new DiskManager(dbFile, 4096);
             BufferPoolManager bpm = new BufferPoolManager(disk, 4)) {
            Page p = bpm.newPage(PageType.TABLE_HEAP);
            pageId = p.pageId();
            SlottedPage sp = new SlottedPage(p);
            sp.insertTuple(new byte[]{1, 2, 3, 4});
            bpm.unpinPage(pageId, true);
            bpm.flushAllPages();
        }

        // Flip a byte inside page payload
        try (FileChannel ch = FileChannel.open(dbFile, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            long target = (long) pageId * 4096 + 100;
            ByteBuffer b = ByteBuffer.allocate(1);
            ch.read(b, target);
            b.flip();
            byte flipped = (byte) (b.get(0) ^ 0xFF);
            ch.write(ByteBuffer.wrap(new byte[]{flipped}), target);
        }

        try (DiskManager disk = new DiskManager(dbFile, 4096)) {
            assertThatThrownBy(() -> disk.readPage(pageId))
                    .isInstanceOf(JupiException.CorruptionException.class)
                    .hasMessageContaining("Checksum mismatch");
        }
    }

    @Test
    void clockEvictionRespectsPinsAndWalCallback() {
        Path dbFile = tempDir.resolve("evict.jdb");
        AtomicLong flushedLsn = new AtomicLong(0);

        try (DiskManager disk = new DiskManager(dbFile, 4096);
             BufferPoolManager bpm = new BufferPoolManager(disk, 4)) {
            bpm.setWalFlushCallback(flushedLsn::set);

            // Pin 4 pages (fills capacity 4)
            List<Integer> ids = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                Page p = bpm.newPage(PageType.TABLE_HEAP);
                p.setPageLsn(100 + i);
                ids.add(p.pageId());
            }

            // All 4 pinned -> allocating a 5th must fail rather than evict a pinned page
            assertThatThrownBy(() -> bpm.newPage(PageType.TABLE_HEAP))
                    .isInstanceOf(JupiException.StorageException.class)
                    .hasMessageContaining("pinned");

            // Unpin one dirty page -> eviction must invoke WAL callback with its pageLsn
            bpm.unpinPage(ids.get(0), true);
            Page p5 = bpm.newPage(PageType.TABLE_HEAP);
            assertThat(flushedLsn.get()).isGreaterThanOrEqualTo(100L);
            bpm.unpinPage(p5.pageId(), true);

            for (int i = 1; i < 4; i++) {
                bpm.unpinPage(ids.get(i), true);
            }
        }
    }
}
