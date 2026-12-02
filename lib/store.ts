import { create } from 'zustand';
import type { QueryResultData } from './schemas';

export type StudioView =
  | 'overview'
  | 'sql'
  | 'explorer'
  | 'browser'
  | 'indexes'
  | 'transactions'
  | 'storage'
  | 'logs'
  | 'settings';

export interface SqlTab {
  id: string;
  title: string;
  sql: string;
  paramsJson: string;
  result: QueryResultData | null;
  error: string | null;
}

export interface AuthSession {
  token: string;
  username: string;
  role: 'ADMIN' | 'READ_WRITE' | 'READ_ONLY';
  expiresAtMs: number;
}

interface StudioState {
  auth: AuthSession | null;
  activeDatabase: string;
  activeView: StudioView;
  selectedTable: string | null;
  selectedIndex: { table: string; index: string } | null;
  sqlSessionId: string | null;
  activeTxId: number | null;
  tabs: SqlTab[];
  activeTabId: string;

  setAuth: (auth: AuthSession | null) => void;
  setActiveDatabase: (db: string) => void;
  setActiveView: (view: StudioView) => void;
  setSelectedTable: (table: string | null) => void;
  setSelectedIndex: (sel: { table: string; index: string } | null) => void;
  setSqlSessionState: (sessionId: string | null, activeTxId: number | null) => void;

  addTab: (title?: string, sql?: string) => void;
  closeTab: (id: string) => void;
  setActiveTab: (id: string) => void;
  updateTabSql: (id: string, sql: string) => void;
  updateTabParams: (id: string, paramsJson: string) => void;
  setTabOutcome: (id: string, result: QueryResultData | null, error: string | null) => void;
}

const DEFAULT_SQL = `-- Create a sample relational schema or query your tables
SHOW TABLES;`;

export const useStudioStore = create<StudioState>((set) => ({
  auth: null,
  activeDatabase: 'default',
  activeView: 'overview',
  selectedTable: null,
  selectedIndex: null,
  sqlSessionId: null,
  activeTxId: null,
  tabs: [
    {
      id: 'tab-1',
      title: 'Console 1',
      sql: DEFAULT_SQL,
      paramsJson: '[]',
      result: null,
      error: null,
    },
  ],
  activeTabId: 'tab-1',

  setAuth: (auth) =>
    set({
      auth,
      sqlSessionId: null,
      activeTxId: null,
    }),
  setActiveDatabase: (activeDatabase) =>
    set({
      activeDatabase,
      selectedTable: null,
      selectedIndex: null,
    }),
  setActiveView: (activeView) => set({ activeView }),
  setSelectedTable: (selectedTable) => set({ selectedTable }),
  setSelectedIndex: (selectedIndex) => set({ selectedIndex }),
  setSqlSessionState: (sqlSessionId, activeTxId) => set({ sqlSessionId, activeTxId }),

  addTab: (title, sql) =>
    set((state) => {
      const nextNum = state.tabs.length + 1;
      const id = `tab-${Date.now()}-${nextNum}`;
      const tab: SqlTab = {
        id,
        title: title || `Console ${nextNum}`,
        sql: sql ?? 'SELECT * FROM ',
        paramsJson: '[]',
        result: null,
        error: null,
      };
      return { tabs: [...state.tabs, tab], activeTabId: id };
    }),

  closeTab: (id) =>
    set((state) => {
      if (state.tabs.length <= 1) return state;
      const remaining = state.tabs.filter((t) => t.id !== id);
      const nextActive =
        state.activeTabId === id ? remaining[remaining.length - 1].id : state.activeTabId;
      return { tabs: remaining, activeTabId: nextActive };
    }),

  setActiveTab: (activeTabId) => set({ activeTabId }),

  updateTabSql: (id, sql) =>
    set((state) => ({
      tabs: state.tabs.map((t) => (t.id === id ? { ...t, sql } : t)),
    })),

  updateTabParams: (id, paramsJson) =>
    set((state) => ({
      tabs: state.tabs.map((t) => (t.id === id ? { ...t, paramsJson } : t)),
    })),

  setTabOutcome: (id, result, error) =>
    set((state) => ({
      tabs: state.tabs.map((t) => (t.id === id ? { ...t, result, error } : t)),
    })),
}));
