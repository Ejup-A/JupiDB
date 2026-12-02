'use client';

import React, { useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Lock, RefreshCw, RotateCcw, AlertOctagon } from 'lucide-react';
import { apiFetch } from '@/lib/api-client';
import { useStudioStore } from '@/lib/store';
import { ConfirmDialog } from './ConfirmDialog';

interface TransactionsSnapshot {
  activeTransactions: Array<{
    txId: number;
    state: string;
    isolationLevel: string;
    startedAtMs: number;
    lastLsn: number;
    undoEntryCount: number;
  }>;
  activeLocks: Array<{
    resource: string;
    txId: number;
    mode: string;
    grantedAtMs: number;
  }>;
  deadlockHistory: Array<{
    timestampMs: number;
    victimTxId: number;
    resource: string;
    cycleTxIds: number[];
  }>;
}

export function TransactionMonitorView() {
  const queryClient = useQueryClient();
  const auth = useStudioStore((s) => s.auth);
  const activeDb = useStudioStore((s) => s.activeDatabase);
  const [rollbackTxId, setRollbackTxId] = useState<number | null>(null);
  const [busy, setBusy] = useState(false);

  const canAdmin = auth?.role === 'ADMIN';

  const txQuery = useQuery({
    queryKey: ['transactions', activeDb],
    queryFn: () =>
      apiFetch<TransactionsSnapshot>(
        `/databases/${encodeURIComponent(activeDb)}/transactions`,
      ),
    refetchInterval: 3000,
  });

  async function handleConfirmRollback() {
    if (rollbackTxId == null) return;
    setBusy(true);
    try {
      await apiFetch(
        `/databases/${encodeURIComponent(activeDb)}/transactions/${rollbackTxId}/rollback`,
        { method: 'POST' },
      );
      setRollbackTxId(null);
      await queryClient.invalidateQueries({ queryKey: ['transactions', activeDb] });
      await queryClient.invalidateQueries({ queryKey: ['metrics', activeDb] });
    } finally {
      setBusy(false);
    }
  }

  const snap = txQuery.data;

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <h1 className="text-xl font-semibold text-slate-100">Transaction &amp; Lock Monitor</h1>
          <p className="mt-1 text-xs text-slate-400">
            Live ACID transactions, 2PL shared/exclusive lock table, and Wait-For Graph deadlock events.
          </p>
        </div>
        <button
          type="button"
          onClick={() => txQuery.refetch()}
          className="inline-flex items-center gap-1.5 rounded-lg border border-slate-700 bg-[#12151B] px-3.5 py-2 text-xs font-medium text-slate-200 hover:bg-slate-800"
        >
          <RefreshCw className="h-3.5 w-3.5" />
          Refresh
        </button>
      </div>

      {/* Active Transactions */}
      <section className="rounded-xl border border-slate-800 bg-[#12151B] p-5">
        <h2 className="text-sm font-semibold text-slate-100">Active Transactions</h2>
        <div className="mt-4 overflow-x-auto">
          {txQuery.isLoading ? (
            <div className="h-24 animate-pulse rounded bg-slate-800" />
          ) : !snap || snap.activeTransactions.length === 0 ? (
            <p className="py-6 text-center text-xs text-slate-500">
              No active in-flight transactions in <span className="font-mono">{activeDb}</span>.
            </p>
          ) : (
            <table className="w-full text-left text-xs">
              <thead>
                <tr className="border-b border-slate-800 text-slate-400">
                  <th className="pb-2 pr-4 font-medium">TX ID</th>
                  <th className="pb-2 pr-4 font-medium">Isolation</th>
                  <th className="pb-2 pr-4 font-medium">State</th>
                  <th className="pb-2 pr-4 font-medium">Last LSN</th>
                  <th className="pb-2 pr-4 font-medium">Undo Records</th>
                  {canAdmin && <th className="pb-2 text-right font-medium">Action</th>}
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-800/70 font-mono">
                {snap.activeTransactions.map((tx) => (
                  <tr key={tx.txId}>
                    <td className="py-2.5 pr-4 text-amber-400 tabular-nums">#{tx.txId}</td>
                    <td className="py-2.5 pr-4 text-slate-200">{tx.isolationLevel}</td>
                    <td className="py-2.5 pr-4 text-emerald-400">{tx.state}</td>
                    <td className="py-2.5 pr-4 text-slate-300 tabular-nums">{tx.lastLsn}</td>
                    <td className="py-2.5 pr-4 text-slate-300 tabular-nums">{tx.undoEntryCount}</td>
                    {canAdmin && (
                      <td className="py-2.5 text-right">
                        <button
                          type="button"
                          onClick={() => setRollbackTxId(tx.txId)}
                          className="inline-flex items-center gap-1 rounded border border-red-500/30 bg-red-500/10 px-2.5 py-1 text-xs font-sans font-medium text-red-300 hover:bg-red-500/20"
                        >
                          <RotateCcw className="h-3 w-3" />
                          Force Rollback
                        </button>
                      </td>
                    )}
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </div>
      </section>

      <div className="grid grid-cols-1 gap-6 lg:grid-cols-2">
        {/* Active Locks */}
        <section className="rounded-xl border border-slate-800 bg-[#12151B] p-5">
          <div className="flex items-center gap-2">
            <Lock className="h-4 w-4 text-amber-400" />
            <h2 className="text-sm font-semibold text-slate-100">Active 2PL Locks</h2>
          </div>
          <div className="mt-4 overflow-x-auto">
            {!snap || snap.activeLocks.length === 0 ? (
              <p className="py-6 text-center text-xs text-slate-500">No locks currently held.</p>
            ) : (
              <table className="w-full text-left text-xs">
                <thead>
                  <tr className="border-b border-slate-800 text-slate-400">
                    <th className="pb-2 pr-4 font-medium">Resource</th>
                    <th className="pb-2 pr-4 font-medium">TX ID</th>
                    <th className="pb-2 font-medium">Mode</th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-slate-800/70 font-mono">
                  {snap.activeLocks.map((lk, idx) => (
                    <tr key={`${lk.resource}-${lk.txId}-${idx}`}>
                      <td className="py-2 pr-4 text-slate-200">{lk.resource}</td>
                      <td className="py-2 pr-4 text-amber-400 tabular-nums">#{lk.txId}</td>
                      <td className="py-2 text-slate-300">{lk.mode}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            )}
          </div>
        </section>

        {/* Deadlock Events */}
        <section className="rounded-xl border border-slate-800 bg-[#12151B] p-5">
          <div className="flex items-center gap-2">
            <AlertOctagon className="h-4 w-4 text-slate-400" />
            <h2 className="text-sm font-semibold text-slate-100">Deadlock Detection History</h2>
          </div>
          <div className="mt-4">
            {!snap || snap.deadlockHistory.length === 0 ? (
              <p className="py-6 text-center text-xs text-slate-500">
                No Wait-For Graph deadlock cycles detected.
              </p>
            ) : (
              <div className="divide-y divide-slate-800/70 font-mono text-xs">
                {snap.deadlockHistory.map((d, idx) => (
                  <div key={idx} className="py-2.5">
                    <div className="text-red-300">
                      Victim TX #{d.victimTxId} on {d.resource}
                    </div>
                    <div className="mt-0.5 text-slate-400">
                      Cycle: {d.cycleTxIds.join(' -> ')} · {new Date(d.timestampMs).toLocaleTimeString()}
                    </div>
                  </div>
                ))}
              </div>
            )}
          </div>
        </section>
      </div>

      <ConfirmDialog
        open={rollbackTxId != null}
        title={`Force rollback transaction #${rollbackTxId}?`}
        description="This writes Compensation Log Records (CLRs), restores before-images, and releases all 2PL locks held by the transaction."
        confirmLabel="Force Rollback"
        destructive
        pending={busy}
        onConfirm={handleConfirmRollback}
        onCancel={() => setRollbackTxId(null)}
      />
    </div>
  );
}
