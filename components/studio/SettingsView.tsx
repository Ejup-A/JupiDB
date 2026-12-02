'use client';

import React, { useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Save, UserPlus, Shield } from 'lucide-react';
import { apiFetch } from '@/lib/api-client';
import type { RuntimeSettings } from '@/lib/schemas';
import { useStudioStore } from '@/lib/store';
import { formatBytes } from '@/lib/studio-utils';

interface UserInfo {
  username: string;
  role: 'ADMIN' | 'READ_WRITE' | 'READ_ONLY';
  createdAtMs: number;
}

export function SettingsView() {
  const queryClient = useQueryClient();
  const auth = useStudioStore((s) => s.auth);
  const isAdmin = auth?.role === 'ADMIN';

  const settingsQuery = useQuery({
    queryKey: ['settings'],
    queryFn: () => apiFetch<RuntimeSettings>('/settings'),
  });

  const usersQuery = useQuery({
    queryKey: ['users'],
    enabled: isAdmin,
    queryFn: () => apiFetch<UserInfo[]>('/users'),
  });

  const [draft, setDraft] = useState<{
    syncOnCommit?: boolean;
    lockTimeoutMs?: string;
    queryTimeoutMs?: string;
    maxQueryRows?: string;
  }>({});
  const [settingsMsg, setSettingsMsg] = useState<string | null>(null);
  const [savingSettings, setSavingSettings] = useState(false);

  const [newUser, setNewUser] = useState('');
  const [newPass, setNewPass] = useState('');
  const [newRole, setNewRole] = useState<'READ_WRITE' | 'READ_ONLY' | 'ADMIN'>('READ_WRITE');
  const [userMsg, setUserMsg] = useState<string | null>(null);
  const [creatingUser, setCreatingUser] = useState(false);

  const s = settingsQuery.data;
  const syncOnCommit = draft.syncOnCommit ?? s?.syncOnCommit ?? true;
  const lockTimeoutMs = draft.lockTimeoutMs ?? (s ? String(s.lockTimeoutMs) : '5000');
  const queryTimeoutMs = draft.queryTimeoutMs ?? (s ? String(s.queryTimeoutMs) : '30000');
  const maxQueryRows = draft.maxQueryRows ?? (s ? String(s.maxQueryRows) : '5000');

  async function saveSettings(e: React.FormEvent) {
    e.preventDefault();
    setSettingsMsg(null);
    setSavingSettings(true);
    try {
      await apiFetch<RuntimeSettings>('/settings', {
        method: 'PUT',
        body: JSON.stringify({
          syncOnCommit,
          lockTimeoutMs: Number(lockTimeoutMs),
          queryTimeoutMs: Number(queryTimeoutMs),
          maxQueryRows: Number(maxQueryRows),
        }),
      });
      await queryClient.invalidateQueries({ queryKey: ['settings'] });
      setDraft({});
      setSettingsMsg('Runtime settings persisted.');
    } catch (err) {
      setSettingsMsg(err instanceof Error ? err.message : 'Failed to save settings');
    } finally {
      setSavingSettings(false);
    }
  }

  async function createUser(e: React.FormEvent) {
    e.preventDefault();
    setUserMsg(null);
    setCreatingUser(true);
    try {
      await apiFetch<UserInfo>('/users', {
        method: 'POST',
        body: JSON.stringify({
          username: newUser.trim(),
          password: newPass,
          role: newRole,
        }),
      });
      setNewUser('');
      setNewPass('');
      setUserMsg('User account created.');
      await queryClient.invalidateQueries({ queryKey: ['users'] });
    } catch (err) {
      setUserMsg(err instanceof Error ? err.message : 'Failed to create user');
    } finally {
      setCreatingUser(false);
    }
  }

  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-xl font-semibold text-slate-100">Engine Settings &amp; Access Control</h1>
        <p className="mt-1 text-xs text-slate-400">
          Configure supported runtime durability/timeout parameters and manage RBAC accounts.
        </p>
      </div>

      <div className="grid grid-cols-1 gap-6 lg:grid-cols-2">
        <form onSubmit={saveSettings} className="rounded-xl border border-slate-800 bg-[#12151B] p-6 space-y-4">
          <h2 className="text-sm font-semibold text-slate-100">Runtime Engine Configuration</h2>

          {s && (
            <div className="grid grid-cols-2 gap-3 rounded-lg border border-slate-800 bg-[#0B0D10] p-3 text-xs">
              <div>
                <span className="text-slate-400">Page Size:</span>{' '}
                <span className="font-mono text-slate-200 tabular-nums">{s.pageSize} B</span>
              </div>
              <div>
                <span className="text-slate-400">Buffer Pool:</span>{' '}
                <span className="font-mono text-slate-200 tabular-nums">{s.bufferPoolPages} pages</span>
              </div>
              <div>
                <span className="text-slate-400">WAL Segment Max:</span>{' '}
                <span className="font-mono text-slate-200 tabular-nums">{formatBytes(s.walSegmentMaxBytes)}</span>
              </div>
              <div>
                <span className="text-slate-400">Max Connections:</span>{' '}
                <span className="font-mono text-slate-200 tabular-nums">{s.maxConnections}</span>
              </div>
            </div>
          )}

          <label className="flex items-center gap-2.5 text-xs text-slate-200">
            <input
              type="checkbox"
              disabled={!isAdmin}
              checked={syncOnCommit}
              onChange={(e) => setDraft((d) => ({ ...d, syncOnCommit: e.target.checked }))}
            />
            Sync WAL to disk on every COMMIT (fsync durability)
          </label>

          <div className="grid grid-cols-1 gap-4 sm:grid-cols-3">
            <div>
              <label htmlFor="cfg-lock-timeout" className="block text-xs text-slate-400">
                Lock Timeout (ms)
              </label>
              <input
                id="cfg-lock-timeout"
                type="number"
                min={100}
                max={60000}
                disabled={!isAdmin}
                value={lockTimeoutMs}
                onChange={(e) => setDraft((d) => ({ ...d, lockTimeoutMs: e.target.value }))}
                className="mt-1 w-full rounded-lg border border-slate-700 bg-[#0B0D10] px-3 py-2 font-mono text-xs text-slate-100"
              />
            </div>
            <div>
              <label htmlFor="cfg-query-timeout" className="block text-xs text-slate-400">
                Query Timeout (ms)
              </label>
              <input
                id="cfg-query-timeout"
                type="number"
                min={500}
                max={300000}
                disabled={!isAdmin}
                value={queryTimeoutMs}
                onChange={(e) => setDraft((d) => ({ ...d, queryTimeoutMs: e.target.value }))}
                className="mt-1 w-full rounded-lg border border-slate-700 bg-[#0B0D10] px-3 py-2 font-mono text-xs text-slate-100"
              />
            </div>
            <div>
              <label htmlFor="cfg-max-rows" className="block text-xs text-slate-400">
                Max Result Rows
              </label>
              <input
                id="cfg-max-rows"
                type="number"
                min={10}
                max={50000}
                disabled={!isAdmin}
                value={maxQueryRows}
                onChange={(e) => setDraft((d) => ({ ...d, maxQueryRows: e.target.value }))}
                className="mt-1 w-full rounded-lg border border-slate-700 bg-[#0B0D10] px-3 py-2 font-mono text-xs text-slate-100"
              />
            </div>
          </div>

          {settingsMsg && <p className="text-xs text-amber-300">{settingsMsg}</p>}

          {isAdmin && (
            <button
              type="submit"
              disabled={savingSettings}
              className="inline-flex items-center gap-1.5 rounded-lg bg-amber-500 px-4 py-2 text-xs font-semibold text-slate-950 hover:bg-amber-400 disabled:opacity-50"
            >
              <Save className="h-3.5 w-3.5" />
              {savingSettings ? 'Saving...' : 'Save Runtime Settings'}
            </button>
          )}
        </form>

        {/* RBAC Users */}
        <section className="rounded-xl border border-slate-800 bg-[#12151B] p-6 space-y-4">
          <div className="flex items-center gap-2">
            <Shield className="h-4 w-4 text-amber-400" />
            <h2 className="text-sm font-semibold text-slate-100">Database Users &amp; RBAC</h2>
          </div>

          {!isAdmin ? (
            <p className="text-xs text-slate-400">
              Signed in as <span className="font-mono text-slate-200">{auth?.username}</span> ({auth?.role}).
              Administrator privileges are required to manage database accounts.
            </p>
          ) : (
            <>
              <div className="divide-y divide-slate-800/70 text-xs">
                {(usersQuery.data ?? []).map((u) => (
                  <div key={u.username} className="flex items-center justify-between py-2.5">
                    <span className="font-mono font-medium text-slate-100">{u.username}</span>
                    <span className="font-mono text-slate-400">
                      {u.role} · {new Date(u.createdAtMs).toLocaleDateString()}
                    </span>
                  </div>
                ))}
              </div>

              <form onSubmit={createUser} className="space-y-3 border-t border-slate-800 pt-4">
                <div className="text-xs font-medium text-slate-300">Add Database User</div>
                <div className="grid grid-cols-1 gap-3 sm:grid-cols-3">
                  <input
                    aria-label="New username"
                    placeholder="username"
                    value={newUser}
                    onChange={(e) => setNewUser(e.target.value)}
                    required
                    className="rounded-lg border border-slate-700 bg-[#0B0D10] px-3 py-2 font-mono text-xs text-slate-100"
                  />
                  <input
                    aria-label="New user password"
                    type="password"
                    placeholder="password (8+ chars)"
                    value={newPass}
                    onChange={(e) => setNewPass(e.target.value)}
                    required
                    className="rounded-lg border border-slate-700 bg-[#0B0D10] px-3 py-2 text-xs text-slate-100"
                  />
                  <select
                    aria-label="New user role"
                    value={newRole}
                    onChange={(e) =>
                      setNewRole(e.target.value as 'READ_WRITE' | 'READ_ONLY' | 'ADMIN')
                    }
                    className="rounded-lg border border-slate-700 bg-[#0B0D10] px-3 py-2 font-mono text-xs text-slate-100"
                  >
                    <option value="READ_WRITE">READ_WRITE</option>
                    <option value="READ_ONLY">READ_ONLY</option>
                    <option value="ADMIN">ADMIN</option>
                  </select>
                </div>
                {userMsg && <p className="text-xs text-amber-300">{userMsg}</p>}
                <button
                  type="submit"
                  disabled={creatingUser}
                  className="inline-flex items-center gap-1.5 rounded-lg border border-slate-700 bg-[#0B0D10] px-4 py-2 text-xs font-medium text-slate-200 hover:bg-slate-800"
                >
                  <UserPlus className="h-3.5 w-3.5" />
                  {creatingUser ? 'Creating...' : 'Create User'}
                </button>
              </form>
            </>
          )}
        </section>
      </div>
    </div>
  );
}
