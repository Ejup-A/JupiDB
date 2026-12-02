'use client';

import React, { useMemo, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Plus, Pencil, Trash2, Search, ChevronLeft, ChevronRight, X } from 'lucide-react';
import { apiFetch } from '@/lib/api-client';
import type { TableSummary } from '@/lib/schemas';
import { useStudioStore } from '@/lib/store';
import { coerceCellInput } from '@/lib/studio-utils';
import { ConfirmDialog } from './ConfirmDialog';

interface RowsResponse {
  table: string;
  columns: Array<{ name: string; type: string; nullable: boolean; primaryKey: boolean; unique: boolean }>;
  rows: Array<Record<string, unknown>>;
  totalRows: number;
  page: number;
  pageSize: number;
  totalPages: number;
}

export function DataBrowserView() {
  const queryClient = useQueryClient();
  const auth = useStudioStore((s) => s.auth);
  const activeDb = useStudioStore((s) => s.activeDatabase);
  const selectedTable = useStudioStore((s) => s.selectedTable);
  const setSelectedTable = useStudioStore((s) => s.setSelectedTable);

  const [page, setPage] = useState(0);
  const [search, setSearch] = useState('');
  const [sortBy, setSortBy] = useState<string>('');
  const [sortDir, setSortDir] = useState<'asc' | 'desc'>('asc');

  const [modalMode, setModalMode] = useState<'insert' | 'edit' | null>(null);
  const [editingOriginal, setEditingOriginal] = useState<Record<string, unknown> | null>(null);
  const [formValues, setFormValues] = useState<Record<string, string>>({});
  const [deleteTarget, setDeleteTarget] = useState<Record<string, unknown> | null>(null);
  const [formError, setFormError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const canWrite = auth?.role === 'ADMIN' || auth?.role === 'READ_WRITE';

  const tablesQuery = useQuery({
    queryKey: ['tables', activeDb],
    queryFn: () => apiFetch<TableSummary[]>(`/databases/${encodeURIComponent(activeDb)}/tables`),
  });

  const tables = useMemo(() => tablesQuery.data ?? [], [tablesQuery.data]);
  const activeTable = useMemo(() => {
    if (selectedTable && tables.some((t) => t.name === selectedTable)) return selectedTable;
    return tables[0]?.name ?? null;
  }, [selectedTable, tables]);

  const rowsQuery = useQuery({
    queryKey: ['rows', activeDb, activeTable, page, search, sortBy, sortDir],
    enabled: Boolean(activeTable),
    queryFn: () => {
      const params = new URLSearchParams({
        page: String(page),
        pageSize: '25',
        sortDir,
      });
      if (sortBy) params.set('sortBy', sortBy);
      if (search.trim()) params.set('search', search.trim());
      return apiFetch<RowsResponse>(
        `/databases/${encodeURIComponent(activeDb)}/tables/${encodeURIComponent(activeTable!)}/rows?${params}`,
      );
    },
  });

  const data = rowsQuery.data;

  function buildKeyCriteria(row: Record<string, unknown>): Record<string, unknown> {
    if (!data) return {};
    const pkCols = data.columns.filter((c) => c.primaryKey).map((c) => c.name);
    const keyCols = pkCols.length > 0 ? pkCols : data.columns.map((c) => c.name);
    return Object.fromEntries(keyCols.map((k) => [k, row[k] ?? null]));
  }

  function openInsertModal() {
    if (!data) return;
    const init: Record<string, string> = {};
    for (const c of data.columns) init[c.name] = '';
    setFormValues(init);
    setEditingOriginal(null);
    setFormError(null);
    setModalMode('insert');
  }

  function openEditModal(row: Record<string, unknown>) {
    if (!data) return;
    const init: Record<string, string> = {};
    for (const c of data.columns) {
      const val = row[c.name];
      init[c.name] = val === null || val === undefined ? '' : String(val);
    }
    setFormValues(init);
    setEditingOriginal(row);
    setFormError(null);
    setModalMode('edit');
  }

  async function submitRowForm(e: React.FormEvent) {
    e.preventDefault();
    if (!activeTable || !data) return;
    setFormError(null);
    setBusy(true);
    try {
      const typedValues: Record<string, unknown> = {};
      for (const col of data.columns) {
        const raw = formValues[col.name] ?? '';
        if (raw === '' && col.nullable && modalMode === 'insert') continue;
        typedValues[col.name] = coerceCellInput(raw, col.type);
      }

      if (modalMode === 'insert') {
        await apiFetch(
          `/databases/${encodeURIComponent(activeDb)}/tables/${encodeURIComponent(activeTable)}/rows`,
          { method: 'POST', body: JSON.stringify({ values: typedValues }) },
        );
      } else if (modalMode === 'edit' && editingOriginal) {
        await apiFetch(
          `/databases/${encodeURIComponent(activeDb)}/tables/${encodeURIComponent(activeTable)}/rows`,
          {
            method: 'PUT',
            body: JSON.stringify({
              key: buildKeyCriteria(editingOriginal),
              values: typedValues,
            }),
          },
        );
      }

      setModalMode(null);
      await queryClient.invalidateQueries({ queryKey: ['rows', activeDb, activeTable] });
      await queryClient.invalidateQueries({ queryKey: ['tables', activeDb] });
    } catch (err) {
      setFormError(err instanceof Error ? err.message : 'Row operation failed');
    } finally {
      setBusy(false);
    }
  }

  async function confirmDeleteRow() {
    if (!activeTable || !deleteTarget) return;
    setBusy(true);
    try {
      await apiFetch(
        `/databases/${encodeURIComponent(activeDb)}/tables/${encodeURIComponent(activeTable)}/rows`,
        {
          method: 'DELETE',
          body: JSON.stringify({ key: buildKeyCriteria(deleteTarget) }),
        },
      );
      setDeleteTarget(null);
      await queryClient.invalidateQueries({ queryKey: ['rows', activeDb, activeTable] });
      await queryClient.invalidateQueries({ queryKey: ['tables', activeDb] });
    } catch (err) {
      setFormError(err instanceof Error ? err.message : 'Delete failed');
      setDeleteTarget(null);
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="text-xl font-semibold text-slate-100">Data Browser</h1>
          <p className="mt-1 text-xs text-slate-400">
            Paginated heap tuple browser with parameterized insert, update, and delete mutations.
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-3">
          <select
            aria-label="Select table"
            value={activeTable ?? ''}
            onChange={(e) => {
              setSelectedTable(e.target.value);
              setPage(0);
              setSortBy('');
            }}
            className="rounded-lg border border-slate-700 bg-[#12151B] px-3 py-2 font-mono text-xs text-slate-100 focus:border-amber-500 focus:outline-none"
          >
            {tables.length === 0 ? (
              <option value="">No tables available</option>
            ) : (
              tables.map((t) => (
                <option key={t.name} value={t.name}>
                  {t.name} ({t.rowCount})
                </option>
              ))
            )}
          </select>

          {canWrite && activeTable && (
            <button
              type="button"
              onClick={openInsertModal}
              className="inline-flex items-center gap-1.5 rounded-lg bg-amber-500 px-4 py-2 text-xs font-semibold text-slate-950 hover:bg-amber-400 whitespace-nowrap shrink-0"
            >
              <Plus className="h-3.5 w-3.5" />
              Insert Row
            </button>
          )}
        </div>
      </div>

      {!activeTable ? (
        <div className="rounded-xl border border-slate-800 bg-[#12151B] p-12 text-center text-sm text-slate-400">
          Create a table in Explorer or SQL Workspace to browse and edit rows.
        </div>
      ) : (
        <div className="rounded-xl border border-slate-800 bg-[#12151B]">
          <div className="flex flex-wrap items-center justify-between gap-3 border-b border-slate-800 px-4 py-3">
            <div className="relative w-full max-w-xs">
              <Search className="pointer-events-none absolute left-3 top-2.5 h-3.5 w-3.5 text-slate-500" />
              <input
                type="search"
                aria-label="Filter table rows"
                value={search}
                onChange={(e) => {
                  setSearch(e.target.value);
                  setPage(0);
                }}
                placeholder="Filter rows..."
                className="w-full rounded-lg border border-slate-800 bg-[#0B0D10] py-1.5 pl-8 pr-3 text-xs text-slate-100 placeholder-slate-500 focus:border-amber-500 focus:outline-none"
              />
            </div>

            {data && (
              <div className="flex items-center gap-3 text-xs text-slate-400 tabular-nums">
                <span>
                  {data.totalRows} row(s) · Page {data.page + 1} of {Math.max(1, data.totalPages)}
                </span>
                <div className="flex items-center gap-1">
                  <button
                    type="button"
                    disabled={page === 0}
                    onClick={() => setPage((p) => Math.max(0, p - 1))}
                    aria-label="Previous page"
                    className="rounded-md border border-slate-800 p-1 text-slate-300 hover:bg-slate-800 disabled:opacity-40"
                  >
                    <ChevronLeft className="h-3.5 w-3.5" />
                  </button>
                  <button
                    type="button"
                    disabled={!data || page + 1 >= data.totalPages}
                    onClick={() => setPage((p) => p + 1)}
                    aria-label="Next page"
                    className="rounded-md border border-slate-800 p-1 text-slate-300 hover:bg-slate-800 disabled:opacity-40"
                  >
                    <ChevronRight className="h-3.5 w-3.5" />
                  </button>
                </div>
              </div>
            )}
          </div>

          <div className="overflow-x-auto p-4">
            {rowsQuery.isLoading ? (
              <div className="space-y-2">
                {[1, 2, 3, 4].map((i) => (
                  <div key={i} className="h-9 animate-pulse rounded bg-slate-800" />
                ))}
              </div>
            ) : !data || data.rows.length === 0 ? (
              <div className="py-10 text-center text-xs text-slate-500">
                No rows found in <span className="font-mono text-slate-300">{activeTable}</span>.
              </div>
            ) : (
              <table className="w-full text-left text-xs">
                <thead>
                  <tr className="border-b border-slate-800 text-slate-400">
                    <th className="pb-2.5 pr-4 font-mono font-medium">RID</th>
                    {data.columns.map((col) => (
                      <th key={col.name} className="pb-2.5 pr-4 font-medium">
                        <button
                          type="button"
                          onClick={() => {
                            if (sortBy === col.name) {
                              setSortDir((d) => (d === 'asc' ? 'desc' : 'asc'));
                            } else {
                              setSortBy(col.name);
                              setSortDir('asc');
                            }
                          }}
                          className="inline-flex items-center gap-1 hover:text-slate-100"
                        >
                          <span>{col.name}</span>
                          {sortBy === col.name && (
                            <span className="text-amber-400">{sortDir === 'asc' ? '↑' : '↓'}</span>
                          )}
                        </button>
                      </th>
                    ))}
                    {canWrite && <th className="pb-2.5 text-right font-medium">Actions</th>}
                  </tr>
                </thead>
                <tbody className="divide-y divide-slate-800/70 font-mono">
                  {data.rows.map((row, idx) => (
                    <tr key={String(row.__rid ?? idx)} className="hover:bg-slate-800/30">
                      <td className="py-2.5 pr-4 text-slate-500 tabular-nums">{String(row.__rid)}</td>
                      {data.columns.map((col) => {
                        const val = row[col.name];
                        return (
                          <td key={col.name} className="py-2.5 pr-4 text-slate-200 tabular-nums">
                            {val === null || val === undefined ? (
                              <span className="italic text-slate-500">NULL</span>
                            ) : (
                              String(val)
                            )}
                          </td>
                        );
                      })}
                      {canWrite && (
                        <td className="py-2.5 text-right whitespace-nowrap">
                          <button
                            type="button"
                            onClick={() => openEditModal(row)}
                            aria-label={`Edit row ${String(row.__rid)}`}
                            className="mr-2 rounded p-1 text-slate-400 hover:bg-slate-800 hover:text-amber-300"
                          >
                            <Pencil className="h-3.5 w-3.5" />
                          </button>
                          <button
                            type="button"
                            onClick={() => setDeleteTarget(row)}
                            aria-label={`Delete row ${String(row.__rid)}`}
                            className="rounded p-1 text-slate-400 hover:bg-slate-800 hover:text-red-400"
                          >
                            <Trash2 className="h-3.5 w-3.5" />
                          </button>
                        </td>
                      )}
                    </tr>
                  ))}
                </tbody>
              </table>
            )}
          </div>
        </div>
      )}

      {/* Insert / Edit Row Modal */}
      {modalMode && data && (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/70 p-4" role="dialog" aria-modal="true">
          <form onSubmit={submitRowForm} className="w-full max-w-lg rounded-xl border border-slate-800 bg-[#12151B] p-6">
            <div className="flex items-center justify-between">
              <h2 className="text-base font-semibold text-slate-100">
                {modalMode === 'insert' ? `Insert Row into ${activeTable}` : `Edit Row in ${activeTable}`}
              </h2>
              <button type="button" onClick={() => setModalMode(null)} aria-label="Close modal" className="text-slate-400 hover:text-slate-200">
                <X className="h-4 w-4" />
              </button>
            </div>

            <div className="mt-4 max-h-96 space-y-3 overflow-y-auto pr-1">
              {data.columns.map((col) => (
                <div key={col.name}>
                  <label htmlFor={`row-field-${col.name}`} className="block text-xs font-medium text-slate-300">
                    {col.name}{' '}
                    <span className="font-mono text-slate-500">
                      ({col.type}
                      {col.primaryKey ? ', PK' : ''}
                      {col.nullable ? ', nullable' : ''})
                    </span>
                  </label>
                  <input
                    id={`row-field-${col.name}`}
                    value={formValues[col.name] ?? ''}
                    onChange={(e) =>
                      setFormValues((prev) => ({ ...prev, [col.name]: e.target.value }))
                    }
                    required={!col.nullable}
                    className="mt-1 w-full rounded-lg border border-slate-700 bg-[#0B0D10] px-3 py-2 font-mono text-xs text-slate-100 focus:border-amber-500 focus:outline-none"
                  />
                </div>
              ))}
            </div>

            {formError && (
              <div role="alert" className="mt-4 rounded-lg border border-red-500/30 bg-red-500/10 p-3 text-xs text-red-300">
                {formError}
              </div>
            )}

            <div className="mt-6 flex justify-end gap-3">
              <button type="button" onClick={() => setModalMode(null)} className="rounded-lg border border-slate-700 px-4 py-2 text-xs font-medium text-slate-300">
                Cancel
              </button>
              <button type="submit" disabled={busy} className="rounded-lg bg-amber-500 px-4 py-2 text-xs font-semibold text-slate-950 hover:bg-amber-400">
                {busy ? 'Saving...' : modalMode === 'insert' ? 'Insert Row' : 'Save Changes'}
              </button>
            </div>
          </form>
        </div>
      )}

      <ConfirmDialog
        open={deleteTarget != null}
        title="Delete selected row?"
        description="This removes the tuple from the SlottedPage heap and updates all attached B+ tree indexes within a WAL-logged transaction."
        confirmLabel="Delete Row"
        destructive
        pending={busy}
        onConfirm={confirmDeleteRow}
        onCancel={() => setDeleteTarget(null)}
      />
    </div>
  );
}
