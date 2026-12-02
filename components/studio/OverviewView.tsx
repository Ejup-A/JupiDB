'use client';

import React from 'react';
import { useQuery } from '@tanstack/react-query';
import {
  Database,
  HardDrive,
  Activity,
  Layers,
  Terminal,
  RefreshCw,
} from 'lucide-react';
import { apiFetch } from '@/lib/api-client';
import type { DatabaseSummary, EngineMetrics, QueryHistoryEntry } from '@/lib/schemas';
import { useStudioStore } from '@/lib/store';
import { formatBytes, formatDuration, formatUptime } from '@/lib/studio-utils';

export function OverviewView() {
  const activeDb = useStudioStore((s) => s.activeDatabase);
  const setActiveView = useStudioStore((s) => s.setActiveView);
  const setActiveDatabase = useStudioStore((s) => s.setActiveDatabase);

  const metricsQuery = useQuery({
    queryKey: ['metrics', activeDb],
    queryFn: () => apiFetch<EngineMetrics>(`/metrics?database=${encodeURIComponent(activeDb)}`),
    refetchInterval: 4000,
  });

  const dbsQuery = useQuery({
    queryKey: ['databases'],
    queryFn: () => apiFetch<DatabaseSummary[]>('/databases'),
    refetchInterval: 8000,
  });

  const historyQuery = useQuery({
    queryKey: ['query-history'],
    queryFn: () => apiFetch<QueryHistoryEntry[]>('/queries/history?limit=12'),
    refetchInterval: 4000,
  });

  if (metricsQuery.isLoading) {
    return (
      <div className="space-y-6">
        <div className="grid grid-cols-1 gap-4 md:grid-cols-2 xl:grid-cols-4">
          {[1, 2, 3, 4].map((i) => (
            <div key={i} className="h-28 animate-pulse rounded-xl border border-slate-800 bg-[#12151B]" />
          ))}
        </div>
        <div className="h-64 animate-pulse rounded-xl border border-slate-800 bg-[#12151B]" />
      </div>
    );
  }

  if (metricsQuery.isError) {
    return (
      <div className="rounded-xl border border-red-500/30 bg-red-500/10 p-6 text-sm text-red-300">
        Failed to load JupiDB telemetry:{' '}
        {metricsQuery.error instanceof Error ? metricsQuery.error.message : 'Unknown error'}
      </div>
    );
  }

  const m = metricsQuery.data!;
  const bp = m.bufferPool;
  const wal = m.wal;
  const hitPct = (bp.hitRatio * 100).toFixed(1);
  const poolUsagePct = bp.capacity > 0 ? Math.round((bp.usedFrames / bp.capacity) * 100) : 0;

  return (
    <div className="space-y-6">
      {/* Header action strip */}
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="text-xl font-semibold text-slate-100">Engine Overview</h1>
          <p className="mt-1 text-xs text-slate-400 tabular-nums">
            Database {m.database} · Engine v{m.engineVersion} · Uptime {formatUptime(m.uptimeMs)} ·
            TCP Wire Port {m.wirePort > 0 ? m.wirePort : 'Disabled'}
          </p>
        </div>
        <div className="flex items-center gap-3">
          <button
            type="button"
            onClick={() => {
              metricsQuery.refetch();
              dbsQuery.refetch();
              historyQuery.refetch();
            }}
            className="inline-flex items-center gap-2 rounded-lg border border-slate-700 bg-[#12151B] px-3.5 py-2 text-xs font-medium text-slate-200 transition-colors hover:bg-slate-800 whitespace-nowrap shrink-0"
          >
            <RefreshCw className="h-3.5 w-3.5" />
            Refresh
          </button>
          <button
            type="button"
            onClick={() => setActiveView('sql')}
            className="inline-flex items-center gap-2 rounded-lg bg-amber-500 px-4 py-2 text-xs font-semibold text-slate-950 transition-colors hover:bg-amber-400 whitespace-nowrap shrink-0"
          >
            <Terminal className="h-3.5 w-3.5" />
            Open SQL Workspace
          </button>
        </div>
      </div>

      {/* 4-column KPI strip */}
      <div className="grid grid-cols-1 gap-4 md:grid-cols-2 xl:grid-cols-4">
        <div className="rounded-xl border border-slate-800 bg-[#12151B] p-5">
          <div className="flex items-center justify-between text-xs text-slate-400">
            <span>Buffer Pool Hit Ratio</span>
            <Layers className="h-4 w-4 text-slate-500" />
          </div>
          <div className="mt-2 font-mono text-2xl font-semibold text-slate-100 tabular-nums">
            {hitPct}%
          </div>
          <div className="mt-2 text-xs text-slate-400 tabular-nums">
            {bp.usedFrames}/{bp.capacity} frames ({poolUsagePct}%) · {bp.dirtyFrames} dirty
          </div>
        </div>

        <div className="rounded-xl border border-slate-800 bg-[#12151B] p-5">
          <div className="flex items-center justify-between text-xs text-slate-400">
            <span>Write-Ahead Log LSN</span>
            <HardDrive className="h-4 w-4 text-slate-500" />
          </div>
          <div className="mt-2 font-mono text-2xl font-semibold text-slate-100 tabular-nums">
            {wal.currentLsn}
          </div>
          <div className="mt-2 text-xs text-slate-400 tabular-nums">
            Checkpoint LSN {wal.lastCheckpointLsn} · {wal.segmentCount} segment(s) ·{' '}
            {formatBytes(wal.totalWalBytes)}
          </div>
        </div>

        <div className="rounded-xl border border-slate-800 bg-[#12151B] p-5">
          <div className="flex items-center justify-between text-xs text-slate-400">
            <span>Active Concurrency</span>
            <Activity className="h-4 w-4 text-slate-500" />
          </div>
          <div className="mt-2 font-mono text-2xl font-semibold text-slate-100 tabular-nums">
            {m.activeTransactions} TX / {m.activeLocks} Locks
          </div>
          <div className="mt-2 text-xs text-slate-400 tabular-nums">
            {m.activeSessions} session(s) · {m.deadlockCount} deadlock event(s)
          </div>
        </div>

        <div className="rounded-xl border border-slate-800 bg-[#12151B] p-5">
          <div className="flex items-center justify-between text-xs text-slate-400">
            <span>Storage Footprint</span>
            <Database className="h-4 w-4 text-slate-500" />
          </div>
          <div className="mt-2 font-mono text-2xl font-semibold text-slate-100 tabular-nums">
            {formatBytes(m.databaseSizeBytes)}
          </div>
          <div className="mt-2 text-xs text-slate-400 tabular-nums">
            {m.tableCount} table(s) · {bp.totalDiskPages} pages · Avg {formatDuration(m.avgQueryLatencyMs)}
          </div>
        </div>
      </div>

      {/* Databases + Recent Query Execution */}
      <div className="grid grid-cols-1 gap-6 lg:grid-cols-5">
        <section className="rounded-xl border border-slate-800 bg-[#12151B] p-5 lg:col-span-2">
          <div className="flex items-center justify-between">
            <h2 className="text-sm font-semibold text-slate-100">Mounted Databases</h2>
            <button
              type="button"
              onClick={() => setActiveView('explorer')}
              className="text-xs font-medium text-amber-400 hover:text-amber-300"
            >
              Manage Schemas
            </button>
          </div>
          <div className="mt-4 divide-y divide-slate-800/80">
            {(dbsQuery.data ?? []).map((db) => {
              const selected = db.name === activeDb;
              return (
                <div
                  key={db.name}
                  className="flex items-center justify-between py-3 text-sm"
                >
                  <div>
                    <button
                      type="button"
                      onClick={() => setActiveDatabase(db.name)}
                      className={`font-mono font-medium transition-colors ${
                        selected ? 'text-amber-400' : 'text-slate-200 hover:text-amber-300'
                      }`}
                    >
                      {db.name}
                    </button>
                    <p className="text-xs text-slate-400 tabular-nums">
                      {db.tableCount} tables · {db.totalPages} pages · LSN {db.currentLsn}
                    </p>
                  </div>
                  <span className="font-mono text-xs text-slate-300 tabular-nums">
                    {formatBytes(db.sizeBytes)}
                  </span>
                </div>
              );
            })}
            {(dbsQuery.data ?? []).length === 0 && (
              <p className="py-6 text-center text-xs text-slate-500">No mounted databases found.</p>
            )}
          </div>
        </section>

        <section className="rounded-xl border border-slate-800 bg-[#12151B] p-5 lg:col-span-3">
          <div className="flex items-center justify-between">
            <h2 className="text-sm font-semibold text-slate-100">Recent SQL Executions</h2>
            <button
              type="button"
              onClick={() => setActiveView('sql')}
              className="text-xs font-medium text-amber-400 hover:text-amber-300"
            >
              Run Query
            </button>
          </div>
          <div className="mt-4 overflow-x-auto">
            {(historyQuery.data ?? []).length === 0 ? (
              <div className="py-10 text-center">
                <p className="text-sm text-slate-400">No SQL statements executed yet.</p>
                <button
                  type="button"
                  onClick={() => setActiveView('sql')}
                  className="mt-3 rounded-lg border border-slate-700 px-3.5 py-2 text-xs font-medium text-slate-200 hover:bg-slate-800"
                >
                  Open SQL Console
                </button>
              </div>
            ) : (
              <table className="w-full text-left text-xs">
                <thead>
                  <tr className="border-b border-slate-800 text-slate-400">
                    <th className="pb-2.5 pr-4 font-medium">Statement</th>
                    <th className="pb-2.5 pr-4 font-medium">Database</th>
                    <th className="pb-2.5 pr-4 font-medium">Status</th>
                    <th className="pb-2.5 text-right font-medium">Duration</th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-slate-800/70">
                  {(historyQuery.data ?? []).map((entry) => (
                    <tr key={entry.id} className="hover:bg-slate-800/30">
                      <td className="max-w-xs truncate py-2.5 pr-4 font-mono text-slate-200">
                        {entry.sql}
                      </td>
                      <td className="py-2.5 pr-4 font-mono text-slate-400">{entry.database}</td>
                      <td
                        className={`py-2.5 pr-4 font-medium ${
                          entry.success ? 'text-emerald-400' : 'text-red-400'
                        }`}
                      >
                        {entry.success ? 'OK' : 'Error'}
                      </td>
                      <td className="py-2.5 text-right font-mono text-slate-300 tabular-nums">
                        {formatDuration(entry.durationMs)}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            )}
          </div>
        </section>
      </div>
    </div>
  );
}
