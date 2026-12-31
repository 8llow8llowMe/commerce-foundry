import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createPageImagePreviewStore } from '@/app/grid-preview-prototype/page-image-preview';
import { FINDING_EXPLANATION_PATH } from '@/lib/assistant/findings/explanation';
import {
  ASSISTANT_QUESTION_OPERATOR_HEADER,
  ASSISTANT_QUESTION_PATH,
  ASSISTANT_QUESTION_SESSION_CHANGED,
} from '@/lib/assistant/question-intake';
import { SALES_INQUIRY_PATH } from '@/lib/assistant/sales-inquiry';
import {
  APPLY_PATH,
  applyJobPath,
  DETAIL_IMAGE_OPERATOR_HEADER,
  DETAIL_IMAGE_SESSION_CHANGED,
  imageViewsPath,
  TRANSFER_PATH,
  transferJobPath,
} from '@/lib/cafe24-detail-image/contract';
import {
  PREFLIGHT_OPERATOR_HEADER,
  PREFLIGHT_REGISTRATION_PATH,
  PREFLIGHT_SESSION_CHANGED,
} from '@/lib/cafe24-preflight/contract';
import {
  LEGAL_GENERATION_OPERATOR_HEADER,
  LEGAL_GENERATION_PATH,
  LEGAL_GENERATION_SESSION_CHANGED,
} from '@/lib/legal/generation';
import {
  SALES_REPORT_OPERATOR_HEADER,
  SALES_REPORT_SESSION_CHANGED,
} from '@/lib/sales-report/query';
import {
  REORDER_EXPLANATION_OPERATOR_HEADER,
  REORDER_EXPLANATION_PATH,
  REORDER_EXPLANATION_SESSION_CHANGED,
} from '@/lib/stock/reorder-explanation';
import {
  CONVERSATION_OPERATOR_HEADER,
  CONVERSATION_SESSION_CHANGED,
} from '@/lib/support/conversations';

const upstream = vi.fn<typeof fetch>();
const BASE = 'http://localhost:3001';
const PATH = '/api/v1/admin/support/conversations/123';
const cookie = (id: string) =>
  `fixture.${Buffer.from(JSON.stringify({ sub: id })).toString('base64url')}.fixture`;

function browserRequest(
  method: string,
  suffix: string,
  cookieId: string | null,
  expectedId?: string,
) {
  const headers = new Headers({ Origin: BASE });
  if (cookieId) headers.set('Cookie', `cf_admin_at=${cookie(cookieId)}`);
  if (expectedId) headers.set(CONVERSATION_OPERATOR_HEADER, expectedId);
  if (method === 'POST') headers.set('Idempotency-Key', '00000000-0000-4000-8000-000000000001');
  return new Request(BASE + PATH + suffix, { method, headers });
}

describe('페이지 이미지 미리보기 취소', () => {
  const pageId = '101';
  const firstAsset = '00000000-0000-4000-8000-000000000001';
  const nextAsset = '00000000-0000-4000-8000-000000000002';
  const pagePath = `/api/v1/admin/pages/${pageId}`;
  const firstPath = `${pagePath}/assets/${firstAsset}`;

  beforeEach(() => {
    vi.resetModules();
    upstream.mockReset().mockImplementation(async () => Response.json({ ok: true }));
    vi.stubGlobal('fetch', upstream);
  });
  afterEach(() => vi.unstubAllGlobals());

  it('이미지 교체와 편집기 정리가 각각의 게이트웨이 요청을 취소한다', async () => {
    const { GET } = await import('./route');
    const gatewayAborts: AbortSignal[] = [];
    upstream.mockImplementation((_input, init) => {
      const signal = init?.signal;
      if (!signal) return Promise.reject(new Error('미리보기 요청의 취소 신호가 없습니다.'));
      return new Promise((_resolve, reject) => {
        signal.addEventListener(
          'abort',
          () => {
            gatewayAborts.push(signal);
            reject(signal.reason);
          },
          { once: true },
        );
      });
    });
    const browserFetch = vi.fn<typeof fetch>(async (input, init) => {
      const headers = new Headers(init?.headers);
      headers.set('Cookie', `cf_admin_at=${cookie('100')}`);
      return GET(new Request(new URL(String(input), BASE), { ...init, headers }));
    });
    const store = createPageImagePreviewStore({ fetchImpl: browserFetch });

    try {
      const releaseFirst = store.retain(pageId, firstAsset);
      await Promise.resolve();
      expect(upstream).toHaveBeenCalledTimes(1);
      const [firstUrl, firstInit] = upstream.mock.calls[0]!;
      const firstSignal = firstInit?.signal;
      expect(new URL(String(firstUrl)).pathname).toBe(firstPath);
      expect(new Headers(firstInit?.headers).get('Authorization')).toBe(`Bearer ${cookie('100')}`);
      expect(firstSignal?.aborted).toBe(false);

      releaseFirst();
      store.retain(pageId, nextAsset);
      await Promise.resolve();
      expect(upstream).toHaveBeenCalledTimes(2);
      const [nextUrl, nextInit] = upstream.mock.calls[1]!;
      const nextSignal = nextInit?.signal;
      expect(new URL(String(nextUrl)).pathname).toBe(`${pagePath}/assets/${nextAsset}`);
      expect(gatewayAborts).toEqual([firstSignal]);
      expect(nextSignal).not.toBe(firstSignal);
      expect(nextSignal?.aborted).toBe(false);

      store.dispose();
      expect(gatewayAborts).toEqual([firstSignal, nextSignal]);
      await Promise.all(browserFetch.mock.results.map(({ value }) => value));
      expect(upstream).toHaveBeenCalledTimes(2);
    } finally {
      store.dispose();
    }
  });

  it.each([
    ['GET', pagePath],
    ['GET', firstPath + '/extra'],
    ['PATCH', firstPath],
  ] as const)('%s %s 요청의 취소 신호는 게이트웨이에 전달하지 않는다', async (method, path) => {
    const handler = (await import('./route'))[method];
    const controller = new AbortController();
    const response = handler(new Request(BASE + path, { method, signal: controller.signal }));
    controller.abort();

    expect((await response).status).toBe(200);
    expect(upstream).toHaveBeenCalledTimes(1);
    expect(upstream.mock.calls[0]?.[1]?.signal).toBeUndefined();
  });
});

describe('상담 요청의 세션 일치 확인', () => {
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
    const messages = await GET(browserRequest('GET', '/messages', '100'));
    expect(messages.status).toBe(200);
    expect(messages.headers.get('Cache-Control')).toBe('private, no-store');
    upstream.mockResolvedValueOnce(Response.json({ dataHeader: { success: true } }));
    expect((await POST(browserRequest('POST', '/assign', '100'))).status).toBe(200);
    expect(upstream).toHaveBeenCalledTimes(2);
  });

  it('대기 큐의 분 경계, 기준 시각, 페이지를 기존 어드민 세션으로 중계한다', async () => {
    const { GET } = await import('./route');
    const path = '/api/v1/admin/support/conversations';
    const query = new URLSearchParams({
      status: 'WAITING_AGENT',
      page: '2',
      size: '20',
      waitMinMinutes: '5',
      waitMaxMinutes: '15',
      waitAsOf: '2026-12-01T01:00:00.123456Z',
    });
    const response = await GET(
      new Request(`${BASE}${path}?${query}`, {
        headers: { Cookie: `cf_admin_at=${cookie('100')}` },
      }),
    );
    expect(response.status).toBe(200);
    expect(upstream).toHaveBeenCalledOnce();
    const [url, init] = upstream.mock.calls[0]!;
    const target = new URL(String(url));
    expect(target.pathname).toBe(path);
    expect(target.searchParams.toString()).toBe(query.toString());
    expect(new Headers(init?.headers).get('Authorization')).toBe(`Bearer ${cookie('100')}`);
  });

  it.each(['', '/messages?cursor=21'])('상담 조회 %s의 계정과 캐시를 제한한다', async (suffix) => {
    const { GET } = await import('./route');
    const rejected = await GET(browserRequest('GET', suffix, '200', '100'));
    expect(rejected.status).toBe(401);
    expect(rejected.headers.get('Cache-Control')).toBe('private, no-store');
    expect(await rejected.json()).toMatchObject({
      dataHeader: { resultCode: CONVERSATION_SESSION_CHANGED },
    });
    expect(upstream).not.toHaveBeenCalled();

    upstream.mockResolvedValueOnce(
      Response.json(
        { dataHeader: { success: true } },
        { headers: { 'Cache-Control': 'public, max-age=60' } },
      ),
    );
    const response = await GET(browserRequest('GET', suffix, '100', '100'));
    expect(response.status).toBe(200);
    expect(response.headers.get('Cache-Control')).toBe('private, no-store');
    const [url, init] = upstream.mock.calls[0]!;
    expect(String(url)).toContain(PATH + suffix);
    const forwarded = new Headers(init?.headers);
    expect(forwarded.get('Authorization')).toBe(`Bearer ${cookie('100')}`);
    expect(forwarded.has(CONVERSATION_OPERATOR_HEADER)).toBe(false);
  });

  it('AI 답변 조회도 화면 계정을 대조하고 개인 캐시로만 둔다', async () => {
    const { GET } = await import('./route');
    const suffix = '/ai-answers?cursor=0&size=20';
    const rejected = await GET(browserRequest('GET', suffix, '200', '100'));
    expect(rejected.status).toBe(401);
    expect(await rejected.json()).toMatchObject({
      dataHeader: { resultCode: CONVERSATION_SESSION_CHANGED },
    });
    expect(upstream).not.toHaveBeenCalled();

    const response = await GET(browserRequest('GET', suffix, '100', '100'));
    expect(response.headers.get('Cache-Control')).toBe('private, no-store');
    expect(String(upstream.mock.calls[0]?.[0])).toContain(PATH + suffix);
  });

  it('AI 답변 피드백 등록은 화면 계정 헤더가 없거나 다르면 게이트웨이에 닿지 않는다', async () => {
    const { POST } = await import('./route');
    const suffix = '/messages/31/feedback';
    expect((await POST(browserRequest('POST', suffix, '100'))).status).toBe(401);
    expect((await POST(browserRequest('POST', suffix, '200', '100'))).status).toBe(401);
    expect(upstream).not.toHaveBeenCalled();

    expect((await POST(browserRequest('POST', suffix, '100', '100'))).status).toBe(200);
    const forwarded = new Headers(upstream.mock.calls[0]?.[1]?.headers);
    expect(forwarded.get('Authorization')).toBe(`Bearer ${cookie('100')}`);
    expect(forwarded.has(CONVERSATION_OPERATOR_HEADER)).toBe(false);
  });

  it('본문 삭제 보류 조회는 화면 계정을 대조하고 개인 캐시로만 둔다', async () => {
    const { GET } = await import('./route');
    const suffix = '/retention-holds';
    const rejected = await GET(browserRequest('GET', suffix, '200', '100'));
    expect(rejected.status).toBe(401);
    expect(rejected.headers.get('Cache-Control')).toBe('private, no-store');
    expect(await rejected.json()).toMatchObject({
      dataHeader: { resultCode: CONVERSATION_SESSION_CHANGED },
    });
    expect(upstream).not.toHaveBeenCalled();

    upstream.mockResolvedValueOnce(
      Response.json(
        { dataHeader: { success: true } },
        { headers: { 'Cache-Control': 'public, max-age=60' } },
      ),
    );
    const response = await GET(browserRequest('GET', suffix, '100', '100'));
    expect(response.headers.get('Cache-Control')).toBe('private, no-store');
    expect(String(upstream.mock.calls[0]?.[0])).toContain(PATH + suffix);
  });

  it.each(['/retention-holds', '/retention-holds/31/release'])(
    '본문 삭제 보류 쓰기 %s 는 화면 계정 헤더가 없거나 다르면 게이트웨이에 닿지 않는다',
    async (suffix) => {
      const { POST } = await import('./route');
      for (const expected of [undefined, '100']) {
        const rejected = await POST(browserRequest('POST', suffix, '200', expected));
        expect(rejected.status).toBe(401);
        expect(await rejected.json()).toMatchObject({
          dataHeader: { resultCode: CONVERSATION_SESSION_CHANGED },
        });
      }
      expect(upstream).not.toHaveBeenCalled();

      expect((await POST(browserRequest('POST', suffix, '100', '100'))).status).toBe(200);
      expect(String(upstream.mock.calls[0]?.[0])).toContain(PATH + suffix);
      const forwarded = new Headers(upstream.mock.calls[0]?.[1]?.headers);
      expect(forwarded.get('Authorization')).toBe(`Bearer ${cookie('100')}`);
      expect(forwarded.has(CONVERSATION_OPERATOR_HEADER)).toBe(false);
    },
  );

  it.each([
    '/api/v1/admin/support/message-feedbacks?from=2026-11-01&to=2026-12-01&size=20',
    '/api/v1/admin/support/feedback/summary?from=2026-11-01&to=2026-12-01',
  ])('메모 · AI 본문이 담긴 품질 조회 %s 는 개인 캐시로만 둔다', async (path) => {
    const { GET } = await import('./route');
    upstream.mockResolvedValueOnce(
      Response.json(
        { dataHeader: { success: true } },
        { headers: { 'Cache-Control': 'public, max-age=60' } },
      ),
    );
    const response = await GET(
      new Request(BASE + path, { headers: { Cookie: `cf_admin_at=${cookie('100')}` } }),
    );
    expect(response.status).toBe(200);
    expect(response.headers.get('Cache-Control')).toBe('private, no-store');
  });

  it('화면 계정을 지정한 조회에 어드민 쿠키가 없으면 중계하지 않는다', async () => {
    const { GET } = await import('./route');
    const response = await GET(browserRequest('GET', '/messages', null, '100'));
    expect(response.status).toBe(401);
    expect(response.headers.get('Cache-Control')).toBe('private, no-store');
    expect(await response.json()).toMatchObject({
      dataHeader: { resultCode: CONVERSATION_SESSION_CHANGED },
    });
    expect(upstream).not.toHaveBeenCalled();
  });

  it('화면 계정을 지정한 수락이 계정 전환 뒤에는 게이트웨이에 닿지 않는다', async () => {
    const { POST } = await import('./route');
    const rejected = await POST(browserRequest('POST', '/assign', '200', '100'));
    expect(rejected.status).toBe(401);
    expect(rejected.headers.get('Cache-Control')).toBe('no-store');
    expect(await rejected.json()).toMatchObject({
      dataHeader: { resultCode: CONVERSATION_SESSION_CHANGED },
    });
    expect(upstream).not.toHaveBeenCalled();

    expect((await POST(browserRequest('POST', '/assign', '100', '100'))).status).toBe(200);
    const forwarded = new Headers(upstream.mock.calls[0]?.[1]?.headers);
    expect(forwarded.get('Authorization')).toBe(`Bearer ${cookie('100')}`);
    expect(forwarded.has(CONVERSATION_OPERATOR_HEADER)).toBe(false);
  });
});

describe('법률 문서 생성 작업의 세션 일치 확인', () => {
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

  it.each([
    ['GET', '/100'],
    ['POST', '/100/cancel'],
    ['POST', '/100/review'],
    ['POST', '/100/can%63el;example=1/'],
  ] as const)('%s %s 요청에는 현재 계정과 일치하는 헤더가 필요하다', async (method, suffix) => {
    const handlers = await import('./route');
    const handle = handlers[method];
    const path = LEGAL_GENERATION_PATH + suffix;
    for (const operator of [undefined, '200']) {
      const result = await handle(request(path, method, '100', operator));
      expect(result.status).toBe(401);
    }
    expect(upstream).not.toHaveBeenCalled();

    expect((await handle(request(path, method, '100', '100'))).status).toBe(200);
    const forwarded = new Headers(upstream.mock.calls[0]?.[1]?.headers);
    expect(forwarded.get('Authorization')).toBe('Bearer ' + cookie('100'));
    expect(forwarded.has(LEGAL_GENERATION_OPERATOR_HEADER)).toBe(false);
  });

  it('기존 수동 저장 및 게시 경로에는 생성 작업 헤더를 요구하지 않는다', async () => {
    const { POST, PUT } = await import('./route');
    const manual = '/api/v1/admin/store/legal-documents/TERMS/ko';
    expect((await PUT(request(manual + '/draft', 'PUT', '100'))).status).toBe(200);
    expect((await POST(request(manual + '/publish', 'POST', '100'))).status).toBe(200);
    expect(upstream).toHaveBeenCalledTimes(2);
  });
});

describe('매출 리포트 생성 요청의 세션 일치 확인', () => {
  const path = '/api/v1/admin/reports/sales?period=WEEKLY&date=2026-11-18';

  function request(method: string, expectedId?: string, origin = BASE) {
    const headers = new Headers({ Cookie: `cf_admin_at=${cookie('200')}`, Origin: origin });
    if (expectedId) headers.set(SALES_REPORT_OPERATOR_HEADER, expectedId);
    headers.set('Idempotency-Key', '00000000-0000-4000-8000-000000000001');
    return new Request(BASE + path, { method, headers });
  }

  beforeEach(() => {
    vi.resetModules();
    upstream.mockReset().mockResolvedValue(Response.json({ dataHeader: { success: true } }));
    vi.stubGlobal('fetch', upstream);
  });
  afterEach(() => vi.unstubAllGlobals());

  it.each(['100', undefined])(
    '화면 계정 %s와 쿠키가 다르면 생성 POST를 중계하지 않는다',
    async (id) => {
      const { POST } = await import('./route');
      const rejected = await POST(request('POST', id));
      expect(rejected.status).toBe(401);
      expect(rejected.headers.get('Cache-Control')).toBe('no-store');
      expect(await rejected.json()).toMatchObject({
        dataHeader: { resultCode: SALES_REPORT_SESSION_CHANGED },
      });
      expect(upstream).not.toHaveBeenCalled();
    },
  );

  it('같은 쿠키로 기간과 요청 키를 넘기며 세션 확인 헤더는 BFF에서 소비한다', async () => {
    const { POST } = await import('./route');
    expect((await POST(request('POST', '200'))).status).toBe(200);
    const [url, init] = upstream.mock.calls[0]!;
    expect(String(url)).toContain(path);
    const forwarded = new Headers(init?.headers);
    expect(forwarded.get('Authorization')).toBe(`Bearer ${cookie('200')}`);
    expect(forwarded.get('Idempotency-Key')).toBe('00000000-0000-4000-8000-000000000001');
    expect(forwarded.has(SALES_REPORT_OPERATOR_HEADER)).toBe(false);
  });

  it('생성 요청 세션 검사를 기존 same-origin 검사와 따로 적용한다', async () => {
    const { POST } = await import('./route');
    const response = await POST(request('POST', '200', 'https://fixture.example'));
    expect(response.status).toBe(403);
    expect(upstream).not.toHaveBeenCalled();
  });

  it.each([
    { method: 'PATCH', target: '/api/v1/admin/reports/sales' },
    { method: 'POST', target: '/api/v1/admin/reports/sales/export' },
  ] as const)(
    '$method $target에는 생성 세션 헤더를 요구하지 않는다',
    async ({ method, target }) => {
      const handler = (await import('./route'))[method];
      const { headers } = request(method);
      const response = await handler(new Request(BASE + target, { method, headers }));
      expect(response.status).toBe(200);
      expect(upstream).toHaveBeenCalledOnce();
    },
  );

  it('저장된 리포트 조회는 생성 요청 세션 확인 없이 중계한다', async () => {
    const { GET } = await import('./route');
    expect((await GET(request('GET'))).status).toBe(200);
    expect(upstream).toHaveBeenCalledOnce();
  });
});

describe('상품 CSV 사전 검증의 세션 일치 확인', () => {
  const download = '/api/v1/admin/jobs/111/result-download';
  const key = '00000000-0000-4000-8000-000000000019';

  function request(path: string, cookieId: string | null, actor?: string, origin = BASE) {
    const headers = new Headers({ Origin: origin, 'Idempotency-Key': key });
    if (cookieId) headers.set('Cookie', `cf_admin_at=${cookie(cookieId)}`);
    if (actor !== undefined) headers.set(PREFLIGHT_OPERATOR_HEADER, actor);
    return new Request(BASE + path, { method: 'POST', headers });
  }

  beforeEach(() => {
    vi.resetModules();
    upstream.mockReset().mockImplementation(async () => Response.json({ ok: true }));
    vi.stubGlobal('fetch', upstream);
  });
  afterEach(() => vi.unstubAllGlobals());

  it.each([
    [PREFLIGHT_REGISTRATION_PATH, '200', '100'],
    [PREFLIGHT_REGISTRATION_PATH, '100', undefined],
    [PREFLIGHT_REGISTRATION_PATH, null, '100'],
    [PREFLIGHT_REGISTRATION_PATH.replace('product', 'prod%75ct') + ';param=1/', '200', '100'],
    [download, '200', '100'],
    [download, null, '100'],
    [download.replace('download', 'down%6coad') + '/', '200', '100'],
  ] as const)('화면 계정이 없거나 바뀌면 %s 요청을 차단한다', async (path, cookieId, actor) => {
    const { POST } = await import('./route');
    const response = await POST(request(path, cookieId, actor));
    expect(response.status).toBe(401);
    expect(await response.json()).toMatchObject({
      dataHeader: { resultCode: PREFLIGHT_SESSION_CHANGED },
    });
    expect(response.headers.get('Cache-Control')).toContain('no-store');
    expect(upstream).not.toHaveBeenCalled();
  });

  it.each([PREFLIGHT_REGISTRATION_PATH, download])(
    '세션 일치 시 %s를 중계하고 화면 계정 헤더를 제거한다',
    async (path) => {
      const { POST } = await import('./route');
      const response = await POST(request(path, '100', '100'));
      expect(response.status).toBe(200);
      const [url, init] = upstream.mock.calls[0]!;
      expect(String(url)).toContain(path);
      const forwarded = new Headers(init?.headers);
      expect(forwarded.get('Authorization')).toBe(`Bearer ${cookie('100')}`);
      expect(forwarded.get('Idempotency-Key')).toBe(key);
      expect(forwarded.has(PREFLIGHT_OPERATOR_HEADER)).toBe(false);
      if (path === download)
        expect(response.headers.get('Cache-Control')).toBe('private, no-store');
    },
  );

  it('일반 작업 결과 발급 및 기존 작업 경로에 사전 검증 계정 헤더를 요구하지 않는다', async () => {
    const { POST } = await import('./route');
    expect((await POST(request(download, '100'))).status).toBe(200);
    expect((await POST(request('/api/v1/admin/jobs/111/cancel', '100', '200'))).status).toBe(200);
    expect(upstream).toHaveBeenCalledTimes(2);
  });

  it('사전 검증 계정이 같아도 다른 출처의 요청을 거절한다', async () => {
    const { POST } = await import('./route');
    const crossOrigin = request(
      PREFLIGHT_REGISTRATION_PATH,
      '100',
      '100',
      'https://foreign.example',
    );
    expect((await POST(crossOrigin)).status).toBe(403);
    expect(upstream).not.toHaveBeenCalled();
  });
});

describe('카페24 상세 이미지 요청의 세션 일치 확인', () => {
  const views = imageViewsPath('111');
  const key = '00000000-0000-4000-8000-000000000020';

  function request(
    path: string,
    cookieId: string | null,
    actor?: string,
    { origin = BASE, header = DETAIL_IMAGE_OPERATOR_HEADER } = {},
  ) {
    const headers = new Headers({ Origin: origin, 'Idempotency-Key': key });
    if (cookieId) headers.set('Cookie', `cf_admin_at=${cookie(cookieId)}`);
    if (actor !== undefined) headers.set(header, actor);
    return new Request(BASE + path, { method: 'POST', headers });
  }

  beforeEach(() => {
    vi.resetModules();
    upstream
      .mockReset()
      .mockImplementation(async () =>
        Response.json({ ok: true }, { headers: { 'Cache-Control': 'public, max-age=60' } }),
      );
    vi.stubGlobal('fetch', upstream);
  });
  afterEach(() => vi.unstubAllGlobals());

  const variants = [TRANSFER_PATH, APPLY_PATH, views].flatMap((path) => [
    path,
    path + '/',
    path + ';x',
    path + ';x=1/',
    path + ';a%2Fb',
    path.replace('/jobs/', '//jobs//'),
    path.replace('/jobs/', '/jobs;x/'),
    path.replace('cafe24', 'c%61fe24'),
    path.replace('/cafe24', '%2Fcafe24'),
  ]);
  it.each(variants)('화면 계정이 없거나 다르면 %s 를 중계하지 않는다', async (path) => {
    const { POST } = await import('./route');
    for (const sent of [
      request(path, '100'),
      request(path, '200', '100'),
      request(path, null, '100'),
      request(path, '100', '100', { header: PREFLIGHT_OPERATOR_HEADER }),
    ]) {
      const response = await POST(sent);
      expect(response.status).toBe(401);
      expect(response.headers.get('Cache-Control')).toBe('private, no-store');
      expect(await response.json()).toMatchObject({
        dataHeader: { resultCode: DETAIL_IMAGE_SESSION_CHANGED },
      });
    }
    expect(upstream).not.toHaveBeenCalled();
  });

  it.each([TRANSFER_PATH, APPLY_PATH, views])(
    '계정이 같으면 %s 를 중계하고 응답을 저장하지 않게 한다',
    async (path) => {
      const { POST } = await import('./route');
      const response = await POST(request(path, '100', '100'));
      expect(response.status).toBe(200);
      expect(response.headers.get('Cache-Control')).toBe('private, no-store');
      const [url, init] = upstream.mock.calls[0]!;
      expect(new URL(String(url)).pathname).toBe(path);
      const forwarded = new Headers(init?.headers);
      expect(forwarded.get('Authorization')).toBe(`Bearer ${cookie('100')}`);
      expect(forwarded.get('Idempotency-Key')).toBe(key);
      expect(forwarded.has(DETAIL_IMAGE_OPERATOR_HEADER)).toBe(false);
    },
  );

  it('다른 출처는 막고, 다른 작업 경로에는 이 헤더를 요구하지 않는다', async () => {
    const { GET, POST } = await import('./route');
    const foreign = request(views, '100', '100', { origin: 'https://foreign.example' });
    expect((await POST(foreign)).status).toBe(403);
    expect(upstream).not.toHaveBeenCalled();
    expect((await POST(request('/api/v1/admin/jobs/111/cancel', '100'))).status).toBe(200);
    expect((await POST(request('/api/v1/admin/jobs/111/result-download', '100'))).status).toBe(200);
    const list = new Request(`${BASE}/api/v1/admin/jobs?type=CAFE24_DETAIL_IMAGE_TRANSFER`);
    expect((await GET(list)).status).toBe(200);
  });

  it.each([transferJobPath('111'), applyJobPath('111')])(
    '조회 %s 는 화면 계정 없이 중계하고 저장 금지를 그대로 넘긴다',
    async (path) => {
      const { GET } = await import('./route');
      upstream.mockResolvedValueOnce(
        Response.json({ ok: true }, { headers: { 'Cache-Control': 'no-store' } }),
      );
      const response = await GET(
        new Request(BASE + path, { headers: { Cookie: `cf_admin_at=${cookie('100')}` } }),
      );
      expect(response.status).toBe(200);
      expect(response.headers.get('Cache-Control')).toBe('no-store');
      const [url, init] = upstream.mock.calls[0]!;
      expect(new URL(String(url)).pathname).toBe(path);
      expect(new Headers(init?.headers).get('Authorization')).toBe(`Bearer ${cookie('100')}`);
    },
  );
});

describe('재주문 추천 설명 요청의 세션 일치 확인', () => {
  const body = JSON.stringify({ skuId: '229201', calculatedAt: '2026-12-02T05:25:00.654321Z' });

  function request({
    method = 'POST',
    path = REORDER_EXPLANATION_PATH,
    actor,
    cookieId = '200',
    origin = BASE,
  }: {
    method?: string;
    path?: string;
    actor?: string;
    cookieId?: string | null;
    origin?: string;
  } = {}) {
    const headers = new Headers({ Origin: origin });
    if (cookieId) headers.set('Cookie', `cf_admin_at=${cookie(cookieId)}`);
    if (actor !== undefined) headers.set(REORDER_EXPLANATION_OPERATOR_HEADER, actor);
    if (method === 'POST') headers.set('Content-Type', 'application/json');
    return new Request(BASE + path, {
      method,
      headers,
      body: method === 'POST' ? body : undefined,
    });
  }

  beforeEach(() => {
    vi.resetModules();
    upstream.mockReset().mockImplementation(async () => Response.json({ ok: true }));
    vi.stubGlobal('fetch', upstream);
  });
  afterEach(() => vi.unstubAllGlobals());

  it.each([
    { actor: '100' },
    { actor: undefined },
    { actor: '200', cookieId: null },
    { actor: '100', path: REORDER_EXPLANATION_PATH + '/' },
    {
      actor: '100',
      path: REORDER_EXPLANATION_PATH.replace('explanations', 'expl%61nations') + ';p=1',
    },
    { path: REORDER_EXPLANATION_PATH.replace('/explanations', '//explanations') },
  ])('운영자 정보가 현재 쿠키와 일치하지 않으면 설명 POST를 막는다 %j', async (init) => {
    const { POST } = await import('./route');
    const rejected = await POST(request(init));
    expect(rejected.status).toBe(401);
    expect(rejected.headers.get('Cache-Control')).toBe('no-store');
    expect(await rejected.json()).toMatchObject({
      dataHeader: { resultCode: REORDER_EXPLANATION_SESSION_CHANGED },
    });
    expect(upstream).not.toHaveBeenCalled();
  });

  it('같은 출처와 세션이면 본문과 쿠키의 Bearer만 중계한다', async () => {
    const { POST } = await import('./route');
    const receipt = { dataHeader: { success: true }, dataBody: { jobId: '952' } };
    upstream.mockResolvedValueOnce(Response.json(receipt, { status: 202 }));
    const response = await POST(request({ actor: '200' }));
    expect(response.status).toBe(202);
    expect(await response.json()).toEqual(receipt);
    const [url, init] = upstream.mock.calls[0]!;
    expect(String(url)).toContain(REORDER_EXPLANATION_PATH);
    const forwarded = new Headers(init?.headers);
    expect(forwarded.get('Authorization')).toBe(`Bearer ${cookie('200')}`);
    expect(forwarded.get('Content-Type')).toBe('application/json');
    expect(forwarded.has('Cookie')).toBe(false);
    expect(forwarded.has(REORDER_EXPLANATION_OPERATOR_HEADER)).toBe(false);
    expect(new TextDecoder().decode(init?.body as ArrayBuffer)).toBe(body);
  });

  it('다른 출처는 같은 세션이어도 차단하며 기존 목록·작업 GET에는 헤더를 요구하지 않는다', async () => {
    const { POST, GET } = await import('./route');
    expect((await POST(request({ actor: '200', origin: 'https://other.example' }))).status).toBe(
      403,
    );
    expect(upstream).not.toHaveBeenCalled();
    for (const path of [
      '/api/v1/admin/stocks/reorder-suggestions?page=0',
      '/api/v1/admin/jobs/952',
    ]) {
      expect((await GET(request({ method: 'GET', path }))).status).toBe(200);
    }
    expect(upstream).toHaveBeenCalledTimes(2);
  });
});

describe('운영 비서 질문 접수의 세션 일치 확인', () => {
  const body = JSON.stringify({
    periodType: 'DAILY',
    date: '2026-12-02',
    currency: 'KRW',
    sourceSalesReportJobId: '72',
  });

  function request({
    method = 'POST',
    path = ASSISTANT_QUESTION_PATH,
    actor,
    cookieId = '200',
    origin = BASE,
  }: {
    method?: string;
    path?: string;
    actor?: string;
    cookieId?: string | null;
    origin?: string;
  } = {}) {
    const headers = new Headers({ Origin: origin });
    if (cookieId) headers.set('Cookie', `cf_admin_at=${cookie(cookieId)}`);
    if (actor !== undefined) headers.set(ASSISTANT_QUESTION_OPERATOR_HEADER, actor);
    if (method === 'POST') {
      headers.set('Content-Type', 'application/json');
      headers.set('Idempotency-Key', '00000000-0000-4000-8000-000000000002');
    }
    return new Request(BASE + path, {
      method,
      headers,
      body: method === 'POST' ? body : undefined,
    });
  }

  beforeEach(() => {
    vi.resetModules();
    upstream.mockReset().mockImplementation(async () => Response.json({ ok: true }));
    vi.stubGlobal('fetch', upstream);
  });
  afterEach(() => vi.unstubAllGlobals());

  it.each([
    { actor: '100' },
    { actor: undefined },
    { actor: '200', cookieId: null },
    { actor: '100', path: ASSISTANT_QUESTION_PATH + '/' },
    { actor: '100', path: ASSISTANT_QUESTION_PATH.replace('questions', 'quest%69ons') + ';p=1' },
    { path: ASSISTANT_QUESTION_PATH.replace('/questions', '//questions') },
    ...[SALES_INQUIRY_PATH, FINDING_EXPLANATION_PATH].flatMap((path) => [
      { actor: '100', path },
      { path },
      { actor: '200', cookieId: null, path },
      { actor: '100', path: path + '/' },
      { actor: '100', path: path.replace('/assistant/', '//%61ssistant;p=1/') },
    ]),
  ])('작업자가 현재 쿠키와 다르면 질문 접수 POST를 막는다 %j', async (init) => {
    const { POST } = await import('./route');
    const rejected = await POST(request(init));
    expect(rejected.status).toBe(401);
    expect(rejected.headers.get('Cache-Control')).toBe('no-store');
    expect(await rejected.json()).toMatchObject({
      dataHeader: { resultCode: ASSISTANT_QUESTION_SESSION_CHANGED },
    });
    expect(upstream).not.toHaveBeenCalled();
  });

  it.each([ASSISTANT_QUESTION_PATH, SALES_INQUIRY_PATH, FINDING_EXPLANATION_PATH])(
    '같은 세션이면 본문 · 멱등 키 · 쿠키의 Bearer만 중계하고 작업자 헤더는 소비한다 %s',
    async (path) => {
      const { POST } = await import('./route');
      const receipt = { dataHeader: { success: true }, dataBody: { questionId: '952' } };
      upstream.mockResolvedValueOnce(Response.json(receipt, { status: 202 }));
      const response = await POST(request({ actor: '200', path }));
      expect(response.status).toBe(202);
      expect(await response.json()).toEqual(receipt);
      const [url, init] = upstream.mock.calls[0]!;
      expect(String(url)).toContain(path);
      const forwarded = new Headers(init?.headers);
      expect(forwarded.get('Authorization')).toBe(`Bearer ${cookie('200')}`);
      expect(forwarded.get('Idempotency-Key')).toBe('00000000-0000-4000-8000-000000000002');
      expect(forwarded.has(ASSISTANT_QUESTION_OPERATOR_HEADER)).toBe(false);
      expect(new TextDecoder().decode(init?.body as ArrayBuffer)).toBe(body);
    },
  );

  it('다른 출처는 같은 세션이어도 막고 결과 조회 GET에는 작업자 헤더를 요구하지 않는다', async () => {
    const { POST, GET } = await import('./route');
    expect((await POST(request({ actor: '200', origin: 'https://other.example' }))).status).toBe(
      403,
    );
    expect(upstream).not.toHaveBeenCalled();
    for (const path of [ASSISTANT_QUESTION_PATH, SALES_INQUIRY_PATH, FINDING_EXPLANATION_PATH]) {
      expect((await GET(request({ method: 'GET', path: path + '/952' }))).status).toBe(200);
    }
    expect(upstream).toHaveBeenCalledTimes(3);
  });
});
