'use client';

import React, { useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Database, Table2, Plus, Trash2, Eye, Layers, X } from 'lucide-react';
import { apiFetch } from '@/lib/api-client';
import type { DatabaseSummary, TableSummary } from '@/lib/schemas';
import { useStudioStore } from '@/lib/store';
import { formatBytes } from '@/lib/studio-utils';
import { ConfirmDialog } from './ConfirmDialog';

interface ColumnDraft {
  name: string;
  type: string;
  nullable: boolean;
  primaryKey: boolean;
  unique: boolean;
  defaultValue: string;
}

export function ExplorerView() {
  const queryClient = useQueryClient();
  const auth = useStudioStore((s) => s.auth);
  const activeDb = useStudioStore((s) => s.activeDatabase);
  const setActiveDatabase = useStudioStore((s) => s.setActiveDatabase);
  const setActiveView = useStudioStore((s) => s.setActiveView);
  const setSelectedTable = useStudioStore((s) => s.setSelectedTable);
  const setSelectedIndex = useStudioStore((s) => s.setSelectedIndex);

  const [focusedTable, setFocusedTable] = useState<string | null>(null);
  const [newDbOpen, setNewDbOpen] = useState(false);
  const [newDbName, setNewDbName] = useState('');
  const [newTableOpen, setNewTableOpen] = useState(false);
  const [newTableName, setNewTableName] = useState('');
  const [columnsDraft, setColumnsDraft] = useState<ColumnDraft[]>([
    { name: 'id', type: 'BIGINT', nullable: false, primaryKey: true, unique: false, defaultValue: '' },
    { name: 'name', type: 'VARCHAR', nullable: false, primaryKey: false, unique: false, defaultValue: '' },
  ]);
  const [actionError, setActionError] = useState<string | null>(null);
  const [dropTarget, setDropTarget] = useState<{ kind: 'db' | 'table'; name: string } | null>(null);
  const [busy, setBusy] = useState(false);

  const canAdmin = auth?.role === 'ADMIN';
  const canWrite = auth?.role === 'ADMIN' || auth?.role === 'READ_WRITE';

  const dbsQuery = useQuery({
    queryKey: ['databases'],
    queryFn: () => apiFetch<DatabaseSummary[]>('/databases'),
  });

  const tablesQuery = useQuery({
    queryKey: ['tables', activeDb],
    queryFn: () => apiFetch<TableSummary[]>(`/databases/${encodeURIComponent(activeDb)}/tables`),
  });

  const tables = tablesQuery.data ?? [];
  const selectedMeta =
    tables.find((t) => t.name === focusedTable) ?? (tables.length > 0 ? tables[0] : null);

  async function handleCreateDb(e: React.FormEvent) {
    e.preventDefault();
    setActionError(null);
    setBusy(true);
    try {
      await apiFetch('/databases', {
        method: 'POST',
        body: JSON.stringify({ name: newDbName.trim() }),
      });
      await queryClient.invalidateQueries({ queryKey: ['databases'] });
      setActiveDatabase(newDbName.trim().toLowerCase());
      setNewDbName('');
      setNewDbOpen(false);
    } catch (err) {
      setActionError(err instanceof Error ? err.message : 'Failed to create database');
    } finally {
      setBusy(false);
    }
  }

  async function handleCreateTable(e: React.FormEvent) {
    e.preventDefault();
    setActionError(null);
    setBusy(true);
    try {
      await apiFetch(`/databases/${encodeURIComponent(activeDb)}/tables`, {
        method: 'POST',
        body: JSON.stringify({
          name: newTableName.trim(),
          columns: columnsDraft.map((c) => ({
            name: c.name.trim(),
            type: c.type,
            nullable: c.nullable,
            primaryKey: c.primaryKey,
            unique: c.unique,
            defaultValue: c.defaultValue.trim() || null,
          })),
        }),
      });
      await queryClient.invalidateQueries({ queryKey: ['tables', activeDb] });
      await queryClient.invalidateQueries({ queryKey: ['databases'] });
      setFocusedTable(newTableName.trim().toLowerCase());
      setNewTableName('');
      setNewTableOpen(false);
    } catch (err) {
      setActionError(err instanceof Error ? err.message : 'Failed to create table');
    } finally {
      setBusy(false);
    }
  }

  async function confirmDrop() {
    if (!dropTarget) return;
    setBusy(true);
    setActionError(null);
    try {
      if (dropTarget.kind === 'db') {
        await apiFetch(`/databases/${encodeURIComponent(dropTarget.name)}`, { method: 'DELETE' });
        await queryClient.invalidateQueries({ queryKey: ['databases'] });
        if (activeDb === dropTarget.name) setActiveDatabase('default');
      } else {
        await apiFetch(
          `/databases/${encodeURIComponent(activeDb)}/tables/${encodeURIComponent(dropTarget.name)}`,
          { method: 'DELETE' },
        );
        await queryClient.invalidateQueries({ queryKey: ['tables', activeDb] });
        await queryClient.invalidateQueries({ queryKey: ['databases'] });
        if (focusedTable === dropTarget.name) setFocusedTable(null);
      }
      setDropTarget(null);
    } catch (err) {
      setActionError(err instanceof Error ? err.message : 'Drop operation failed');
      setDropTarget(null);
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="text-xl font-semibold text-slate-100">Database Explorer</h1>
          <p className="mt-1 text-xs text-slate-400">
            Active database: <span className="font-mono text-slate-200">{activeDb}</span> ·{' '}
            {tables.length} table(s)
          </p>
        </div>
        <div className="flex items-center gap-2.5">
          {canAdmin && (
            <button
              type="button"
              onClick={() => {
                setActionError(null);
                setNewDbOpen(true);
              }}
              className="inline-flex items-center gap-1.5 rounded-lg border border-slate-700 bg-[#12151B] px-3.5 py-2 text-xs font-medium text-slate-200 hover:bg-slate-800 whitespace-nowrap shrink-0"
            >
              <Plus className="h-3.5 w-3.5" />
              New Database
            </button>
          )}
          {canWrite && (
            <button
              type="button"
              onClick={() => {
                setActionError(null);
                setNewTableOpen(true);
              }}
              className="inline-flex items-center gap-1.5 rounded-lg bg-amber-500 px-4 py-2 text-xs font-semibold text-slate-950 hover:bg-amber-400 whitespace-nowrap shrink-0"
            >
              <Plus className="h-3.5 w-3.5" />
              Create Table
            </button>
          )}
        </div>
      </div>

      {actionError && (
        <div role="alert" className="rounded-xl border border-red-500/30 bg-red-500/10 p-4 text-xs text-red-300">
          {actionError}
        </div>
      )}

      <div className="grid grid-cols-1 gap-6 lg:grid-cols-12">
        {/* Databases + Tables Column */}
        <div className="space-y-6 lg:col-span-4">
          <section className="rounded-xl border border-slate-800 bg-[#12151B] p-4">
            <h2 className="text-xs font-semibold text-slate-300">Databases</h2>
            <div className="mt-3 divide-y divide-slate-800/70">
              {(dbsQuery.data ?? []).map((db) => (
                <div key={db.name} className="flex items-center justify-between py-2.5 text-xs">
                  <button
                    type="button"
                    onClick={() => setActiveDatabase(db.name)}
                    className={`inline-flex items-center gap-2 font-mono font-medium ${
                      db.name === activeDb ? 'text-amber-400' : 'text-slate-200 hover:text-amber-300'
                    }`}
                  >
                    <Database className="h-3.5 w-3.5" />
                    {db.name}
                  </button>
                  <div className="flex items-center gap-3">
                    <span className="font-mono text-slate-400 tabular-nums">
                      {formatBytes(db.sizeBytes)}
                    </span>
                    {canAdmin && db.name !== 'default' && (
                      <button
                        type="button"
                        onClick={() => setDropTarget({ kind: 'db', name: db.name })}
                        aria-label={`Drop database ${db.name}`}
                        className="text-slate-500 hover:text-red-400"
                      >
                        <Trash2 className="h-3.5 w-3.5" />
                      </button>
                    )}
                  </div>
                </div>
              ))}
            </div>
          </section>

          <section className="rounded-xl border border-slate-800 bg-[#12151B] p-4">
            <h2 className="text-xs font-semibold text-slate-300">Tables in {activeDb}</h2>
            {tablesQuery.isLoading ? (
              <div className="mt-3 space-y-2">
                {[1, 2, 3].map((i) => (
                  <div key={i} className="h-9 animate-pulse rounded bg-slate-800" />
                ))}
              </div>
            ) : tables.length === 0 ? (
              <div className="py-8 text-center">
                <p className="text-xs text-slate-400">No tables in this database yet.</p>
                {canWrite && (
                  <button
                    type="button"
                    onClick={() => setNewTableOpen(true)}
                    className="mt-3 rounded-lg border border-slate-700 px-3 py-1.5 text-xs font-medium text-slate-200 hover:bg-slate-800"
                  >
                    Create First Table
                  </button>
                )}
              </div>
            ) : (
              <div className="mt-3 divide-y divide-slate-800/70">
                {tables.map((t) => {
                  const selected = selectedMeta?.name === t.name;
                  return (
                    <div key={t.name} className="flex items-center justify-between py-2.5 text-xs">
                      <button
                        type="button"
                        onClick={() => setFocusedTable(t.name)}
                        className={`inline-flex items-center gap-2 font-mono font-medium ${
                          selected ? 'text-amber-400' : 'text-slate-200 hover:text-amber-300'
                        }`}
                      >
                        <Table2 className="h-3.5 w-3.5" />
                        {t.name}
                      </button>
                      <span className="font-mono text-slate-400 tabular-nums">
                        {t.rowCount} rows
                      </span>
                    </div>
                  );
                })}
              </div>
            )}
          </section>
        </div>

        {/* Selected Table Schema & Indexes */}
        <div className="rounded-xl border border-slate-800 bg-[#12151B] p-6 lg:col-span-8">
          {!selectedMeta ? (
            <div className="py-16 text-center text-sm text-slate-500">
              Select or create a table to inspect its columns, constraints, and B+ tree indexes.
            </div>
          ) : (
            <div className="space-y-6">
              <div className="flex flex-wrap items-center justify-between gap-4 border-b border-slate-800 pb-4">
                <div>
                  <h2 className="font-mono text-lg font-semibold text-slate-100">
                    {selectedMeta.name}
                  </h2>
                  <p className="mt-1 text-xs text-slate-400 tabular-nums">
                    {selectedMeta.rowCount} estimated rows · Schema v{selectedMeta.schemaVersion} ·
                    Heap pages #{selectedMeta.firstHeapPageId} → #{selectedMeta.lastHeapPageId}
                  </p>
                </div>
                <div className="flex items-center gap-2.5">
                  <button
                    type="button"
                    onClick={() => {
                      setSelectedTable(selectedMeta.name);
                      setActiveView('browser');
                    }}
                    className="inline-flex items-center gap-1.5 rounded-lg border border-slate-700 px-3 py-1.5 text-xs font-medium text-slate-200 hover:bg-slate-800"
                  >
                    <Eye className="h-3.5 w-3.5" />
                    Browse Data
                  </button>
                  {canWrite && (
                    <button
                      type="button"
                      onClick={() => setDropTarget({ kind: 'table', name: selectedMeta.name })}
                      aria-label={`Drop table ${selectedMeta.name}`}
                      className="inline-flex items-center gap-1.5 rounded-lg border border-red-500/30 bg-red-500/10 px-3 py-1.5 text-xs font-medium text-red-300 hover:bg-red-500/20"
                    >
                      <Trash2 className="h-3.5 w-3.5" />
                      Drop Table
                    </button>
                  )}
                </div>
              </div>

              <div>
                <h3 className="text-xs font-semibold text-slate-300">Columns</h3>
                <div className="mt-3 overflow-x-auto">
                  <table className="w-full text-left text-xs">
                    <thead>
                      <tr className="border-b border-slate-800 text-slate-400">
                        <th className="pb-2 pr-4 font-medium">Name</th>
                        <th className="pb-2 pr-4 font-medium">Type</th>
                        <th className="pb-2 pr-4 font-medium">Nullability</th>
                        <th className="pb-2 pr-4 font-medium">Constraints</th>
                        <th className="pb-2 font-medium">Default</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-slate-800/70 font-mono">
                      {selectedMeta.columns.map((col) => {
                        const constraints = [
                          col.primaryKey ? 'PRIMARY KEY' : null,
                          col.unique && !col.primaryKey ? 'UNIQUE' : null,
                        ]
                          .filter(Boolean)
                          .join(' · ');
                        return (
                          <tr key={col.name}>
                            <td className="py-2.5 pr-4 font-medium text-slate-100">{col.name}</td>
                            <td className="py-2.5 pr-4 text-amber-300">{col.type}</td>
                            <td className="py-2.5 pr-4 text-slate-400">
                              {col.nullable ? 'NULL' : 'NOT NULL'}
                            </td>
                            <td className="py-2.5 pr-4 text-slate-300">{constraints || '—'}</td>
                            <td className="py-2.5 text-slate-400">{col.defaultValue ?? '—'}</td>
                          </tr>
                        );
                      })}
                    </tbody>
                  </table>
                </div>
              </div>

              <div>
                <h3 className="text-xs font-semibold text-slate-300">B+ Tree Indexes</h3>
                {selectedMeta.indexes.length === 0 ? (
                  <p className="mt-2 text-xs text-slate-500">No indexes attached to this table.</p>
                ) : (
                  <div className="mt-3 divide-y divide-slate-800/70">
                    {selectedMeta.indexes.map((idx) => (
                      <div key={idx.name} className="flex items-center justify-between py-2.5 text-xs">
                        <div>
                          <span className="font-mono font-medium text-slate-100">{idx.name}</span>
                          <span className="ml-2 text-slate-400">
                            ({idx.columnNames.join(', ')}) ·{' '}
                            {idx.primaryKey ? 'Primary Key' : idx.unique ? 'Unique' : 'Non-Unique'} ·
                            Root Page #{idx.rootPageId}
                          </span>
                        </div>
                        <button
                          type="button"
                          onClick={() => {
                            setSelectedIndex({ table: selectedMeta.name, index: idx.name });
                            setActiveView('indexes');
                          }}
                          className="inline-flex items-center gap-1.5 font-medium text-amber-400 hover:text-amber-300"
                        >
                          <Layers className="h-3.5 w-3.5" />
                          Inspect Tree
                        </button>
                      </div>
                    ))}
                  </div>
                )}
              </div>
            </div>
          )}
        </div>
      </div>

      {/* Create Database Modal */}
      {newDbOpen && (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/70 p-4" role="dialog" aria-modal="true">
          <form onSubmit={handleCreateDb} className="w-full max-w-md rounded-xl border border-slate-800 bg-[#12151B] p-6">
            <div className="flex items-center justify-between">
              <h2 className="text-base font-semibold text-slate-100">Create Database</h2>
              <button type="button" onClick={() => setNewDbOpen(false)} aria-label="Close modal" className="text-slate-400 hover:text-slate-200">
                <X className="h-4 w-4" />
              </button>
            </div>
            <div className="mt-4">
              <label htmlFor="new-db-name" className="block text-xs font-medium text-slate-300">
                Database Name
              </label>
              <input
                id="new-db-name"
                value={newDbName}
                onChange={(e) => setNewDbName(e.target.value)}
                required
                placeholder="analytics"
                className="mt-1.5 w-full rounded-lg border border-slate-700 bg-[#0B0D10] px-3 py-2 font-mono text-sm text-slate-100 focus:border-amber-500 focus:outline-none"
              />
            </div>
            <div className="mt-6 flex justify-end gap-3">
              <button type="button" onClick={() => setNewDbOpen(false)} className="rounded-lg border border-slate-700 px-4 py-2 text-xs font-medium text-slate-300">
                Cancel
              </button>
              <button type="submit" disabled={busy} className="rounded-lg bg-amber-500 px-4 py-2 text-xs font-semibold text-slate-950 hover:bg-amber-400">
                {busy ? 'Creating...' : 'Create Database'}
              </button>
            </div>
          </form>
        </div>
      )}

      {/* Create Table Modal */}
      {newTableOpen && (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/70 p-4" role="dialog" aria-modal="true">
          <form onSubmit={handleCreateTable} className="w-full max-w-2xl rounded-xl border border-slate-800 bg-[#12151B] p-6">
            <div className="flex items-center justify-between">
              <h2 className="text-base font-semibold text-slate-100">Create Table in {activeDb}</h2>
              <button type="button" onClick={() => setNewTableOpen(false)} aria-label="Close modal" className="text-slate-400 hover:text-slate-200">
                <X className="h-4 w-4" />
              </button>
            </div>

            <div className="mt-4">
              <label htmlFor="new-table-name" className="block text-xs font-medium text-slate-300">
                Table Name
              </label>
              <input
                id="new-table-name"
                value={newTableName}
                onChange={(e) => setNewTableName(e.target.value)}
                required
                placeholder="users"
                className="mt-1.5 w-full rounded-lg border border-slate-700 bg-[#0B0D10] px-3 py-2 font-mono text-sm text-slate-100 focus:border-amber-500 focus:outline-none"
              />
            </div>

            <div className="mt-5 space-y-2.5">
              <div className="flex items-center justify-between">
                <span className="text-xs font-medium text-slate-300">Columns</span>
                <button
                  type="button"
                  onClick={() =>
                    setColumnsDraft((prev) => [
                      ...prev,
                      { name: '', type: 'VARCHAR', nullable: true, primaryKey: false, unique: false, defaultValue: '' },
                    ])
                  }
                  className="text-xs font-medium text-amber-400 hover:text-amber-300"
                >
                  + Add Column
                </button>
              </div>
              {columnsDraft.map((col, idx) => (
                <div key={idx} className="grid grid-cols-12 items-center gap-2">
                  <input
                    aria-label={`Column ${idx + 1} name`}
                    placeholder="column_name"
                    value={col.name}
                    required
                    onChange={(e) =>
                      setColumnsDraft((prev) =>
                        prev.map((c, i) => (i === idx ? { ...c, name: e.target.value } : c)),
                      )
                    }
                    className="col-span-4 rounded-lg border border-slate-700 bg-[#0B0D10] px-2.5 py-1.5 font-mono text-xs text-slate-100"
                  />
                  <select
                    aria-label={`Column ${idx + 1} type`}
                    value={col.type}
                    onChange={(e) =>
                      setColumnsDraft((prev) =>
                        prev.map((c, i) => (i === idx ? { ...c, type: e.target.value } : c)),
                      )
                    }
                    className="col-span-3 rounded-lg border border-slate-700 bg-[#0B0D10] px-2 py-1.5 font-mono text-xs text-slate-100"
                  >
                    <option value="BIGINT">BIGINT</option>
                    <option value="INT">INT</option>
                    <option value="DOUBLE">DOUBLE</option>
                    <option value="VARCHAR">VARCHAR</option>
                    <option value="BOOLEAN">BOOLEAN</option>
                    <option value="TIMESTAMP">TIMESTAMP</option>
                  </select>
                  <label className="col-span-2 flex items-center gap-1 text-xs text-slate-300">
                    <input
                      type="checkbox"
                      checked={col.primaryKey}
                      onChange={(e) =>
                        setColumnsDraft((prev) =>
                          prev.map((c, i) =>
                            i === idx
                              ? { ...c, primaryKey: e.target.checked, nullable: e.target.checked ? false : c.nullable }
                              : c,
                          ),
                        )
                      }
                    />
                    PK
                  </label>
                  <label className="col-span-2 flex items-center gap-1 text-xs text-slate-300">
                    <input
                      type="checkbox"
                      checked={!col.nullable}
                      disabled={col.primaryKey}
                      onChange={(e) =>
                        setColumnsDraft((prev) =>
                          prev.map((c, i) => (i === idx ? { ...c, nullable: !e.target.checked } : c)),
                        )
                      }
                    />
                    Not Null
                  </label>
                  {columnsDraft.length > 1 && (
                    <button
                      type="button"
                      onClick={() => setColumnsDraft((prev) => prev.filter((_, i) => i !== idx))}
                      aria-label={`Remove column ${idx + 1}`}
                      className="col-span-1 text-slate-500 hover:text-red-400"
                    >
                      <Trash2 className="h-3.5 w-3.5" />
                    </button>
                  )}
                </div>
              ))}
            </div>

            <div className="mt-6 flex justify-end gap-3">
              <button type="button" onClick={() => setNewTableOpen(false)} className="rounded-lg border border-slate-700 px-4 py-2 text-xs font-medium text-slate-300">
                Cancel
              </button>
              <button type="submit" disabled={busy} className="rounded-lg bg-amber-500 px-4 py-2 text-xs font-semibold text-slate-950 hover:bg-amber-400">
                {busy ? 'Creating...' : 'Create Table'}
              </button>
            </div>
          </form>
        </div>
      )}

      <ConfirmDialog
        open={dropTarget != null}
        title={dropTarget?.kind === 'db' ? `Drop database "${dropTarget.name}"?` : `Drop table "${dropTarget?.name}"?`}
        description="This permanently removes the catalog entry and stored data pages from disk."
        confirmLabel="Drop Permanently"
        destructive
        pending={busy}
        onConfirm={confirmDrop}
        onCancel={() => setDropTarget(null)}
      />
    </div>
  );
}
