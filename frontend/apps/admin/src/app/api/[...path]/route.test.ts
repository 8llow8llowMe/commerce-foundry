import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  CONVERSATION_OPERATOR_HEADER,
  CONVERSATION_SESSION_CHANGED,
} from '@/lib/support/conversations';

const upstream = vi.fn<typeof fetch>();
const BASE = 'http://localhost:3001';
const PATH = '/api/v1/admin/support/conversations/123';
const cookie = (id: string) =>
  `fixture.${Buffer.from(JSON.stringify({ sub: id })).toString('base64url')}.fixture`;

function browserRequest(method: string, suffix: string, cookieId: string, expectedId?: string) {
  const headers = new Headers({ Cookie: `cf_admin_at=${cookie(cookieId)}`, Origin: BASE });
  if (expectedId) headers.set(CONVERSATION_OPERATOR_HEADER, expectedId);
  if (method === 'POST') headers.set('Idempotency-Key', '00000000-0000-4000-8000-000000000001');
  return new Request(BASE + PATH + suffix, { method, headers });
}

describe('상담 변경 요청의 세션 일치 확인', () => {
  beforeEach(() => {
    vi.resetModules();
    upstream.mockReset().mockResolvedValue(Response.json({ dataHeader: { success: true } }));
    vi.stubGlobal('fetch', upstream);
  });
  afterEach(() => vi.unstubAllGlobals());

  it.each([
    { method: 'POST', suffix: '/messages' },
    { method: 'PATCH', suffix: '/status' },
  ] as const)('$method $suffix 역할 계정 전환을 쓰기 전에 거절한다', async ({ method, suffix }) => {
    const handler = (await import('./route'))[method];
    const rejected = await handler(browserRequest(method, suffix, '200', '100'));
    expect(rejected.status).toBe(401);
    expect(await rejected.json()).toMatchObject({
      dataHeader: { resultCode: CONVERSATION_SESSION_CHANGED },
    });
    expect(upstream).not.toHaveBeenCalled();
  });

  it('현재 세션이 같으면 같은 쿠키의 Bearer와 멱등 키를 중계한다', async () => {
    const { POST } = await import('./route');
    const response = await POST(browserRequest('POST', '/messages', '100', '100'));
    expect(response.status).toBe(200);
    const forwarded = new Headers(upstream.mock.calls[0]?.[1]?.headers);
    expect(forwarded.get('Authorization')).toBe(`Bearer ${cookie('100')}`);
    expect(forwarded.get('Idempotency-Key')).toBe('00000000-0000-4000-8000-000000000001');
    expect(forwarded.has(CONVERSATION_OPERATOR_HEADER)).toBe(false);
  });

  it('기존 메시지 조회와 본인 수락은 세션 확인 헤더 없이 중계한다', async () => {
    const { GET, POST } = await import('./route');
    expect((await GET(browserRequest('GET', '/messages', '100'))).status).toBe(200);
    upstream.mockResolvedValueOnce(Response.json({ dataHeader: { success: true } }));
    expect((await POST(browserRequest('POST', '/assign', '100'))).status).toBe(200);
    expect(upstream).toHaveBeenCalledTimes(2);
  });
});
