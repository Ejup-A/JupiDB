import { useStudioStore } from './store';

export class ApiError extends Error {
  readonly status: number;
  readonly errorCode: string;
  readonly sqlState?: string;

  constructor(status: number, errorCode: string, message: string, sqlState?: string) {
    super(message);
    this.status = status;
    this.errorCode = errorCode;
    this.sqlState = sqlState;
  }
}

export async function apiFetch<T>(path: string, init: RequestInit = {}): Promise<T> {
  const token = useStudioStore.getState().auth?.token;
  const headers = new Headers(init.headers);
  if (!headers.has('Content-Type') && init.body) {
    headers.set('Content-Type', 'application/json');
  }
  if (token) {
    headers.set('Authorization', `Bearer ${token}`);
  }

  const res = await fetch(`/api/v1${path}`, {
    ...init,
    headers,
    cache: 'no-store',
  });

  if (res.status === 401 && path !== '/auth/login' && path !== '/auth/claim-admin') {
    const body = await res.json().catch(() => ({}));
    if (body?.errorCode === 'AUTH_ERROR' && !String(body?.message || '').includes('Insufficient role')) {
      useStudioStore.getState().setAuth(null);
    }
    throw new ApiError(res.status, body?.errorCode || 'AUTH_ERROR', body?.message || 'Unauthorized', body?.sqlState);
  }

  if (!res.ok) {
    const body = await res.json().catch(() => ({}));
    throw new ApiError(
      res.status,
      body?.errorCode || `HTTP_${res.status}`,
      body?.message || `Request failed with status ${res.status}`,
      body?.sqlState,
    );
  }

  return res.json() as Promise<T>;
}
