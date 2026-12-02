export function formatBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes < 0) return '0 B';
  if (bytes < 1024) return `${bytes} B`;
  const units = ['KB', 'MB', 'GB', 'TB'];
  let val = bytes / 1024;
  let idx = 0;
  while (val >= 1024 && idx < units.length - 1) {
    val /= 1024;
    idx++;
  }
  return `${val.toFixed(val >= 100 ? 0 : 1)} ${units[idx]}`;
}

export function formatDuration(ms: number): string {
  if (!Number.isFinite(ms) || ms < 0) return '0.00 ms';
  if (ms < 1000) return `${ms.toFixed(2)} ms`;
  return `${(ms / 1000).toFixed(2)} s`;
}

export function formatUptime(ms: number): string {
  if (!Number.isFinite(ms) || ms < 0) return '0s';
  const totalSec = Math.floor(ms / 1000);
  const hours = Math.floor(totalSec / 3600);
  const mins = Math.floor((totalSec % 3600) / 60);
  const secs = totalSec % 60;
  if (hours > 0) return `${hours}h ${mins}m ${secs}s`;
  if (mins > 0) return `${mins}m ${secs}s`;
  return `${secs}s`;
}

export function parseParamList(rawJson: string): unknown[] {
  const trimmed = rawJson.trim();
  if (!trimmed) return [];
  const parsed: unknown = JSON.parse(trimmed);
  if (!Array.isArray(parsed)) {
    throw new Error('Prepared parameters must be a JSON array, e.g. [1, "Ada"]');
  }
  return parsed;
}

export function serializeToCsv(columns: { name: string }[], rows: unknown[][]): string {
  const escapeCell = (val: unknown): string => {
    if (val === null || val === undefined) return '';
    const str = typeof val === 'object' ? JSON.stringify(val) : String(val);
    if (/[",\n\r]/.test(str)) {
      return `"${str.replace(/"/g, '""')}"`;
    }
    return str;
  };
  const header = columns.map((c) => escapeCell(c.name)).join(',');
  const lines = rows.map((r) => r.map((cell) => escapeCell(cell)).join(','));
  return [header, ...lines].join('\n');
}

export function coerceCellInput(raw: string, dataType: string): unknown {
  if (raw === '' && dataType !== 'VARCHAR') {
    return null;
  }
  switch (dataType.toUpperCase()) {
    case 'INT':
    case 'BIGINT': {
      const n = Number(raw);
      if (!Number.isInteger(n)) {
        throw new Error(`Expected integer value for ${dataType}`);
      }
      return n;
    }
    case 'DOUBLE': {
      const n = Number(raw);
      if (!Number.isFinite(n)) {
        throw new Error('Expected numeric value for DOUBLE');
      }
      return n;
    }
    case 'BOOLEAN': {
      const lower = raw.trim().toLowerCase();
      if (lower === 'true' || lower === '1') return true;
      if (lower === 'false' || lower === '0') return false;
      throw new Error('Expected true/false for BOOLEAN');
    }
    case 'TIMESTAMP': {
      const n = Number(raw);
      if (Number.isFinite(n) && raw.trim() !== '') return Math.trunc(n);
      const parsed = Date.parse(raw);
      if (Number.isNaN(parsed)) throw new Error('Expected epoch ms or ISO timestamp');
      return parsed;
    }
    default:
      return raw;
  }
}

export function extractExplainTarget(sqlText: string): string {
  const statements: string[] = [];
  let current = '';
  let inSingleQuote = false;
  let inLineComment = false;

  for (let i = 0; i < sqlText.length; i++) {
    const ch = sqlText[i];
    const next = i + 1 < sqlText.length ? sqlText[i + 1] : '';

    if (inLineComment) {
      if (ch === '\n') {
        inLineComment = false;
        current += ch;
      }
      continue;
    }

    if (!inSingleQuote && ch === '-' && next === '-') {
      inLineComment = true;
      i++;
      continue;
    }

    if (ch === "'") {
      if (inSingleQuote && next === "'") {
        current += "''";
        i++;
        continue;
      }
      inSingleQuote = !inSingleQuote;
      current += ch;
      continue;
    }

    if (!inSingleQuote && ch === ';') {
      const stmt = current.trim();
      if (stmt) statements.push(stmt);
      current = '';
      continue;
    }

    current += ch;
  }

  const tail = current.trim();
  if (tail) statements.push(tail);
  if (statements.length === 0) return sqlText.trim();

  const stripExplain = (stmt: string) => stmt.replace(/^EXPLAIN\s+/i, '').trim();
  const selectStatements = statements.filter((stmt) => /^SELECT\b/i.test(stripExplain(stmt)));
  const chosen =
    selectStatements.length > 0
      ? selectStatements[selectStatements.length - 1]
      : statements[statements.length - 1];

  return `EXPLAIN ${stripExplain(chosen)}`;
}

