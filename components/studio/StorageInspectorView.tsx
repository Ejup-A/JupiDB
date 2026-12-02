'use client';

import React, { useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { HardDrive, ShieldCheck, RefreshCw, CheckCircle2, AlertCircle } from 'lucide-react';
import { apiFetch } from '@/lib/api-client';
import { useStudioStore } from '@/lib/store';
import { formatBytes } from '@/lib/studio-utils';

interface StorageStatus {
  database: string;
  pageSize: number;
  totalPages: number;
  dataFileBytes: number;
  cachedPageIds: number[];
  bufferPool: {
    capacity: number;
    usedFrames: number;
    pinnedFrames: number;
    dirtyFrames: number;
    hits: number;
    misses: number;
    hitRatio: number;
    evictions: number;
    flushes: number;
  };
  wal: {
    currentSegment: string;
    currentLsn: number;
    flushedLsn: number;
    lastCheckpointLsn: number;
    segmentCount: number;
    totalWalBytes: number;
    syncOnCommit: boolean;
  };
  startupRecovery: {
    redoPagesApplied: number;
    undoPagesApplied: number;
    truncatedTailRecords: number;
    highestLsn: number;
  };
}

interface PageInspection {
  pageId: number;
  pageType: string;
  slotCount: number;
  freeSpaceOffset: number;
  pageLsn: number;
  nextPageId: number;
  checksumHex: string;
  checksumValid: boolean;
  inBufferPool: boolean;
  dirty: boolean;
  pinCount: number;
  hexLines: string[];
}

export function StorageInspectorView() {
  const queryClient = useQueryClient();
  const auth = useStudioStore((s) => s.auth);
  const activeDb = useStudioStore((s) => s.activeDatabase);
  const [selectedPageId, setSelectedPageId] = useState(0);
  const [checkpointMsg, setCheckpointMsg] = useState<string | null>(null);
  const [checkpointBusy, setCheckpointBusy] = useState(false);

  const canAdmin = auth?.role === 'ADMIN';

  const storageQuery = useQuery({
    queryKey: ['storage', activeDb],
    queryFn: () => apiFetch<StorageStatus>(`/databases/${encodeURIComponent(activeDb)}/storage`),
    refetchInterval: 5000,
  });

  const pageQuery = useQuery({
    queryKey: ['page', activeDb, selectedPageId],
    enabled: (storageQuery.data?.totalPages ?? 0) > selectedPageId,
    queryFn: () =>
      apiFetch<PageInspection>(
        `/databases/${encodeURIComponent(activeDb)}/pages/${selectedPageId}`,
      ),
  });

  async function triggerCheckpoint() {
    setCheckpointBusy(true);
    setCheckpointMsg(null);
    try {
      const res = await apiFetch<{ checkpointLsn: number }>(
        `/databases/${encodeURIComponent(activeDb)}/checkpoint`,
        { method: 'POST' },
      );
      setCheckpointMsg(`Checkpoint completed at LSN ${res.checkpointLsn}.`);
      await queryClient.invalidateQueries({ queryKey: ['storage', activeDb] });
      await queryClient.invalidateQueries({ queryKey: ['metrics', activeDb] });
      await queryClient.invalidateQueries({ queryKey: ['page', activeDb, selectedPageId] });
    } catch (err) {
      setCheckpointMsg(err instanceof Error ? err.message : 'Checkpoint failed');
    } finally {
      setCheckpointBusy(false);
    }
  }

  const st = storageQuery.data;
  const page = pageQuery.data;

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="text-xl font-semibold text-slate-100">Storage &amp; WAL Inspector</h1>
          <p className="mt-1 text-xs text-slate-400">
            Inspect raw slotted pages, CRC32C integrity checksums, Clock buffer frames, and trigger WAL checkpoints.
          </p>
        </div>

        <div className="flex items-center gap-3">
          <button
            type="button"
            onClick={() => {
              storageQuery.refetch();
              pageQuery.refetch();
            }}
            className="inline-flex items-center gap-1.5 rounded-lg border border-slate-700 bg-[#12151B] px-3.5 py-2 text-xs font-medium text-slate-200 hover:bg-slate-800"
          >
            <RefreshCw className="h-3.5 w-3.5" />
            Refresh
          </button>
          {canAdmin && (
            <button
              type="button"
              disabled={checkpointBusy}
              onClick={triggerCheckpoint}
              className="inline-flex items-center gap-1.5 rounded-lg bg-amber-500 px-4 py-2 text-xs font-semibold text-slate-950 hover:bg-amber-400 disabled:opacity-50 whitespace-nowrap shrink-0"
            >
              <ShieldCheck className="h-3.5 w-3.5" />
              {checkpointBusy ? 'Checkpointing...' : 'Run Checkpoint'}
            </button>
          )}
        </div>
      </div>

      {checkpointMsg && (
        <div className="rounded-xl border border-amber-500/30 bg-amber-500/10 px-4 py-3 text-xs text-amber-200">
          {checkpointMsg}
        </div>
      )}

      {st && (
        <div className="grid grid-cols-1 gap-6 lg:grid-cols-2">
          <section className="rounded-xl border border-slate-800 bg-[#12151B] p-5">
            <h2 className="text-sm font-semibold text-slate-100">Clock Buffer Pool</h2>
            <dl className="mt-4 grid grid-cols-2 gap-4 text-xs">
              <div>
                <dt className="text-slate-400">Frames Used / Capacity</dt>
                <dd className="mt-1 font-mono text-sm font-semibold text-slate-100 tabular-nums">
                  {st.bufferPool.usedFrames} / {st.bufferPool.capacity}
                </dd>
              </div>
              <div>
                <dt className="text-slate-400">Hit Ratio</dt>
                <dd className="mt-1 font-mono text-sm font-semibold text-slate-100 tabular-nums">
                  {(st.bufferPool.hitRatio * 100).toFixed(2)}%
                </dd>
              </div>
              <div>
                <dt className="text-slate-400">Dirty / Pinned Frames</dt>
                <dd className="mt-1 font-mono text-sm text-slate-200 tabular-nums">
                  {st.bufferPool.dirtyFrames} dirty · {st.bufferPool.pinnedFrames} pinned
                </dd>
              </div>
              <div>
                <dt className="text-slate-400">Hits / Misses / Evictions</dt>
                <dd className="mt-1 font-mono text-sm text-slate-200 tabular-nums">
                  {st.bufferPool.hits} / {st.bufferPool.misses} / {st.bufferPool.evictions}
                </dd>
              </div>
            </dl>
          </section>

          <section className="rounded-xl border border-slate-800 bg-[#12151B] p-5">
            <h2 className="text-sm font-semibold text-slate-100">Write-Ahead Log &amp; Disk</h2>
            <dl className="mt-4 grid grid-cols-2 gap-4 text-xs">
              <div>
                <dt className="text-slate-400">Active Segment</dt>
                <dd className="mt-1 font-mono text-sm font-semibold text-slate-100">
                  {st.wal.currentSegment}
                </dd>
              </div>
              <div>
                <dt className="text-slate-400">Current / Flushed / Checkpoint LSN</dt>
                <dd className="mt-1 font-mono text-sm font-semibold text-amber-400 tabular-nums">
                  {st.wal.currentLsn} / {st.wal.flushedLsn} / {st.wal.lastCheckpointLsn}
                </dd>
              </div>
              <div>
                <dt className="text-slate-400">Data File Pages &amp; Size</dt>
                <dd className="mt-1 font-mono text-sm text-slate-200 tabular-nums">
                  {st.totalPages} pages ({st.pageSize} B) · {formatBytes(st.dataFileBytes)}
                </dd>
              </div>
              <div>
                <dt className="text-slate-400">Startup Recovery</dt>
                <dd className="mt-1 font-mono text-sm text-slate-200 tabular-nums">
                  Redo {st.startupRecovery.redoPagesApplied} · Undo {st.startupRecovery.undoPagesApplied}
                </dd>
              </div>
            </dl>
          </section>
        </div>
      )}

      {/* Raw Page Inspector */}
      <section className="rounded-xl border border-slate-800 bg-[#12151B] p-5 space-y-4">
        <div className="flex flex-wrap items-center justify-between gap-4">
          <div className="flex items-center gap-2">
            <HardDrive className="h-4 w-4 text-amber-400" />
            <h2 className="text-sm font-semibold text-slate-100">Page Header &amp; Hex Inspector</h2>
          </div>

          <div className="flex items-center gap-3">
            <label htmlFor="page-id-select" className="text-xs text-slate-400">
              Page ID
            </label>
            <select
              id="page-id-select"
              value={selectedPageId}
              onChange={(e) => setSelectedPageId(Number(e.target.value))}
              className="rounded-lg border border-slate-700 bg-[#0B0D10] px-3 py-1.5 font-mono text-xs text-slate-100 focus:border-amber-500 focus:outline-none"
            >
              {Array.from({ length: st?.totalPages ?? 1 }, (_, i) => (
                <option key={i} value={i}>
                  Page #{i} {i === 0 ? '(File Header)' : ''}
                </option>
              ))}
            </select>
          </div>
        </div>

        {pageQuery.isLoading ? (
          <div className="h-48 animate-pulse rounded bg-slate-800" />
        ) : page ? (
          <div className="space-y-4">
            <div className="grid grid-cols-2 gap-3 rounded-lg border border-slate-800 bg-[#0B0D10] p-4 font-mono text-xs md:grid-cols-4">
              <div>
                <span className="text-slate-500">Type:</span>{' '}
                <span className="text-amber-300">{page.pageType}</span>
              </div>
              <div>
                <span className="text-slate-500">Slots:</span>{' '}
                <span className="text-slate-200 tabular-nums">{page.slotCount}</span>
              </div>
              <div>
                <span className="text-slate-500">Free Offset:</span>{' '}
                <span className="text-slate-200 tabular-nums">{page.freeSpaceOffset}</span>
              </div>
              <div>
                <span className="text-slate-500">Page LSN:</span>{' '}
                <span className="text-slate-200 tabular-nums">{page.pageLsn}</span>
              </div>
              <div>
                <span className="text-slate-500">Next Page:</span>{' '}
                <span className="text-slate-200 tabular-nums">{page.nextPageId}</span>
              </div>
              <div>
                <span className="text-slate-500">Buffer Pool:</span>{' '}
                <span className="text-slate-200">
                  {page.inBufferPool ? (page.dirty ? 'Cached (Dirty)' : 'Cached (Clean)') : 'On Disk'}
                </span>
              </div>
              <div className="col-span-2 flex items-center gap-1.5">
                <span className="text-slate-500">CRC32C ({page.checksumHex}):</span>
                {page.checksumValid ? (
                  <span className="inline-flex items-center gap-1 text-emerald-400">
                    <CheckCircle2 className="h-3.5 w-3.5" /> Verified
                  </span>
                ) : (
                  <span className="inline-flex items-center gap-1 text-red-400">
                    <AlertCircle className="h-3.5 w-3.5" /> Mismatch
                  </span>
                )}
              </div>
            </div>

            <pre className="overflow-x-auto rounded-lg border border-slate-800 bg-[#0B0D10] p-4 font-mono text-xs leading-relaxed text-slate-300">
              {page.hexLines.join('\n')}
            </pre>
          </div>
        ) : null}
      </section>
    </div>
  );
}
