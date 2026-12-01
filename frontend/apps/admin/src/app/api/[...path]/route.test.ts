import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  LEGAL_GENERATION_OPERATOR_HEADER,
  LEGAL_GENERATION_PATH,
  LEGAL_GENERATION_SESSION_CHANGED,
} from '@/lib/legal/generation';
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

describe('법률 문서 생성 시작 요청의 세션 일치 확인', () => {
  const KEY = '00000000-0000-4000-8000-000000000009';

  function request(path: string, method: string, cookieId?: string, expectedId?: string) {
    const headers = new Headers({ Origin: BASE, 'Idempotency-Key': KEY });
    if (cookieId) headers.set('Cookie', 'cf_admin_at=' + cookie(cookieId));
    if (expectedId) headers.set(LEGAL_GENERATION_OPERATOR_HEADER, expectedId);
    return new Request(BASE + path, { method, headers });
  }

  beforeEach(() => {
    vi.resetModules();
    upstream.mockReset().mockImplementation(async () => Response.json({ ok: true }));
    vi.stubGlobal('fetch', upstream);
  });
  afterEach(() => vi.unstubAllGlobals());

  it.each([
    [LEGAL_GENERATION_PATH, '200', '100'],
    [LEGAL_GENERATION_PATH, '100', undefined],
    [LEGAL_GENERATION_PATH, undefined, '100'],
    [LEGAL_GENERATION_PATH.replace('generations', 'gener%61tions') + ';example=1/', '200', '100'],
  ])('세션이 없거나 다르면 %s 요청을 중계하지 않는다', async (path, cookieId, expectedId) => {
    const { POST } = await import('./route');
    const response = await POST(request(path, 'POST', cookieId, expectedId));
    expect(response.status).toBe(401);
    expect(response.headers.get('Cache-Control')).toBe('no-store');
    expect(await response.json()).toMatchObject({
      dataHeader: { resultCode: LEGAL_GENERATION_SESSION_CHANGED },
    });
    expect(upstream).not.toHaveBeenCalled();
  });

  it('현재 세션의 Bearer와 멱등 키만 게이트웨이로 중계한다', async () => {
    const { POST } = await import('./route');
    const response = await POST(request(LEGAL_GENERATION_PATH, 'POST', '100', '100'));
    expect(response.status).toBe(200);
    const forwarded = new Headers(upstream.mock.calls[0]?.[1]?.headers);
    expect(forwarded.get('Authorization')).toBe('Bearer ' + cookie('100'));
    expect(forwarded.get('Idempotency-Key')).toBe(KEY);
    expect(forwarded.has(LEGAL_GENERATION_OPERATOR_HEADER)).toBe(false);
  });

  it('세션 헤더가 같아도 다른 출처의 POST를 중계하지 않는다', async () => {
    const { POST } = await import('./route');
    const crossOrigin = request(LEGAL_GENERATION_PATH, 'POST', '100', '100');
    crossOrigin.headers.set('Origin', 'https://foreign.example.test');
    expect((await POST(crossOrigin)).status).toBe(403);
    expect(upstream).not.toHaveBeenCalled();
  });

  it('본인 작업 조회와 기존 수동 저장 및 게시 경로에는 헤더를 요구하지 않는다', async () => {
    const { GET, POST, PUT } = await import('./route');
    const manual = '/api/v1/admin/store/legal-documents/TERMS/ko';
    expect((await GET(request(LEGAL_GENERATION_PATH + '/100', 'GET', '100'))).status).toBe(200);
    expect((await PUT(request(manual + '/draft', 'PUT', '100'))).status).toBe(200);
    expect((await POST(request(manual + '/publish', 'POST', '100'))).status).toBe(200);
    expect(upstream).toHaveBeenCalledTimes(3);
  });
});
