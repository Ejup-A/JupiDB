import { NextRequest } from 'next/server';

const BACKEND_BASE = (process.env.JUPIDB_API_URL || 'http://127.0.0.1:8081').replace(/\/+$/, '');

async function proxyRequest(
  req: NextRequest,
  context: { params: Promise<{ path: string[] }> },
) {
  const { path } = await context.params;
  if (!path || path.some((seg) => seg === '..' || seg.includes('\\'))) {
    return Response.json(
      { errorCode: 'INVALID_PATH', message: 'Invalid API path' },
      { status: 400 },
    );
  }

  const targetUrl = `${BACKEND_BASE}/api/v1/${path.join('/')}${req.nextUrl.search}`;
  const headers = new Headers();
  const auth = req.headers.get('authorization');
  if (auth) headers.set('authorization', auth);
  const contentType = req.headers.get('content-type');
  if (contentType) headers.set('content-type', contentType);
  const accept = req.headers.get('accept');
  if (accept) headers.set('accept', accept);

  const hasBody = req.method !== 'GET' && req.method !== 'HEAD';
  const body = hasBody ? await req.arrayBuffer() : undefined;

  try {
    const upstream = await fetch(targetUrl, {
      method: req.method,
      headers,
      body: hasBody ? body : undefined,
      cache: 'no-store',
    });

    const respHeaders = new Headers();
    const upstreamType = upstream.headers.get('content-type');
    if (upstreamType) {
      respHeaders.set('content-type', upstreamType);
    }
    if (upstreamType?.includes('text/event-stream')) {
      respHeaders.set('cache-control', 'no-cache, no-transform');
      respHeaders.set('connection', 'keep-alive');
    }

    return new Response(upstream.body, {
      status: upstream.status,
      headers: respHeaders,
    });
  } catch {
    return Response.json(
      {
        errorCode: 'BACKEND_UNREACHABLE',
        sqlState: '08001',
        message: 'JupiDB server is currently unreachable. Ensure jupidb-server is running on port 8081.',
      },
      { status: 502 },
    );
  }
}

export async function GET(req: NextRequest, context: { params: Promise<{ path: string[] }> }) {
  return proxyRequest(req, context);
}

export async function POST(req: NextRequest, context: { params: Promise<{ path: string[] }> }) {
  return proxyRequest(req, context);
}

export async function PUT(req: NextRequest, context: { params: Promise<{ path: string[] }> }) {
  return proxyRequest(req, context);
}

export async function DELETE(req: NextRequest, context: { params: Promise<{ path: string[] }> }) {
  return proxyRequest(req, context);
}
