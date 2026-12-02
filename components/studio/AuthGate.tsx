'use client';

import React, { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Database, Lock, ShieldCheck, RefreshCw } from 'lucide-react';
import { apiFetch } from '@/lib/api-client';
import { AuthStatusSchema, AuthTokenResponseSchema } from '@/lib/schemas';
import { useStudioStore } from '@/lib/store';

export function AuthGate() {
  const setAuth = useStudioStore((s) => s.setAuth);
  const [username, setUsername] = useState('admin');
  const [password, setPassword] = useState('');
  const [confirmPassword, setConfirmPassword] = useState('');
  const [submitting, setSubmitting] = useState(false);
  const [formError, setFormError] = useState<string | null>(null);

  const statusQuery = useQuery({
    queryKey: ['auth-status'],
    queryFn: async () => {
      const raw = await apiFetch<unknown>('/auth/status');
      return AuthStatusSchema.parse(raw);
    },
    retry: 1,
    refetchOnWindowFocus: false,
  });

  const needsBootstrap = statusQuery.data?.needsAdminBootstrap ?? false;
  const engineVersion = statusQuery.data?.engineVersion ?? '0.1.0';

  async function handleSubmit(e: React.FormEvent) {
    e.preventDefault();
    setFormError(null);

    if (username.trim().length < 2) {
      setFormError('Username must be at least 2 characters.');
      return;
    }
    if (password.length < (needsBootstrap ? 8 : 1)) {
      setFormError(
        needsBootstrap
          ? 'Administrator password must be at least 8 characters.'
          : 'Password is required.',
      );
      return;
    }
    if (needsBootstrap && password !== confirmPassword) {
      setFormError('Passwords do not match.');
      return;
    }

    setSubmitting(true);
    try {
      const endpoint = needsBootstrap ? '/auth/claim-admin' : '/auth/login';
      const raw = await apiFetch<unknown>(endpoint, {
        method: 'POST',
        body: JSON.stringify({ username: username.trim(), password }),
      });
      const auth = AuthTokenResponseSchema.parse(raw);
      setAuth(auth);
      setPassword('');
      setConfirmPassword('');
    } catch (err) {
      setFormError(err instanceof Error ? err.message : 'Authentication failed');
    } finally {
      setSubmitting(false);
    }
  }

  return (
    <div className="flex min-h-screen items-center justify-center bg-[#0B0D10] px-6 py-12">
      <div className="w-full max-w-md rounded-xl border border-slate-800 bg-[#12151B] p-8">
        <div className="flex items-center gap-3">
          <div className="flex h-10 w-10 items-center justify-center rounded-lg border border-amber-500/30 bg-amber-500/10 text-amber-400">
            <Database className="h-5 w-5" />
          </div>
          <div>
            <h1 className="text-xl font-semibold tracking-tight text-slate-100">JupiDB Studio</h1>
            <p className="text-xs text-slate-400">
              Relational Engine v{engineVersion} · HTTP 8081 / Wire 5433
            </p>
          </div>
        </div>

        <div className="my-6 h-px bg-slate-800/80" />

        {statusQuery.isLoading ? (
          <div className="space-y-3 py-4">
            <div className="h-4 w-48 animate-pulse rounded bg-slate-800" />
            <div className="h-10 w-full animate-pulse rounded-lg bg-slate-800/80" />
            <div className="h-10 w-full animate-pulse rounded-lg bg-slate-800/80" />
          </div>
        ) : statusQuery.isError ? (
          <div className="space-y-4">
            <div className="rounded-lg border border-red-500/30 bg-red-500/10 p-4 text-sm text-red-300">
              {statusQuery.error instanceof Error
                ? statusQuery.error.message
                : 'Unable to reach JupiDB server.'}
            </div>
            <button
              type="button"
              onClick={() => statusQuery.refetch()}
              className="inline-flex w-full items-center justify-center gap-2 rounded-lg border border-slate-700 bg-slate-800/60 px-4 py-2.5 text-sm font-medium text-slate-100 transition-colors hover:bg-slate-800"
            >
              <RefreshCw className="h-4 w-4" />
              Retry Connection
            </button>
          </div>
        ) : (
          <form onSubmit={handleSubmit} className="space-y-4">
            <div className="flex items-center gap-2 text-sm font-medium text-slate-200">
              {needsBootstrap ? (
                <>
                  <ShieldCheck className="h-4 w-4 text-amber-400" />
                  <span>Claim Initial Administrator Account</span>
                </>
              ) : (
                <>
                  <Lock className="h-4 w-4 text-amber-400" />
                  <span>Sign in to JupiDB</span>
                </>
              )}
            </div>

            {needsBootstrap && (
              <p className="text-xs leading-relaxed text-slate-400">
                No administrator has been configured yet. Choose your initial admin credentials to
                initialize database security.
              </p>
            )}

            <div>
              <label htmlFor="auth-username" className="block text-xs font-medium text-slate-300">
                Username
              </label>
              <input
                id="auth-username"
                type="text"
                autoComplete="username"
                value={username}
                onChange={(e) => setUsername(e.target.value)}
                required
                className="mt-1.5 w-full rounded-lg border border-slate-700 bg-[#0B0D10] px-3.5 py-2.5 text-sm text-slate-100 placeholder-slate-500 focus:border-amber-500 focus:outline-none"
                placeholder="admin"
              />
            </div>

            <div>
              <label htmlFor="auth-password" className="block text-xs font-medium text-slate-300">
                Password
              </label>
              <input
                id="auth-password"
                type="password"
                autoComplete={needsBootstrap ? 'new-password' : 'current-password'}
                value={password}
                onChange={(e) => setPassword(e.target.value)}
                required
                className="mt-1.5 w-full rounded-lg border border-slate-700 bg-[#0B0D10] px-3.5 py-2.5 text-sm text-slate-100 placeholder-slate-500 focus:border-amber-500 focus:outline-none"
                placeholder={needsBootstrap ? 'Minimum 8 characters' : 'Enter password'}
              />
            </div>

            {needsBootstrap && (
              <div>
                <label
                  htmlFor="auth-confirm-password"
                  className="block text-xs font-medium text-slate-300"
                >
                  Confirm Password
                </label>
                <input
                  id="auth-confirm-password"
                  type="password"
                  autoComplete="new-password"
                  value={confirmPassword}
                  onChange={(e) => setConfirmPassword(e.target.value)}
                  required
                  className="mt-1.5 w-full rounded-lg border border-slate-700 bg-[#0B0D10] px-3.5 py-2.5 text-sm text-slate-100 placeholder-slate-500 focus:border-amber-500 focus:outline-none"
                  placeholder="Repeat password"
                />
              </div>
            )}

            {formError && (
              <div
                role="alert"
                className="rounded-lg border border-red-500/30 bg-red-500/10 px-3.5 py-2.5 text-xs text-red-300"
              >
                {formError}
              </div>
            )}

            <button
              type="submit"
              disabled={submitting}
              className="mt-2 w-full rounded-lg bg-amber-500 px-4 py-2.5 text-sm font-semibold text-slate-950 transition-colors hover:bg-amber-400 disabled:opacity-50"
            >
              {submitting
                ? 'Authenticating...'
                : needsBootstrap
                  ? 'Initialize Administrator'
                  : 'Sign In'}
            </button>
          </form>
        )}
      </div>
    </div>
  );
}
