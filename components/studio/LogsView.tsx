'use client';

import React, { useEffect, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { RefreshCw, Radio } from 'lucide-react';
import { apiFetch } from '@/lib/api-client';
import type { LogEntry } from '@/lib/schemas';
import { useStudioStore } from '@/lib/store';

export function LogsView() {
  const queryClient = useQueryClient();
  const token = useStudioStore((s) => s.auth?.token);
  const [levelFilter, setLevelFilter] = useState<string>('');
  const [categoryFilter, setCategoryFilter] = useState<string>('');
  const [streaming, setStreaming] = useState(true);

  const logsQuery = useQuery({
    queryKey: ['logs', levelFilter, categoryFilter],
    queryFn: () => {
      const p = new URLSearchParams({ limit: '200' });
      if (levelFilter) p.set('level', levelFilter);
      if (categoryFilter) p.set('category', categoryFilter);
      return apiFetch<LogEntry[]>(`/logs?${p.toString()}`);
    },
  });

  useEffect(() => {
    if (!streaming || !token) return;
    const controller = new AbortController();

    async function connectSse() {
      try {
        const resp = await fetch('/api/v1/logs/stream', {
          headers: { Authorization: `Bearer ${token}` },
          signal: controller.signal,
        });
        if (!resp.ok || !resp.body) return;
        const reader = resp.body.getReader();
        const decoder = new TextDecoder();
        let buffer = '';
        while (true) {
          const { done, value } = await reader.read();
          if (done) break;
          buffer += decoder.decode(value, { stream: true });
          const frames = buffer.split('\n\n');
          buffer = frames.pop() ?? '';
          for (const frame of frames) {
            if (frame.includes('data:')) {
              queryClient.invalidateQueries({ queryKey: ['logs'] });
            }
          }
        }
      } catch {
        // Closed via AbortController on unmount or toggle
      }
    }

    connectSse();
    return () => controller.abort();
  }, [streaming, token, queryClient]);

  const entries = logsQuery.data ?? [];

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="text-xl font-semibold text-slate-100">Logs &amp; Diagnostics</h1>
          <p className="mt-1 text-xs text-slate-400">
            Real-time JupiDB engine, crash recovery, SQL, lock, and security audit events.
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-2.5">
          <select
            aria-label="Filter log level"
            value={levelFilter}
            onChange={(e) => setLevelFilter(e.target.value)}
            className="rounded-lg border border-slate-700 bg-[#12151B] px-3 py-1.5 text-xs text-slate-200"
          >
            <option value="">All Levels</option>
            <option value="INFO">INFO</option>
            <option value="WARN">WARN</option>
            <option value="ERROR">ERROR</option>
          </select>

          <select
            aria-label="Filter log category"
            value={categoryFilter}
            onChange={(e) => setCategoryFilter(e.target.value)}
            className="rounded-lg border border-slate-700 bg-[#12151B] px-3 py-1.5 text-xs text-slate-200"
          >
            <option value="">All Categories</option>
            <option value="STARTUP">STARTUP</option>
            <option value="RECOVERY">RECOVERY</option>
            <option value="QUERY">QUERY</option>
            <option value="TRANSACTION">TRANSACTION</option>
            <option value="STORAGE">STORAGE</option>
            <option value="SECURITY">SECURITY</option>
            <option value="CONFIG">CONFIG</option>
          </select>

          <button
            type="button"
            onClick={() => setStreaming((s) => !s)}
            className={`inline-flex items-center gap-1.5 rounded-lg border px-3 py-1.5 text-xs font-medium transition-colors ${
              streaming
                ? 'border-amber-500/40 bg-amber-500/10 text-amber-300'
                : 'border-slate-700 bg-[#12151B] text-slate-300'
            }`}
          >
            <Radio className="h-3.5 w-3.5" />
            {streaming ? 'Live Stream On' : 'Live Stream Off'}
          </button>

          <button
            type="button"
            onClick={() => logsQuery.refetch()}
            className="inline-flex items-center gap-1.5 rounded-lg border border-slate-700 bg-[#12151B] px-3 py-1.5 text-xs font-medium text-slate-200 hover:bg-slate-800"
          >
            <RefreshCw className="h-3.5 w-3.5" />
            Refresh
          </button>
        </div>
      </div>

      <div className="rounded-xl border border-slate-800 bg-[#12151B] p-4">
        {logsQuery.isLoading ? (
          <div className="h-48 animate-pulse rounded bg-slate-800" />
        ) : entries.length === 0 ? (
          <p className="py-10 text-center text-xs text-slate-500">No log entries match the selected filters.</p>
        ) : (
          <div className="overflow-x-auto">
            <table className="w-full text-left text-xs">
              <thead>
                <tr className="border-b border-slate-800 text-slate-400">
                  <th className="pb-2 pr-4 font-medium">Time</th>
                  <th className="pb-2 pr-4 font-medium">Level</th>
                  <th className="pb-2 pr-4 font-medium">Category</th>
                  <th className="pb-2 pr-4 font-medium">Database</th>
                  <th className="pb-2 font-medium">Message</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-800/70 font-mono">
                {entries.map((e) => (
                  <tr key={e.id} className="hover:bg-slate-800/30">
                    <td className="py-2 pr-4 text-slate-400 tabular-nums whitespace-nowrap">
                      {new Date(e.timestampMs).toLocaleTimeString()}
                    </td>
                    <td
                      className={`py-2 pr-4 font-semibold ${
                        e.level === 'ERROR'
                          ? 'text-red-400'
                          : e.level === 'WARN'
                            ? 'text-amber-400'
                            : 'text-emerald-400'
                      }`}
                    >
                      {e.level}
                    </td>
                    <td className="py-2 pr-4 text-slate-300">{e.category}</td>
                    <td className="py-2 pr-4 text-slate-400">{e.database}</td>
                    <td className="py-2 text-slate-200">{e.message}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </div>
    </div>
  );
}
