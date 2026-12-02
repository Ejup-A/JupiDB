'use client';

import React, { useMemo, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import {
  Play,
  GitBranch,
  Plus,
  X,
  Download,
  History,
  Sparkles,
  Check,
  RotateCcw,
} from 'lucide-react';
import { apiFetch } from '@/lib/api-client';
import {
  QueryResultSchema,
  type QueryHistoryEntry,
  type QueryResultData,
  type TableSummary,
} from '@/lib/schemas';
import { useStudioStore } from '@/lib/store';
import {
  extractExplainTarget,
  formatBytes,
  formatDuration,
  parseParamList,
  serializeToCsv,
} from '@/lib/studio-utils';
import { SqlCodeEditor } from './SqlCodeEditor';

const STARTER_DEMO_SQL = `CREATE TABLE IF NOT EXISTS customers (
  id BIGINT PRIMARY KEY,
  name VARCHAR NOT NULL,
  tier VARCHAR DEFAULT 'STANDARD'
);

CREATE TABLE IF NOT EXISTS orders (
  id BIGINT PRIMARY KEY,
  customer_id BIGINT NOT NULL,
  total DOUBLE NOT NULL,
  status VARCHAR NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_orders_customer ON orders (customer_id);

INSERT INTO customers (id, name, tier) VALUES
  (1, 'Ada Lovelace', 'ENTERPRISE'),
  (2, 'Grace Hopper', 'PRO'),
  (3, 'Linus Torvalds', 'PRO');

INSERT INTO orders (id, customer_id, total, status) VALUES
  (101, 1, 240.50, 'PAID'),
  (102, 1, 89.00, 'PAID'),
  (103, 2, 150.00, 'PENDING');

SELECT c.name, c.tier, COUNT(o.id) AS order_count, SUM(o.total) AS spend
FROM customers c
LEFT JOIN orders o ON c.id = o.customer_id
GROUP BY c.name, c.tier
ORDER BY c.name ASC;`;

export function SqlWorkspaceView() {
  const queryClient = useQueryClient();
  const activeDb = useStudioStore((s) => s.activeDatabase);
  const tabs = useStudioStore((s) => s.tabs);
  const activeTabId = useStudioStore((s) => s.activeTabId);
  const sqlSessionId = useStudioStore((s) => s.sqlSessionId);
  const activeTxId = useStudioStore((s) => s.activeTxId);
  const setSqlSessionState = useStudioStore((s) => s.setSqlSessionState);
  const addTab = useStudioStore((s) => s.addTab);
  const closeTab = useStudioStore((s) => s.closeTab);
  const setActiveTab = useStudioStore((s) => s.setActiveTab);
  const updateTabSql = useStudioStore((s) => s.updateTabSql);
  const updateTabParams = useStudioStore((s) => s.updateTabParams);
  const setTabOutcome = useStudioStore((s) => s.setTabOutcome);

  const activeTab = tabs.find((t) => t.id === activeTabId) ?? tabs[0];
  const [running, setRunning] = useState(false);
  const [resultView, setResultView] = useState<'rows' | 'plan' | 'history'>('rows');

  const tablesQuery = useQuery({
    queryKey: ['tables', activeDb],
    queryFn: () => apiFetch<TableSummary[]>(`/databases/${encodeURIComponent(activeDb)}/tables`),
  });

  const historyQuery = useQuery({
    queryKey: ['query-history'],
    queryFn: () => apiFetch<QueryHistoryEntry[]>('/queries/history?limit=40'),
  });

  const schemaMap = useMemo(() => {
    const map: Record<string, string[]> = {};
    for (const t of tablesQuery.data ?? []) {
      map[t.name] = t.columns.map((c) => c.name);
    }
    return map;
  }, [tablesQuery.data]);

  async function executeSqlText(sqlText: string, forceExplain = false) {
    if (!activeTab) return;
    const trimmed = sqlText.trim();
    if (!trimmed) return;

    let params: unknown[] = [];
    try {
      params = parseParamList(activeTab.paramsJson);
    } catch (err) {
      setTabOutcome(
        activeTab.id,
        activeTab.result,
        err instanceof Error ? err.message : 'Invalid parameter JSON array',
      );
      return;
    }

    const finalSql = forceExplain ? extractExplainTarget(trimmed) : trimmed;

    setRunning(true);
    setTabOutcome(activeTab.id, activeTab.result, null);
    try {
      const raw = await apiFetch<unknown>('/query', {
        method: 'POST',
        body: JSON.stringify({
          database: activeDb,
          sql: finalSql,
          params,
          sessionId: sqlSessionId,
        }),
      });
      const parsed: QueryResultData = QueryResultSchema.parse(raw);
      setSqlSessionState(parsed.sessionId ?? sqlSessionId, parsed.activeTxId ?? null);
      setTabOutcome(activeTab.id, parsed, null);
      if (forceExplain || parsed.explainPlan.length > 0 && parsed.columns[0]?.name === 'QUERY PLAN') {
        setResultView('plan');
      } else {
        setResultView('rows');
      }
      queryClient.invalidateQueries({ queryKey: ['tables', activeDb] });
      queryClient.invalidateQueries({ queryKey: ['databases'] });
      queryClient.invalidateQueries({ queryKey: ['metrics', activeDb] });
      queryClient.invalidateQueries({ queryKey: ['query-history'] });
      queryClient.invalidateQueries({ queryKey: ['transactions', activeDb] });
    } catch (err) {
      setTabOutcome(
        activeTab.id,
        null,
        err instanceof Error ? err.message : 'Query execution failed',
      );
      queryClient.invalidateQueries({ queryKey: ['query-history'] });
    } finally {
      setRunning(false);
    }
  }

  function downloadExport(kind: 'csv' | 'json') {
    const res = activeTab?.result;
    if (!res) return;
    const content =
      kind === 'csv'
        ? serializeToCsv(res.columns, res.rows)
        : JSON.stringify(
            res.rows.map((r) =>
              Object.fromEntries(res.columns.map((c, idx) => [c.name, r[idx]])),
            ),
            null,
            2,
          );
    const blob = new Blob([content], {
      type: kind === 'csv' ? 'text/csv;charset=utf-8' : 'application/json;charset=utf-8',
    });
    const url = URL.createObjectURL(blob);
    const link = document.createElement('a');
    link.href = url;
    link.download = `jupidb-result.${kind}`;
    link.click();
    URL.revokeObjectURL(url);
  }

  const res = activeTab?.result;

  return (
    <div className="space-y-4">
      {/* Tab strip */}
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="flex flex-wrap items-center gap-1.5">
          {tabs.map((tab) => {
            const active = tab.id === activeTab.id;
            return (
              <div
                key={tab.id}
                className={`inline-flex items-center rounded-lg border text-xs transition-colors ${
                  active
                    ? 'border-amber-500/40 bg-amber-500/10 text-amber-300'
                    : 'border-slate-800 bg-[#12151B] text-slate-400 hover:text-slate-200'
                }`}
              >
                <button
                  type="button"
                  onClick={() => setActiveTab(tab.id)}
                  className="px-3 py-1.5 font-medium whitespace-nowrap"
                >
                  {tab.title}
                </button>
                {tabs.length > 1 && (
                  <button
                    type="button"
                    onClick={() => closeTab(tab.id)}
                    aria-label={`Close ${tab.title}`}
                    className="pr-2 text-slate-500 hover:text-slate-200"
                  >
                    <X className="h-3 w-3" />
                  </button>
                )}
              </div>
            );
          })}
          <button
            type="button"
            onClick={() => addTab()}
            aria-label="New SQL tab"
            className="inline-flex items-center gap-1 rounded-lg border border-slate-800 bg-[#12151B] px-2.5 py-1.5 text-xs text-slate-300 hover:bg-slate-800"
          >
            <Plus className="h-3.5 w-3.5" />
            New Tab
          </button>
        </div>

        {/* Transaction controls */}
        <div className="flex items-center gap-2 text-xs">
          {activeTxId != null ? (
            <>
              <span className="font-mono text-amber-400 tabular-nums">
                Active TX #{activeTxId}
              </span>
              <button
                type="button"
                disabled={running}
                onClick={() => executeSqlText('COMMIT')}
                className="inline-flex items-center gap-1 rounded-lg border border-emerald-500/40 bg-emerald-500/10 px-2.5 py-1.5 font-medium text-emerald-300 hover:bg-emerald-500/20 whitespace-nowrap shrink-0"
              >
                <Check className="h-3.5 w-3.5" />
                Commit
              </button>
              <button
                type="button"
                disabled={running}
                onClick={() => executeSqlText('ROLLBACK')}
                className="inline-flex items-center gap-1 rounded-lg border border-red-500/40 bg-red-500/10 px-2.5 py-1.5 font-medium text-red-300 hover:bg-red-500/20 whitespace-nowrap shrink-0"
              >
                <RotateCcw className="h-3.5 w-3.5" />
                Rollback
              </button>
            </>
          ) : (
            <button
              type="button"
              disabled={running}
              onClick={() => executeSqlText('BEGIN')}
              className="rounded-lg border border-slate-700 bg-[#12151B] px-3 py-1.5 font-medium text-slate-200 hover:bg-slate-800 whitespace-nowrap shrink-0"
            >
              Begin Transaction
            </button>
          )}
        </div>
      </div>

      {/* Editor container */}
      <div className="rounded-xl border border-slate-800 bg-[#12151B] p-4 space-y-3">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div className="flex flex-wrap items-center gap-2">
            <button
              type="button"
              disabled={running}
              onClick={() => executeSqlText(activeTab.sql)}
              className="inline-flex items-center gap-2 rounded-lg bg-amber-500 px-4 py-2 text-xs font-semibold text-slate-950 transition-colors hover:bg-amber-400 disabled:opacity-50 whitespace-nowrap shrink-0"
            >
              <Play className="h-3.5 w-3.5" />
              {running ? 'Running...' : 'Run SQL'}
            </button>
            <button
              type="button"
              disabled={running}
              onClick={() => executeSqlText(activeTab.sql, true)}
              className="inline-flex items-center gap-1.5 rounded-lg border border-slate-700 bg-[#0B0D10] px-3 py-2 text-xs font-medium text-slate-200 transition-colors hover:bg-slate-800 disabled:opacity-50 whitespace-nowrap shrink-0"
            >
              <GitBranch className="h-3.5 w-3.5" />
              Explain
            </button>
            <button
              type="button"
              onClick={() => updateTabSql(activeTab.id, STARTER_DEMO_SQL)}
              className="inline-flex items-center gap-1.5 rounded-lg border border-slate-800 bg-transparent px-3 py-2 text-xs font-medium text-slate-400 transition-colors hover:bg-slate-800 hover:text-slate-200 whitespace-nowrap shrink-0"
            >
              <Sparkles className="h-3.5 w-3.5" />
              Insert Sample SQL
            </button>
          </div>

          <div className="flex items-center gap-2">
            <label htmlFor="sql-params-input" className="text-xs text-slate-400 whitespace-nowrap">
              Bind Params (?)
            </label>
            <input
              id="sql-params-input"
              type="text"
              value={activeTab.paramsJson}
              onChange={(e) => updateTabParams(activeTab.id, e.target.value)}
              placeholder='[1, "Ada"]'
              className="w-48 rounded-lg border border-slate-800 bg-[#0B0D10] px-2.5 py-1.5 font-mono text-xs text-slate-200 focus:border-amber-500 focus:outline-none"
            />
          </div>
        </div>

        <SqlCodeEditor
          value={activeTab.sql}
          onChange={(val) => updateTabSql(activeTab.id, val)}
          onExecuteShortcut={() => executeSqlText(activeTab.sql)}
          schemaMap={schemaMap}
        />

        <div className="flex flex-wrap items-center justify-between gap-2 text-xs text-slate-400">
          <span>Target: {activeDb} · Press Ctrl/Cmd + Enter to execute</span>
          {res && (
            <span className="font-mono tabular-nums text-slate-300">
              {res.message} · {formatDuration(res.executionDurationMs)} · Examined{' '}
              {res.rowsExamined} · Memory {formatBytes(res.memoryUsedBytes)}
              {res.indexUsed ? ` · Index ${res.indexUsed}` : ''}
            </span>
          )}
        </div>
      </div>

      {/* Error banner */}
      {activeTab.error && (
        <div
          role="alert"
          className="rounded-xl border border-red-500/30 bg-red-500/10 p-4 text-sm text-red-300"
        >
          {activeTab.error}
        </div>
      )}

      {/* Result / Explain / History Container */}
      <div className="rounded-xl border border-slate-800 bg-[#12151B]">
        <div className="flex flex-wrap items-center justify-between gap-3 border-b border-slate-800 px-4 py-2.5">
          <div className="flex items-center gap-1 rounded-lg bg-[#0B0D10] p-1">
            <button
              type="button"
              onClick={() => setResultView('rows')}
              className={`rounded-md px-3 py-1 text-xs font-medium transition-colors whitespace-nowrap ${
                resultView === 'rows'
                  ? 'bg-slate-800 text-slate-100'
                  : 'text-slate-400 hover:text-slate-200'
              }`}
            >
              Result Set{res ? ` (${res.rows.length})` : ''}
            </button>
            <button
              type="button"
              onClick={() => setResultView('plan')}
              className={`rounded-md px-3 py-1 text-xs font-medium transition-colors whitespace-nowrap ${
                resultView === 'plan'
                  ? 'bg-slate-800 text-slate-100'
                  : 'text-slate-400 hover:text-slate-200'
              }`}
            >
              Query Plan
            </button>
            <button
              type="button"
              onClick={() => setResultView('history')}
              className={`inline-flex items-center gap-1.5 rounded-md px-3 py-1 text-xs font-medium transition-colors whitespace-nowrap ${
                resultView === 'history'
                  ? 'bg-slate-800 text-slate-100'
                  : 'text-slate-400 hover:text-slate-200'
              }`}
            >
              <History className="h-3.5 w-3.5" />
              History
            </button>
          </div>

          {res && res.columns.length > 0 && (
            <div className="flex items-center gap-2">
              <button
                type="button"
                onClick={() => downloadExport('csv')}
                className="inline-flex items-center gap-1.5 rounded-lg border border-slate-700 px-2.5 py-1.5 text-xs font-medium text-slate-300 hover:bg-slate-800"
              >
                <Download className="h-3.5 w-3.5" />
                CSV
              </button>
              <button
                type="button"
                onClick={() => downloadExport('json')}
                className="inline-flex items-center gap-1.5 rounded-lg border border-slate-700 px-2.5 py-1.5 text-xs font-medium text-slate-300 hover:bg-slate-800"
              >
                <Download className="h-3.5 w-3.5" />
                JSON
              </button>
            </div>
          )}
        </div>

        <div className="p-4">
          {resultView === 'rows' && (
            <>
              {!res ? (
                <p className="py-10 text-center text-xs text-slate-500">
                  Run a SQL query above to inspect returned rows and execution statistics.
                </p>
              ) : res.columns.length === 0 ? (
                <div className="py-6 text-sm text-slate-200">
                  {res.message}
                  {res.affectedRows > 0 && (
                    <span className="ml-2 font-mono text-xs text-amber-400 tabular-nums">
                      ({res.affectedRows} affected)
                    </span>
                  )}
                </div>
              ) : res.rows.length === 0 ? (
                <p className="py-8 text-center text-xs text-slate-400">
                  Query succeeded with 0 matching rows.
                </p>
              ) : (
                <div className="overflow-x-auto">
                  <table className="w-full text-left text-xs">
                    <thead>
                      <tr className="border-b border-slate-800 text-slate-400">
                        {res.columns.map((c, idx) => (
                          <th key={`${c.name}-${idx}`} className="pb-2.5 pr-4 font-medium whitespace-nowrap">
                            <span>{c.name}</span>
                            <span className="ml-1.5 font-mono text-[11px] text-slate-500">
                              {c.type}
                            </span>
                          </th>
                        ))}
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-slate-800/70 font-mono">
                      {res.rows.map((row, rIdx) => (
                        <tr key={rIdx} className="hover:bg-slate-800/30">
                          {row.map((cell, cIdx) => (
                            <td key={cIdx} className="py-2 pr-4 text-slate-200 tabular-nums">
                              {cell === null || cell === undefined ? (
                                <span className="italic text-slate-500">NULL</span>
                              ) : typeof cell === 'object' ? (
                                JSON.stringify(cell)
                              ) : (
                                String(cell)
                              )}
                            </td>
                          ))}
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              )}
            </>
          )}

          {resultView === 'plan' && (
            <div className="space-y-2">
              {!res || res.explainPlan.length === 0 ? (
                <p className="py-8 text-center text-xs text-slate-500">
                  Click Explain or execute a SELECT query to inspect the physical operator plan.
                </p>
              ) : (
                <pre className="overflow-x-auto rounded-lg border border-slate-800 bg-[#0B0D10] p-4 font-mono text-xs leading-relaxed text-amber-300">
                  {res.explainPlan.join('\n')}
                </pre>
              )}
            </div>
          )}

          {resultView === 'history' && (
            <div className="overflow-x-auto">
              {(historyQuery.data ?? []).length === 0 ? (
                <p className="py-8 text-center text-xs text-slate-500">
                  No executed SQL queries recorded yet.
                </p>
              ) : (
                <table className="w-full text-left text-xs">
                  <thead>
                    <tr className="border-b border-slate-800 text-slate-400">
                      <th className="pb-2 pr-4 font-medium">SQL</th>
                      <th className="pb-2 pr-4 font-medium">DB</th>
                      <th className="pb-2 pr-4 font-medium">Status</th>
                      <th className="pb-2 pr-4 text-right font-medium">Duration</th>
                      <th className="pb-2 text-right font-medium">Action</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-slate-800/70">
                    {(historyQuery.data ?? []).map((h) => (
                      <tr key={h.id} className="hover:bg-slate-800/30">
                        <td className="max-w-md truncate py-2 pr-4 font-mono text-slate-200">
                          {h.sql}
                        </td>
                        <td className="py-2 pr-4 font-mono text-slate-400">{h.database}</td>
                        <td
                          className={`py-2 pr-4 font-medium ${
                            h.success ? 'text-emerald-400' : 'text-red-400'
                          }`}
                        >
                          {h.success ? 'OK' : 'Error'}
                        </td>
                        <td className="py-2 pr-4 text-right font-mono text-slate-300 tabular-nums">
                          {formatDuration(h.durationMs)}
                        </td>
                        <td className="py-2 text-right">
                          <button
                            type="button"
                            onClick={() => {
                              updateTabSql(activeTab.id, h.sql);
                              setResultView('rows');
                            }}
                            className="text-xs font-medium text-amber-400 hover:text-amber-300"
                          >
                            Load
                          </button>
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              )}
            </div>
          )}
        </div>
      </div>
    </div>
  );
}
