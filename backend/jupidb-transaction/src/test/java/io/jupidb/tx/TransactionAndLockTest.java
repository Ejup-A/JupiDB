package io.jupidb.tx;

import io.jupidb.core.JupiException;
import io.jupidb.storage.*;
import io.jupidb.wal.WalManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TransactionAndLockTest {

    @TempDir
    Path tempDir;

    @Test
    void rollbackRevertsPageModificationsCompletely() {
        Path dbFile = tempDir.resolve("tx.jdb");
        Path walDir = tempDir.resolve("wal");
        try (DiskManager disk = new DiskManager(dbFile, 4096);
             BufferPoolManager bpm = new BufferPoolManager(disk, 16);
             WalManager wal = new WalManager(walDir, 1024 * 1024, true)) {
            bpm.setWalFlushCallback(wal);
            LockManager lockMgr = new LockManager(2000);
            TransactionManager txMgr = new TransactionManager(bpm, wal, lockMgr);

            Page p = bpm.newPage(PageType.TABLE_HEAP);
            int pid = p.pageId();
            SlottedPage.initialize(p, pid);
            bpm.unpinPage(pid, true);

            Transaction tx1 = txMgr.begin();
            txMgr.acquireWriteLock(tx1, "table:items");
            Page p1 = bpm.fetchPage(pid);
            byte[] before1 = p1.rawBytes().clone();
            new SlottedPage(p1).insertTuple("v1".getBytes());
            p1.updateChecksum();
            txMgr.logPageWrite(tx1, p1, 0, before1, p1.rawBytes().clone());
            bpm.unpinPage(pid, true);
            txMgr.commit(tx1);

            Transaction tx2 = txMgr.begin();
            txMgr.acquireWriteLock(tx2, "table:items");
            Page p2 = bpm.fetchPage(pid);
            byte[] before2 = p2.rawBytes().clone();
            new SlottedPage(p2).insertTuple("v2-rolled-back".getBytes());
            p2.updateChecksum();
            txMgr.logPageWrite(tx2, p2, 0, before2, p2.rawBytes().clone());
            bpm.unpinPage(pid, true);
            txMgr.rollback(tx2);

            Page check = bpm.fetchPage(pid);
            SlottedPage sp = new SlottedPage(check);
            assertThat(sp.liveTupleCount()).isEqualTo(1);
            assertThat(new String(sp.getTuple(0))).isEqualTo("v1");
            bpm.unpinPage(pid, false);
        }
    }

    @Test
    void detectsDeadlockAndSelectsVictim() throws Exception {
        LockManager lm = new LockManager(3000);
        CountDownLatch bothAcquiredFirst = new CountDownLatch(2);

        try (ExecutorService exec = Executors.newFixedThreadPool(2)) {
            Future<Throwable> f1 = exec.submit(() -> {
                try {
                    lm.acquire(1L, "resA", LockMode.EXCLUSIVE);
                    bothAcquiredFirst.countDown();
                    bothAcquiredFirst.await(2, TimeUnit.SECONDS);
                    lm.acquire(1L, "resB", LockMode.EXCLUSIVE);
                    return null;
                } catch (Throwable t) {
                    return t;
                } finally {
                    lm.releaseAll(1L);
                }
            });

            Future<Throwable> f2 = exec.submit(() -> {
                try {
                    lm.acquire(2L, "resB", LockMode.EXCLUSIVE);
                    bothAcquiredFirst.countDown();
                    bothAcquiredFirst.await(2, TimeUnit.SECONDS);
                    lm.acquire(2L, "resA", LockMode.EXCLUSIVE);
                    return null;
                } catch (Throwable t) {
                    return t;
                } finally {
                    lm.releaseAll(2L);
                }
            });

            Throwable t1 = f1.get(5, TimeUnit.SECONDS);
            Throwable t2 = f2.get(5, TimeUnit.SECONDS);

            assertThat(t1 != null || t2 != null).isTrue();
            Throwable victim = t1 != null ? t1 : t2;
            assertThat(victim).isInstanceOf(JupiException.DeadlockException.class);
            assertThat(lm.deadlockHistory()).isNotEmpty();
        }
    }
}
