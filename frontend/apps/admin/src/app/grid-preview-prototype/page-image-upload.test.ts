import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import {
  createPageImageUploadSession,
  decodeConfirmedAsset,
  isPageImageUploadKey,
  PAGE_IMAGE_CONFIRM_EXHAUSTED,
  PAGE_IMAGE_PAGE_GONE,
  PAGE_IMAGE_UPLOAD_FORBIDDEN,
  PAGE_IMAGE_UPLOAD_UNAVAILABLE,
  pageImageConfirmPath,
  pageImageRateLimited,
  pageImageUploadPath,
} from '@/app/grid-preview-prototype/page-image-upload';
import {
  CONFIRM_CHANGED,
  CONFIRM_GONE,
  CONFIRM_UNKNOWN,
  IMAGE_FORMAT_NOT_ALLOWED,
  IMAGE_MAX_BYTES,
  IMAGE_SIZE_NOT_ALLOWED,
  UPLOAD_FAILED,
  UPLOAD_SESSION_EXPIRED,
} from '@/lib/upload/image-upload';

const PAGE_ID = '9007199254740993';
const UPLOAD_KEY = '0e7b3a9c-5d21-4f6a-8b3e-2c1d9f0a7b64.webp';
const ASSET_ID = '3c2b1a09-8f7e-4d6c-9b5a-0123456789ab';
const SIGNED_URL =
  'https://storage.example.invalid/uploads/page-media/x.webp?X-Amz-Signature=secret';
const ISSUE_PATH = `/api/v1/admin/pages/${PAGE_ID}/image-uploads`;
const CONFIRM_PATH = `${ISSUE_PATH}/${UPLOAD_KEY}/confirm`;

const ticket = {
  uploadKey: UPLOAD_KEY,
  uploadUrl: SIGNED_URL,
  method: 'PUT',
  headers: { 'Content-Type': 'image/webp', 'x-amz-checksum': 'signed' },
  expiresAt: '2026-12-17T03:05:00Z',
};
const confirmed = { assetId: ASSET_ID, contentType: 'image/webp', contentLength: 2048 };

function envelope(
  status: number,
  body: unknown,
  resultCode: string | null = null,
  headers: Record<string, string> = {},
) {
  return Response.json(
    {
      dataHeader: {
        success: status < 400,
        resultCode,
        resultMessage: status < 400 ? null : '서버 문구',
        fieldErrors: null,
      },
      dataBody: body,
    },
    { status, headers },
  );
}

const webp = (size = 2048) => new File([new Uint8Array(size)], 'hero.webp', { type: 'image/webp' });

/** 발급·PUT·확정을 경로로 나눠 답한다. 확정 응답은 차례대로 쓴다 */
function transport(
  confirms: Array<() => Response | Promise<Response>>,
  issue: () => Response = () => envelope(201, ticket),
) {
  return vi.fn<typeof fetch>(async (input, init) => {
    init?.signal?.throwIfAborted();
    const path = String(input);
    if (path === ISSUE_PATH) return issue();
    if (path === SIGNED_URL) return new Response(null, { status: 200 });
    if (path === CONFIRM_PATH) {
      const next = confirms.shift();
      if (!next) throw new Error('예상하지 못한 확정 요청');
      return next();
    }
    throw new Error(`예상하지 못한 요청 ${path}`);
  });
}

function session(fetchImpl: typeof fetch) {
  const onAsset = vi.fn<(assetId: string) => void>();
  const onUploadingChange = vi.fn<(uploading: boolean) => void>();
  const created = createPageImageUploadSession(
    { pageId: PAGE_ID, fetchImpl },
    { onAsset, onUploadingChange },
  );
  return { session: created, onAsset, onUploadingChange };
}

const consoleCalls = () =>
  (['log', 'info', 'warn', 'error', 'debug'] as const).map((method) => vi.spyOn(console, method));

beforeEach(() => {
  vi.useRealTimers();
});

afterEach(() => {
  vi.restoreAllMocks();
  vi.useRealTimers();
});

it('발급·확정 경로는 BFF의 페이지 경로다', () => {
  expect(pageImageUploadPath(PAGE_ID)).toBe(ISSUE_PATH);
  expect(pageImageConfirmPath(PAGE_ID, UPLOAD_KEY)).toBe(CONFIRM_PATH);
  expect(() => pageImageUploadPath('0')).toThrow();
});

it('발급 → 쿠키 없는 presigned PUT → 확정을 거쳐 자산 ID를 넘기고 키·서명 주소를 남기지 않는다', async () => {
  const spies = consoleCalls();
  const fetchImpl = transport([() => envelope(200, confirmed)]);
  const { session: upload, onAsset, onUploadingChange } = session(fetchImpl);
  const file = webp();

  const states: string[] = [];
  upload.subscribe(() => states.push(upload.getState().phase));
  await upload.upload(file);

  expect(onAsset).toHaveBeenCalledWith(ASSET_ID);
  expect(onUploadingChange.mock.calls).toEqual([[true], [false]]);
  expect(states).toContain('uploading');
  expect(states).toContain('confirming');
  expect(upload.getState()).toEqual({
    phase: 'idle',
    error: null,
    canRetry: false,
    coolingDown: false,
  });

  const [issue, put, confirm] = fetchImpl.mock.calls;
  expect(issue?.[0]).toBe(ISSUE_PATH);
  expect(issue?.[1]).toMatchObject({ method: 'POST' });
  expect(JSON.parse(String(issue?.[1]?.body))).toEqual({
    contentType: 'image/webp',
    contentLength: file.size,
  });
  expect(put?.[0]).toBe(SIGNED_URL);
  expect(put?.[1]).toMatchObject({
    method: 'PUT',
    headers: ticket.headers,
    body: file,
    credentials: 'omit',
    redirect: 'error',
  });
  expect(confirm?.[0]).toBe(CONFIRM_PATH);
  expect(confirm?.[1]).toMatchObject({ method: 'POST' });
  for (const spy of spies) expect(spy).not.toHaveBeenCalled();
});

it.each([
  ['GIF', new File([new Uint8Array(4)], 'a.gif', { type: 'image/gif' }), IMAGE_FORMAT_NOT_ALLOWED],
  [
    '10MiB 초과',
    new File([new Uint8Array(IMAGE_MAX_BYTES + 1)], 'a.png', { type: 'image/png' }),
    IMAGE_SIZE_NOT_ALLOWED,
  ],
])('%s 파일은 서버를 부르지 않고 바로 안내한다', async (_name, file, message) => {
  const fetchImpl = transport([]);
  const { session: upload, onUploadingChange } = session(fetchImpl);
  await upload.upload(file);
  expect(fetchImpl).not.toHaveBeenCalled();
  expect(onUploadingChange).not.toHaveBeenCalled();
  expect(upload.getState().error).toBe(message);
});

it('확정 응답을 잃으면(504) 같은 키로 한 번 다시 확정해 같은 자산을 받는다', async () => {
  const fetchImpl = transport([
    () => envelope(504, null, 'GATEWAY_504'),
    () => envelope(200, confirmed),
  ]);
  const { session: upload, onAsset, onUploadingChange } = session(fetchImpl);
  await upload.upload(webp());

  expect(onAsset).not.toHaveBeenCalled();
  expect(upload.getState()).toMatchObject({ error: CONFIRM_UNKNOWN, canRetry: true });
  // 키는 화면 상태에 없다
  expect(JSON.stringify(upload.getState())).not.toContain(UPLOAD_KEY);

  await upload.retry();
  expect(onAsset).toHaveBeenCalledWith(ASSET_ID);
  expect(upload.getState()).toMatchObject({ error: null, canRetry: false });
  expect(fetchImpl.mock.calls.map(([path]) => path)).toEqual([
    ISSUE_PATH,
    SIGNED_URL,
    CONFIRM_PATH,
    CONFIRM_PATH,
  ]);
  expect(onUploadingChange.mock.calls).toEqual([[true], [false], [true], [false]]);
});

it('다시 확정도 실패하면 키를 버리고 파일을 다시 고르게 한다', async () => {
  const fetchImpl = transport([
    () => envelope(503, null, 'PAGE_DOCUMENT_030'),
    () => {
      throw new TypeError('연결 끊김');
    },
  ]);
  const { session: upload, onAsset } = session(fetchImpl);
  await upload.upload(webp());
  expect(upload.getState()).toMatchObject({ error: CONFIRM_UNKNOWN, canRetry: true });

  await upload.retry();
  expect(upload.getState()).toMatchObject({
    error: PAGE_IMAGE_CONFIRM_EXHAUSTED,
    canRetry: false,
  });
  await upload.retry();
  expect(fetchImpl).toHaveBeenCalledTimes(4);
  expect(onAsset).not.toHaveBeenCalled();
});

it('확정 본문 모양이 다르면 결과 모름처럼 같은 키로 다시 확인한다', async () => {
  const fetchImpl = transport([
    () => envelope(200, { ...confirmed, assetId: ASSET_ID.toUpperCase() }),
    () => envelope(200, confirmed),
  ]);
  const { session: upload, onAsset } = session(fetchImpl);
  await upload.upload(webp());
  expect(upload.getState()).toMatchObject({ error: CONFIRM_UNKNOWN, canRetry: true });
  await upload.retry();
  expect(onAsset).toHaveBeenCalledWith(ASSET_ID);
});

it.each([
  ['409 022 원본 변경', 409, 'PAGE_DOCUMENT_022', CONFIRM_CHANGED, true],
  ['401 세션 만료', 401, 'AUTH_001', undefined, true],
  ['404 002 업로드 없음', 404, 'PAGE_DOCUMENT_002', CONFIRM_GONE, false],
  ['400 113 키 형식', 400, 'PAGE_DOCUMENT_113', CONFIRM_GONE, false],
  ['400 114 형식', 400, 'PAGE_DOCUMENT_114', IMAGE_FORMAT_NOT_ALLOWED, false],
  ['404 001 페이지 없음', 404, 'PAGE_DOCUMENT_001', PAGE_IMAGE_PAGE_GONE, false],
  ['403 권한 없음', 403, 'SECURITY_005', PAGE_IMAGE_UPLOAD_FORBIDDEN, false],
] as const)('확정 %s', async (_name, status, code, message, canRetry) => {
  const fetchImpl = transport([() => envelope(status, null, code)]);
  const { session: upload } = session(fetchImpl);
  await upload.upload(webp());
  const state = upload.getState();
  expect(state.canRetry).toBe(canRetry);
  if (message) expect(state.error).toBe(message);
  else expect(state.error).toContain('로그인');
});

it.each([
  ['400 114 형식', 400, 'PAGE_DOCUMENT_114', IMAGE_FORMAT_NOT_ALLOWED],
  ['400 115 크기', 400, 'PAGE_DOCUMENT_115', IMAGE_SIZE_NOT_ALLOWED],
  ['404 001 페이지 없음', 404, 'PAGE_DOCUMENT_001', PAGE_IMAGE_PAGE_GONE],
  ['503 030 저장소', 503, 'PAGE_DOCUMENT_030', PAGE_IMAGE_UPLOAD_UNAVAILABLE],
  ['401 세션 만료', 401, 'AUTH_001', UPLOAD_SESSION_EXPIRED],
  ['403 권한 없음', 403, 'SECURITY_005', PAGE_IMAGE_UPLOAD_FORBIDDEN],
] as const)(
  '발급 %s는 올리지 않고 다시 확인도 두지 않는다',
  async (_name, status, code, message) => {
    const fetchImpl = transport([], () => envelope(status, null, code));
    const { session: upload, onAsset } = session(fetchImpl);
    await upload.upload(webp());
    expect(upload.getState()).toMatchObject({ error: message, canRetry: false });
    expect(fetchImpl).toHaveBeenCalledTimes(1);
    expect(onAsset).not.toHaveBeenCalled();
  },
);

it('스토리지 PUT이 실패하면 발급부터 다시 하게 한다', async () => {
  const fetchImpl = vi.fn<typeof fetch>(async (input) =>
    String(input) === ISSUE_PATH ? envelope(201, ticket) : new Response(null, { status: 403 }),
  );
  const { session: upload } = session(fetchImpl);
  await upload.upload(webp());
  expect(upload.getState()).toMatchObject({ error: UPLOAD_FAILED, canRetry: false });
  expect(fetchImpl).toHaveBeenCalledTimes(2);
});

it('발급 429는 Retry-After 초를 안내하고 그동안 다시 고르기를 무시한다', async () => {
  vi.useFakeTimers();
  const fetchImpl = transport([() => envelope(200, confirmed)], () =>
    envelope(429, null, 'GATEWAY_006', { 'retry-after': '7' }),
  );
  const { session: upload, onAsset } = session(fetchImpl);
  await upload.upload(webp());
  expect(upload.getState()).toMatchObject({
    error: pageImageRateLimited(7),
    coolingDown: true,
    canRetry: false,
  });
  expect(upload.getState().error).toContain('7초');

  await upload.upload(webp());
  expect(fetchImpl).toHaveBeenCalledTimes(1);

  await vi.advanceTimersByTimeAsync(7000);
  expect(upload.getState().coolingDown).toBe(false);
  fetchImpl.mockImplementationOnce(async () => envelope(201, ticket));
  await upload.upload(webp());
  expect(onAsset).toHaveBeenCalledWith(ASSET_ID);
});

it('확정 429는 같은 키를 남기고 대기 시간이 지나야 다시 확인한다', async () => {
  vi.useFakeTimers();
  const fetchImpl = transport([
    () => envelope(429, null, 'GATEWAY_006', { 'retry-after': '2' }),
    () => envelope(200, confirmed),
  ]);
  const { session: upload, onAsset } = session(fetchImpl);
  await upload.upload(webp());
  expect(upload.getState()).toMatchObject({ canRetry: true, coolingDown: true });
  await upload.retry();
  expect(fetchImpl).toHaveBeenCalledTimes(3);

  await vi.advanceTimersByTimeAsync(2000);
  await upload.retry();
  expect(onAsset).toHaveBeenCalledWith(ASSET_ID);
});

it('확정 429는 서비스에 닿지 않았으므로 다시 확정 횟수에 세지 않는다', async () => {
  vi.useFakeTimers();
  const fetchImpl = transport([
    () => envelope(429, null, 'GATEWAY_006', { 'retry-after': '1' }),
    () => envelope(504, null, 'GATEWAY_504'),
    () => envelope(200, confirmed),
  ]);
  const { session: upload, onAsset } = session(fetchImpl);
  await upload.upload(webp());
  await vi.advanceTimersByTimeAsync(1000);
  await upload.retry();
  // 429 뒤의 504도 아직 한 번(첫 확정 제외)을 쓰지 않은 것으로 본다
  expect(upload.getState()).toMatchObject({ error: CONFIRM_UNKNOWN, canRetry: true });
  await upload.retry();
  expect(onAsset).toHaveBeenCalledWith(ASSET_ID);
  expect(fetchImpl.mock.calls.filter(([path]) => path === CONFIRM_PATH)).toHaveLength(3);
});

it('429를 빼고 두 번 실패하면 키를 버린다', async () => {
  vi.useFakeTimers();
  const fetchImpl = transport([
    () => envelope(429, null, 'GATEWAY_006', { 'retry-after': '1' }),
    () => envelope(504, null, 'GATEWAY_504'),
    () => envelope(504, null, 'GATEWAY_504'),
  ]);
  const { session: upload, onAsset } = session(fetchImpl);
  await upload.upload(webp());
  await vi.advanceTimersByTimeAsync(1000);
  await upload.retry();
  await upload.retry();
  expect(upload.getState()).toMatchObject({
    error: PAGE_IMAGE_CONFIRM_EXHAUSTED,
    canRetry: false,
  });
  await upload.retry();
  expect(fetchImpl.mock.calls.filter(([path]) => path === CONFIRM_PATH)).toHaveLength(3);
  expect(onAsset).not.toHaveBeenCalled();
});

it.each([
  ['경로 이동', '../0e7b3a9c-5d21-4f6a-8b3e-2c1d9f0a7b64.webp'],
  ['대문자', '0E7B3A9C-5D21-4F6A-8B3E-2C1D9F0A7B64.webp'],
  ['다른 확장자', '0e7b3a9c-5d21-4f6a-8b3e-2c1d9f0a7b64.gif'],
  ['줄바꿈 꼬리', '0e7b3a9c-5d21-4f6a-8b3e-2c1d9f0a7b64.webp\n'],
])('발급 업로드 키가 서버 형식이 아니면(%s) 올리지 않는다', async (_name, uploadKey) => {
  expect(isPageImageUploadKey(uploadKey)).toBe(false);
  const fetchImpl = transport([], () => envelope(201, { ...ticket, uploadKey }));
  const { session: upload, onAsset } = session(fetchImpl);
  await upload.upload(webp());
  expect(upload.getState()).toMatchObject({
    error: PAGE_IMAGE_UPLOAD_UNAVAILABLE,
    canRetry: false,
  });
  // 스토리지 PUT도 확정도 부르지 않는다
  expect(fetchImpl).toHaveBeenCalledTimes(1);
  expect(onAsset).not.toHaveBeenCalled();
});

it('서버 형식의 업로드 키는 받는다', () => {
  for (const extension of ['jpg', 'png', 'webp']) {
    expect(isPageImageUploadKey(`0e7b3a9c-5d21-4f6a-8b3e-2c1d9f0a7b64.${extension}`)).toBe(true);
  }
  expect(isPageImageUploadKey(42)).toBe(false);
});

it('칸이 사라지면 진행을 취소하고 결과를 버리며 올리는 중을 끝낸다', async () => {
  let release!: () => void;
  const gate = new Promise<void>((resolve) => {
    release = resolve;
  });
  const fetchImpl = vi.fn<typeof fetch>(async (input, init) => {
    if (String(input) === ISSUE_PATH) {
      await gate;
      init?.signal?.throwIfAborted();
      return envelope(201, ticket);
    }
    return envelope(200, confirmed);
  });
  const { session: upload, onAsset, onUploadingChange } = session(fetchImpl);
  const pending = upload.upload(webp());
  upload.dispose();
  release();
  await pending;

  expect(fetchImpl.mock.calls[0]?.[1]?.signal?.aborted).toBe(true);
  expect(onAsset).not.toHaveBeenCalled();
  expect(onUploadingChange.mock.calls).toEqual([[true], [false]]);
  expect(upload.getState().error).toBeNull();
});

it('확정 응답은 소문자 UUID·허용 형식·10MiB 이하 크기일 때만 쓴다', () => {
  expect(decodeConfirmedAsset(confirmed)).toBe(ASSET_ID);
  for (const body of [
    null,
    'text',
    { ...confirmed, assetId: UPLOAD_KEY },
    { ...confirmed, contentType: 'image/gif' },
    { ...confirmed, contentLength: 0 },
    { ...confirmed, contentLength: IMAGE_MAX_BYTES + 1 },
    { ...confirmed, contentLength: '2048' },
  ]) {
    expect(decodeConfirmedAsset(body)).toBeNull();
  }
});
