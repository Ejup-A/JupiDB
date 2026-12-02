'use client';

import React, { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import {
  LayoutDashboard,
  Terminal,
  Database,
  TableProperties,
  GitFork,
  Activity,
  HardDrive,
  ScrollText,
  Settings,
  LogOut,
  Menu,
  X,
} from 'lucide-react';
import { AnimatePresence, motion } from 'motion/react';
import { apiFetch } from '@/lib/api-client';
import type { DatabaseSummary } from '@/lib/schemas';
import { useStudioStore, type StudioView } from '@/lib/store';
import { OverviewView } from './OverviewView';
import { SqlWorkspaceView } from './SqlWorkspaceView';
import { ExplorerView } from './ExplorerView';
import { DataBrowserView } from './DataBrowserView';
import { IndexExplorerView } from './IndexExplorerView';
import { TransactionMonitorView } from './TransactionMonitorView';
import { StorageInspectorView } from './StorageInspectorView';
import { LogsView } from './LogsView';
import { SettingsView } from './SettingsView';

const NAV_ITEMS: Array<{ id: StudioView; label: string; icon: React.ComponentType<{ className?: string }> }> = [
  { id: 'overview', label: 'Overview', icon: LayoutDashboard },
  { id: 'sql', label: 'SQL Workspace', icon: Terminal },
  { id: 'explorer', label: 'Explorer', icon: Database },
  { id: 'browser', label: 'Data Browser', icon: TableProperties },
  { id: 'indexes', label: 'Index Explorer', icon: GitFork },
  { id: 'transactions', label: 'Transactions', icon: Activity },
  { id: 'storage', label: 'Storage & WAL', icon: HardDrive },
  { id: 'logs', label: 'Logs & Events', icon: ScrollText },
  { id: 'settings', label: 'Settings', icon: Settings },
];

export function StudioShell() {
  const auth = useStudioStore((s) => s.auth);
  const setAuth = useStudioStore((s) => s.setAuth);
  const activeView = useStudioStore((s) => s.activeView);
  const setActiveView = useStudioStore((s) => s.setActiveView);
  const activeDb = useStudioStore((s) => s.activeDatabase);
  const setActiveDatabase = useStudioStore((s) => s.setActiveDatabase);
  const [mobileNavOpen, setMobileNavOpen] = useState(false);

  const dbsQuery = useQuery({
    queryKey: ['databases'],
    queryFn: () => apiFetch<DatabaseSummary[]>('/databases'),
  });

  async function handleSignOut() {
    try {
      await apiFetch('/auth/logout', { method: 'POST' });
    } catch {
      // Clear local session regardless
    }
    setAuth(null);
  }

  const activeNav = NAV_ITEMS.find((n) => n.id === activeView) ?? NAV_ITEMS[0];

  function renderMainView() {
    switch (activeView) {
      case 'overview':
        return <OverviewView />;
      case 'sql':
        return <SqlWorkspaceView />;
      case 'explorer':
        return <ExplorerView />;
      case 'browser':
        return <DataBrowserView />;
      case 'indexes':
        return <IndexExplorerView />;
      case 'transactions':
        return <TransactionMonitorView />;
      case 'storage':
        return <StorageInspectorView />;
      case 'logs':
        return <LogsView />;
      case 'settings':
        return <SettingsView />;
    }
  }

  return (
    <div className="flex min-h-screen bg-[#0B0D10] text-slate-100">
      {/* Desktop Sidebar */}
      <aside className="hidden w-64 shrink-0 flex-col border-r border-slate-800/80 bg-[#0E1116] lg:flex">
        <div className="flex h-16 items-center gap-3 border-b border-slate-800/80 px-5">
          <div className="flex h-8 w-8 items-center justify-center rounded-lg border border-amber-500/30 bg-amber-500/10 text-amber-400">
            <Database className="h-4 w-4" />
          </div>
          <span className="text-base font-semibold tracking-tight text-slate-100 whitespace-nowrap">
            JupiDB Studio
          </span>
        </div>

        <nav aria-label="Studio navigation" className="flex-1 space-y-1 p-3">
          {NAV_ITEMS.map((item) => {
            const Icon = item.icon;
            const active = item.id === activeView;
            return (
              <button
                key={item.id}
                type="button"
                onClick={() => setActiveView(item.id)}
                className={`flex w-full items-center gap-3 rounded-lg px-3 py-2.5 text-sm font-medium transition-colors whitespace-nowrap ${
                  active
                    ? 'bg-amber-500/10 text-amber-300'
                    : 'text-slate-400 hover:bg-slate-800/60 hover:text-slate-100'
                }`}
              >
                <Icon className="h-4 w-4 shrink-0" />
                <span>{item.label}</span>
              </button>
            );
          })}
        </nav>

        <div className="border-t border-slate-800/80 p-4 text-xs">
          <div className="flex items-center justify-between">
            <div>
              <div className="font-mono font-medium text-slate-200">{auth?.username}</div>
              <div className="text-slate-500">{auth?.role}</div>
            </div>
            <button
              type="button"
              onClick={handleSignOut}
              aria-label="Sign out"
              className="rounded-lg p-2 text-slate-400 transition-colors hover:bg-slate-800 hover:text-slate-100"
            >
              <LogOut className="h-4 w-4" />
            </button>
          </div>
        </div>
      </aside>

      {/* Mobile Drawer */}
      {mobileNavOpen && (
        <div className="fixed inset-0 z-50 flex lg:hidden">
          <div className="fixed inset-0 bg-black/70" onClick={() => setMobileNavOpen(false)} />
          <aside className="relative z-10 flex w-64 flex-col border-r border-slate-800 bg-[#0E1116]">
            <div className="flex h-14 items-center justify-between border-b border-slate-800 px-4">
              <span className="text-sm font-semibold text-slate-100">JupiDB Studio</span>
              <button
                type="button"
                onClick={() => setMobileNavOpen(false)}
                aria-label="Close navigation menu"
                className="p-1 text-slate-400"
              >
                <X className="h-4 w-4" />
              </button>
            </div>
            <nav className="flex-1 space-y-1 p-3">
              {NAV_ITEMS.map((item) => {
                const Icon = item.icon;
                const active = item.id === activeView;
                return (
                  <button
                    key={item.id}
                    type="button"
                    onClick={() => {
                      setActiveView(item.id);
                      setMobileNavOpen(false);
                    }}
                    className={`flex w-full items-center gap-3 rounded-lg px-3 py-2.5 text-sm font-medium ${
                      active ? 'bg-amber-500/10 text-amber-300' : 'text-slate-400'
                    }`}
                  >
                    <Icon className="h-4 w-4 shrink-0" />
                    <span>{item.label}</span>
                  </button>
                );
              })}
            </nav>
            <div className="border-t border-slate-800/80 p-4 text-xs">
              <div className="flex items-center justify-between">
                <div>
                  <div className="font-mono font-medium text-slate-200">{auth?.username}</div>
                  <div className="text-slate-500">{auth?.role}</div>
                </div>
                <button
                  type="button"
                  onClick={() => {
                    setMobileNavOpen(false);
                    void handleSignOut();
                  }}
                  aria-label="Sign out (mobile)"
                  className="rounded-lg p-2 text-slate-400 transition-colors hover:bg-slate-800 hover:text-slate-100"
                >
                  <LogOut className="h-4 w-4" />
                </button>
              </div>
            </div>
          </aside>
        </div>
      )}

      {/* Main Content Shell */}
      <div className="flex min-w-0 flex-1 flex-col">
        <header className="flex h-16 items-center justify-between gap-4 border-b border-slate-800/80 bg-[#0E1116]/60 px-6">
          <div className="flex items-center gap-3">
            <button
              type="button"
              onClick={() => setMobileNavOpen(true)}
              aria-label="Open navigation menu"
              className="rounded-lg border border-slate-800 p-2 text-slate-300 lg:hidden"
            >
              <Menu className="h-4 w-4" />
            </button>
            <div className="text-sm text-slate-400">
              <span>JupiDB</span>
              <span className="mx-2 text-slate-600">/</span>
              <span className="font-mono text-slate-200">{activeDb}</span>
              <span className="mx-2 text-slate-600">/</span>
              <span className="font-medium text-slate-100">{activeNav.label}</span>
            </div>
          </div>

          <div className="flex items-center gap-3">
            <label htmlFor="header-db-select" className="hidden text-xs text-slate-400 sm:inline">
              Database
            </label>
            <select
              id="header-db-select"
              value={activeDb}
              onChange={(e) => setActiveDatabase(e.target.value)}
              className="rounded-lg border border-slate-700 bg-[#12151B] px-3 py-1.5 font-mono text-xs text-slate-100 focus:border-amber-500 focus:outline-none"
            >
              {(dbsQuery.data ?? [{ name: activeDb }]).map((db) => (
                <option key={db.name} value={db.name}>
                  {db.name}
                </option>
              ))}
            </select>
          </div>
        </header>

        <main className="mx-auto w-full max-w-[1440px] flex-1 p-6">
          <AnimatePresence mode="wait">
            <motion.div
              key={activeView}
              initial={{ opacity: 0, y: 6 }}
              animate={{ opacity: 1, y: 0 }}
              exit={{ opacity: 0, y: -4 }}
              transition={{ duration: 0.16 }}
            >
              {renderMainView()}
            </motion.div>
          </AnimatePresence>
        </main>
      </div>
    </div>
  );
}
