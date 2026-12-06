import { errorEnvelope } from '@cf/api-client';
import { createProxyHandler } from '@cf/api-client/server';
import { bffOptions } from '@/lib/bff-options';
import {
  METRICS_PERIOD_ERROR,
  metricsQueryError,
  SUPPORT_METRICS_API_PATH,
} from '@/lib/support/daily-metrics';

export const dynamic = 'force-dynamic';

const proxy = createProxyHandler(bffOptions);
const headers = { 'Cache-Control': 'private, no-store' };
const allowHeaders = { ...headers, Allow: 'GET, OPTIONS' };

export function OPTIONS() {
  return new Response(null, { status: 204, headers: allowHeaders });
}

export async function GET(request: Request) {
  const url = new URL(request.url);
  if (url.pathname !== SUPPORT_METRICS_API_PATH) {
    return Response.json(errorEnvelope('BFF_001', '존재하지 않는 경로입니다.'), {
      status: 404,
      headers,
    });
  }
  if (request.method !== 'GET') {
    return new Response(null, {
      status: 405,
      headers: allowHeaders,
    });
  }
  const invalid = metricsQueryError(url.searchParams);
  if (invalid) {
    return Response.json(errorEnvelope(invalid, METRICS_PERIOD_ERROR), { status: 400, headers });
  }

  const response = await proxy(request);
  response.headers.set('Cache-Control', headers['Cache-Control']);
  return response;
}
