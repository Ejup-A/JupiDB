'use client';

import React, { useMemo, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Layers, Plus, RefreshCw, X } from 'lucide-react';
import { apiFetch } from '@/lib/api-client';
import type { BTreeSnapshot, IndexMetadata, TableSummary } from '@/lib/schemas';
import { useStudioStore } from '@/lib/store';

export function IndexExplorerView() {
  const queryClient = useQueryClient();
  const auth = useStudioStore((s) => s.auth);
  const activeDb = useStudioStore((s) => s.activeDatabase);
  const selectedIndex = useStudioStore((s) => s.selectedIndex);
  const setSelectedIndex = useStudioStore((s) => s.setSelectedIndex);

  const [createOpen, setCreateOpen] = useState(false);
  const [newIdxName, setNewIdxName] = useState('');
  const [newIdxTable, setNewIdxTable] = useState('');
  const [newIdxColumn, setNewIdxColumn] = useState('');
  const [newIdxUnique, setNewIdxUnique] = useState(false);
  const [errMsg, setErrMsg] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const canWrite = auth?.role === 'ADMIN' || auth?.role === 'READ_WRITE';

  const indexesQuery = useQuery({
    queryKey: ['indexes', activeDb],
    queryFn: () => apiFetch<IndexMetadata[]>(`/databases/${encodeURIComponent(activeDb)}/indexes`),
  });

  const tablesQuery = useQuery({
    queryKey: ['tables', activeDb],
    queryFn: () => apiFetch<TableSummary[]>(`/databases/${encodeURIComponent(activeDb)}/tables`),
  });

  const indexes = useMemo(() => indexesQuery.data ?? [], [indexesQuery.data]);
  const current = useMemo(() => {
    if (
      selectedIndex &&
      indexes.some(
        (i) => i.tableName === selectedIndex.table && i.name === selectedIndex.index,
      )
    ) {
      return selectedIndex;
    }
    return indexes[0] ? { table: indexes[0].tableName, index: indexes[0].name } : null;
  }, [indexes, selectedIndex]);

  const treeQuery = useQuery({
    queryKey: ['btree', activeDb, current?.table, current?.index],
    enabled: Boolean(current),
    queryFn: () =>
      apiFetch<BTreeSnapshot>(
        `/databases/${encodeURIComponent(activeDb)}/tables/${encodeURIComponent(current!.table)}/indexes/${encodeURIComponent(current!.index)}/tree`,
      ),
  });

  const levels = useMemo(() => {
    const snap = treeQuery.data;
    if (!snap) return [];
    const byLevel = new Map<number, BTreeSnapshot['nodes']>();
    for (const node of snap.nodes) {
      const list = byLevel.get(node.level) ?? [];
      list.push(node);
      byLevel.set(node.level, list);
    }
    return Array.from(byLevel.entries()).sort((a, b) => a[0] - b[0]);
  }, [treeQuery.data]);

  async function handleCreateIndex(e: React.FormEvent) {
    e.preventDefault();
    setErrMsg(null);
    setBusy(true);
    try {
      await apiFetch(`/databases/${encodeURIComponent(activeDb)}/indexes`, {
        method: 'POST',
        body: JSON.stringify({
          indexName: newIdxName.trim(),
          tableName: newIdxTable,
          columns: [newIdxColumn],
          unique: newIdxUnique,
        }),
      });
      await queryClient.invalidateQueries({ queryKey: ['indexes', activeDb] });
      await queryClient.invalidateQueries({ queryKey: ['tables', activeDb] });
      setSelectedIndex({ table: newIdxTable, index: newIdxName.trim() });
      setCreateOpen(false);
      setNewIdxName('');
    } catch (err) {
      setErrMsg(err instanceof Error ? err.message : 'Failed to create index');
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="text-xl font-semibold text-slate-100">B+ Tree Index Explorer</h1>
          <p className="mt-1 text-xs text-slate-400">
            Live page-backed hierarchy, separator keys, leaf chain pointers, and fill factors.
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-2.5">
          {indexes.length > 0 && (
            <select
              aria-label="Select B+ tree index"
              value={current ? `${current.table}::${current.index}` : ''}
              onChange={(e) => {
                const [table, index] = e.target.value.split('::');
                if (table && index) setSelectedIndex({ table, index });
              }}
              className="rounded-lg border border-slate-700 bg-[#12151B] px-3 py-2 font-mono text-xs text-slate-100 focus:border-amber-500 focus:outline-none"
            >
              {indexes.map((i) => (
                <option key={`${i.tableName}::${i.name}`} value={`${i.tableName}::${i.name}`}>
                  {i.tableName}.{i.name} ({i.columnNames.join(', ')})
                </option>
              ))}
            </select>
          )}
          <button
            type="button"
            onClick={() => treeQuery.refetch()}
            className="inline-flex items-center gap-1.5 rounded-lg border border-slate-700 bg-[#12151B] px-3 py-2 text-xs font-medium text-slate-200 hover:bg-slate-800"
          >
            <RefreshCw className="h-3.5 w-3.5" />
            Refresh
          </button>
          {canWrite && (tablesQuery.data ?? []).length > 0 && (
            <button
              type="button"
              onClick={() => {
                const firstTable = tablesQuery.data![0];
                setNewIdxTable(firstTable.name);
                setNewIdxColumn(firstTable.columns[0]?.name ?? '');
                setErrMsg(null);
                setCreateOpen(true);
              }}
              className="inline-flex items-center gap-1.5 rounded-lg bg-amber-500 px-4 py-2 text-xs font-semibold text-slate-950 hover:bg-amber-400"
            >
              <Plus className="h-3.5 w-3.5" />
              Create Index
            </button>
          )}
        </div>
      </div>

      {!current ? (
        <div className="rounded-xl border border-slate-800 bg-[#12151B] p-12 text-center text-sm text-slate-400">
          No B+ tree indexes exist in <span className="font-mono text-slate-200">{activeDb}</span> yet.
        </div>
      ) : treeQuery.isLoading ? (
        <div className="h-64 animate-pulse rounded-xl border border-slate-800 bg-[#12151B]" />
      ) : treeQuery.isError ? (
        <div className="rounded-xl border border-red-500/30 bg-red-500/10 p-6 text-sm text-red-300">
          {treeQuery.error instanceof Error ? treeQuery.error.message : 'Failed to inspect index'}
        </div>
      ) : (
        treeQuery.data && (
          <div className="space-y-6">
            <div className="grid grid-cols-2 gap-4 md:grid-cols-5">
              {[
                { label: 'Root Page ID', value: `#${treeQuery.data.rootPageId}` },
                { label: 'Tree Height', value: String(treeQuery.data.height) },
                { label: 'Total Entries', value: String(treeQuery.data.totalEntries) },
                { label: 'Internal Pages', value: String(treeQuery.data.internalPages) },
                { label: 'Leaf Pages', value: String(treeQuery.data.leafPages) },
              ].map((stat) => (
                <div key={stat.label} className="rounded-xl border border-slate-800 bg-[#12151B] p-4">
                  <div className="text-xs text-slate-400">{stat.label}</div>
                  <div className="mt-1.5 font-mono text-lg font-semibold text-slate-100 tabular-nums">
                    {stat.value}
                  </div>
                </div>
              ))}
            </div>

            <div className="space-y-6 rounded-xl border border-slate-800 bg-[#12151B] p-6">
              {levels.map(([lvl, nodes]) => (
                <div key={lvl} className="space-y-3">
                  <div className="flex items-center gap-2 text-xs font-medium text-slate-400">
                    <Layers className="h-3.5 w-3.5 text-amber-400" />
                    <span>
                      Level {lvl} · {nodes[0]?.nodeType === 'INTERNAL' ? 'Internal Routing Nodes' : 'Leaf Data Nodes'}
                    </span>
                  </div>
                  <div className="grid grid-cols-1 gap-4 md:grid-cols-2 xl:grid-cols-3">
                    {nodes.map((n) => {
                      const fillPct =
                        n.capacityBytes > 0 ? Math.round((n.fillBytes / n.capacityBytes) * 100) : 0;
                      return (
                        <div
                          key={n.pageId}
                          className="rounded-lg border border-slate-800 bg-[#0B0D10] p-4 space-y-3"
                        >
                          <div className="flex items-center justify-between text-xs">
                            <span className="font-mono font-semibold text-amber-400 tabular-nums">
                              Page #{n.pageId} · {n.nodeType}
                            </span>
                            <span className="font-mono text-slate-400 tabular-nums">
                              {n.keyCount} keys · {fillPct}% full
                            </span>
                          </div>

                          <div className="flex flex-wrap gap-1.5 font-mono text-xs">
                            {n.keys.length === 0 ? (
                              <span className="text-slate-500 italic">(empty node)</span>
                            ) : (
                              n.keys.map((k, idx) => (
                                <span
                                  key={idx}
                                  className="rounded border border-slate-800 bg-[#12151B] px-2 py-0.5 text-slate-200 tabular-nums"
                                >
                                  {k}
                                </span>
                              ))
                            )}
                          </div>

                          <div className="text-[11px] font-mono text-slate-400 tabular-nums">
                            {n.nodeType === 'INTERNAL' ? (
                              <span>Children: {n.childPageIds.map((c) => `#${c}`).join(', ')}</span>
                            ) : (
                              <span>
                                Prev: {n.prevLeafPageId >= 0 ? `#${n.prevLeafPageId}` : '∅'} · Next:{' '}
                                {n.nextLeafPageId >= 0 ? `#${n.nextLeafPageId}` : '∅'}
                              </span>
                            )}
                          </div>
                        </div>
                      );
                    })}
                  </div>
                </div>
              ))}
            </div>
          </div>
        )
      )}

      {createOpen && (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/70 p-4" role="dialog" aria-modal="true">
          <form onSubmit={handleCreateIndex} className="w-full max-w-md rounded-xl border border-slate-800 bg-[#12151B] p-6">
            <div className="flex items-center justify-between">
              <h2 className="text-base font-semibold text-slate-100">Create B+ Tree Index</h2>
              <button type="button" onClick={() => setCreateOpen(false)} aria-label="Close modal" className="text-slate-400 hover:text-slate-200">
                <X className="h-4 w-4" />
              </button>
            </div>

            <div className="mt-4 space-y-3">
              <div>
                <label htmlFor="idx-name" className="block text-xs font-medium text-slate-300">Index Name</label>
                <input
                  id="idx-name"
                  value={newIdxName}
                  onChange={(e) => setNewIdxName(e.target.value)}
                  required
                  placeholder="idx_users_email"
                  className="mt-1 w-full rounded-lg border border-slate-700 bg-[#0B0D10] px-3 py-2 font-mono text-xs text-slate-100"
                />
              </div>
              <div>
                <label htmlFor="idx-table" className="block text-xs font-medium text-slate-300">Table</label>
                <select
                  id="idx-table"
                  value={newIdxTable}
                  onChange={(e) => {
                    const tbl = (tablesQuery.data ?? []).find((t) => t.name === e.target.value);
                    setNewIdxTable(e.target.value);
                    setNewIdxColumn(tbl?.columns[0]?.name ?? '');
                  }}
                  className="mt-1 w-full rounded-lg border border-slate-700 bg-[#0B0D10] px-3 py-2 font-mono text-xs text-slate-100"
                >
                  {(tablesQuery.data ?? []).map((t) => (
                    <option key={t.name} value={t.name}>{t.name}</option>
                  ))}
                </select>
              </div>
              <div>
                <label htmlFor="idx-col" className="block text-xs font-medium text-slate-300">Column</label>
                <select
                  id="idx-col"
                  value={newIdxColumn}
                  onChange={(e) => setNewIdxColumn(e.target.value)}
                  className="mt-1 w-full rounded-lg border border-slate-700 bg-[#0B0D10] px-3 py-2 font-mono text-xs text-slate-100"
                >
                  {((tablesQuery.data ?? []).find((t) => t.name === newIdxTable)?.columns ?? []).map((c) => (
                    <option key={c.name} value={c.name}>{c.name}</option>
                  ))}
                </select>
              </div>
              <label className="flex items-center gap-2 text-xs text-slate-300">
                <input
                  type="checkbox"
                  checked={newIdxUnique}
                  onChange={(e) => setNewIdxUnique(e.target.checked)}
                />
                Enforce UNIQUE constraint
              </label>
            </div>

            {errMsg && (
              <div role="alert" className="mt-4 rounded-lg border border-red-500/30 bg-red-500/10 p-3 text-xs text-red-300">
                {errMsg}
              </div>
            )}

            <div className="mt-6 flex justify-end gap-3">
              <button type="button" onClick={() => setCreateOpen(false)} className="rounded-lg border border-slate-700 px-4 py-2 text-xs font-medium text-slate-300">
                Cancel
              </button>
              <button type="submit" disabled={busy} className="rounded-lg bg-amber-500 px-4 py-2 text-xs font-semibold text-slate-950 hover:bg-amber-400">
                {busy ? 'Building...' : 'Build Index'}
              </button>
            </div>
          </form>
        </div>
      )}
    </div>
  );
}
