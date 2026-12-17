import { errorEnvelope } from '@cf/api-client';
import { expect, it, vi } from 'vitest';
import {
  createPageImagePreviewStore,
  PAGE_IMAGE_FAILED,
  PAGE_IMAGE_FORBIDDEN,
  PAGE_IMAGE_LOADING,
  PAGE_IMAGE_NOT_FOUND,
  PAGE_IMAGE_UNAUTHORIZED,
  PAGE_IMAGE_UNAVAILABLE,
  pageImagePreviewPath,
} from '@/app/grid-preview-prototype/page-image-preview';

const PAGE_ID = '9007199254740993';
const ASSETS = [
  '0f8fad5b-d9cb-469f-a165-70867728950e',
  '7c9e6679-7425-40de-944b-e07fc1f90ae7',
  '16fd2706-8baf-433b-82eb-8c7fada847da',
] as const;
const [FIRST, SECOND, THIRD] = ASSETS;

function image(type = 'image/png') {
  return new Response(new Uint8Array([0x89, 0x50, 0x4e, 0x47]), {
    headers: { 'content-type': type, 'cache-control': 'private, no-store' },
  });
}

function failure(status: number, code: string, headers: Record<string, string> = {}) {
  return Response.json(errorEnvelope(code, '서버 원문'), {
    status,
    headers: { 'cache-control': 'no-store', ...headers },
  });
}

/** 요청마다 응답을 직접 풀어 주는 가짜 fetch. 취소되면 AbortError로 끝난다 */
function controlledFetch() {
  const pending: { path: string; signal: AbortSignal; resolve: (response: Response) => void }[] =
    [];
  const fetchImpl = vi.fn<typeof fetch>(
    (input, init) =>
      new Promise<Response>((resolve, reject) => {
        const signal = init!.signal!;
        signal.addEventListener('abort', () => reject(signal.reason), { once: true });
        pending.push({ path: String(input), signal, resolve });
      }),
  );
  return { fetchImpl, pending };
}

function objectUrls() {
  let next = 0;
  const createObjectURL = vi.fn((blob: Blob) => {
    void blob;
    next += 1;
    return `blob:preview-${next}`;
  });
  const revokeObjectURL = vi.fn<(url: string) => void>();
  return { createObjectURL, revokeObjectURL };
}

const flush = () => new Promise((resolve) => setTimeout(resolve, 0));

it('같은 자산은 요청 하나를 나눠 쓰고 마지막 해제에서 Blob URL을 한 번 해제한다', async () => {
  const fetchImpl = vi.fn<typeof fetch>(async () => image('image/png; charset=binary'));
  const urls = objectUrls();
  const store = createPageImagePreviewStore({ fetchImpl, ...urls });
  const listener = vi.fn();
  store.subscribe(listener);

  const releaseFirst = store.retain(PAGE_ID, FIRST);
  const releaseSecond = store.retain(PAGE_ID, FIRST);
  expect(store.getState(PAGE_ID, FIRST)).toBe(PAGE_IMAGE_LOADING);
  await flush();

  expect(fetchImpl).toHaveBeenCalledTimes(1);
  const [path, init] = fetchImpl.mock.calls[0]!;
  expect(path).toBe(pageImagePreviewPath(PAGE_ID, FIRST));
  expect(path).toBe(`/api/v1/admin/pages/${PAGE_ID}/assets/${FIRST}`);
  expect(init).toMatchObject({ method: 'GET', cache: 'no-store', credentials: 'same-origin' });
  expect(store.getState(PAGE_ID, FIRST)).toEqual({ status: 'ready', url: 'blob:preview-1' });
  // 허용 MIME으로 다시 지정한 Blob을 만든다
  expect(urls.createObjectURL.mock.calls[0]?.[0].type).toBe('image/png');
  expect(listener).toHaveBeenCalled();

  releaseFirst();
  releaseFirst();
  expect(urls.revokeObjectURL).not.toHaveBeenCalled();
  releaseSecond();
  expect(urls.revokeObjectURL).toHaveBeenCalledExactlyOnceWith('blob:preview-1');
  expect(store.getState(PAGE_ID, FIRST)).toBe(PAGE_IMAGE_LOADING);
});

it('붙였다 바로 떼는 개발 모드 effect 재실행은 요청을 만들지 않는다', async () => {
  const fetchImpl = vi.fn<typeof fetch>(async () => image());
  const urls = objectUrls();
  const store = createPageImagePreviewStore({ fetchImpl, ...urls });
  store.retain(PAGE_ID, FIRST)();
  const release = store.retain(PAGE_ID, FIRST);
  await flush();
  expect(fetchImpl).toHaveBeenCalledTimes(1);
  release();
  expect(urls.createObjectURL).toHaveBeenCalledTimes(1);
  expect(urls.revokeObjectURL).toHaveBeenCalledTimes(1);
});

it('동시 요청은 2건까지이고 끝나거나 해제되면 다음 칸을 시작한다', async () => {
  const { fetchImpl, pending } = controlledFetch();
  const urls = objectUrls();
  const store = createPageImagePreviewStore({ fetchImpl, ...urls });
  const releases = ASSETS.map((assetId) => store.retain(PAGE_ID, assetId));
  await flush();
  expect(pending.map(({ path }) => path)).toEqual([
    pageImagePreviewPath(PAGE_ID, FIRST),
    pageImagePreviewPath(PAGE_ID, SECOND),
  ]);

  // 진행 중인 칸을 떼면 요청을 취소하고 자리를 바로 넘긴다
  releases[0]!();
  expect(pending[0]?.signal.aborted).toBe(true);
  expect(pending).toHaveLength(3);
  expect(pending[2]?.path).toBe(pageImagePreviewPath(PAGE_ID, THIRD));

  pending[1]!.resolve(image('image/webp'));
  pending[2]!.resolve(image('image/jpeg'));
  await flush();
  expect(store.getState(PAGE_ID, SECOND)).toEqual({ status: 'ready', url: 'blob:preview-1' });
  expect(store.getState(PAGE_ID, THIRD)).toEqual({ status: 'ready', url: 'blob:preview-2' });
  expect(store.getState(PAGE_ID, FIRST)).toBe(PAGE_IMAGE_LOADING);

  store.dispose();
  expect(urls.createObjectURL).toHaveBeenCalledTimes(2);
  expect(urls.revokeObjectURL.mock.calls.map(([url]) => url).sort()).toEqual([
    'blob:preview-1',
    'blob:preview-2',
  ]);
  // 정리 뒤 늦은 해제는 아무 일도 하지 않는다
  releases.forEach((release) => release());
  expect(urls.revokeObjectURL).toHaveBeenCalledTimes(2);
});

it('대기 중인 칸을 떼면 요청하지 않고, 응답 본문을 읽는 중에 떼면 URL을 만들지 않는다', async () => {
  const { fetchImpl, pending } = controlledFetch();
  const urls = objectUrls();
  const store = createPageImagePreviewStore({ fetchImpl, ...urls, concurrency: 1 });
  const releaseFirst = store.retain(PAGE_ID, FIRST);
  const releaseSecond = store.retain(PAGE_ID, SECOND);
  await flush();
  expect(pending).toHaveLength(1);
  releaseSecond();
  pending[0]!.resolve(image());
  releaseFirst();
  await flush();
  expect(fetchImpl).toHaveBeenCalledTimes(1);
  expect(urls.createObjectURL).not.toHaveBeenCalled();
  expect(urls.revokeObjectURL).not.toHaveBeenCalled();
});

it('편집기 정리는 진행 중 요청을 취소하고 다시 붙는 칸은 새로 요청한다', async () => {
  const { fetchImpl, pending } = controlledFetch();
  const urls = objectUrls();
  const store = createPageImagePreviewStore({ fetchImpl, ...urls });
  store.retain(PAGE_ID, FIRST);
  await flush();
  store.dispose();
  expect(pending[0]?.signal.aborted).toBe(true);
  await flush();
  expect(store.getState(PAGE_ID, FIRST)).toBe(PAGE_IMAGE_LOADING);

  const release = store.retain(PAGE_ID, FIRST);
  await flush();
  expect(pending).toHaveLength(2);
  pending[1]!.resolve(image());
  await flush();
  expect(store.getState(PAGE_ID, FIRST)).toMatchObject({ status: 'ready' });
  release();
  expect(urls.createObjectURL).toHaveBeenCalledTimes(1);
  expect(urls.revokeObjectURL).toHaveBeenCalledTimes(1);
});

it.each([
  [
    '503 포화',
    () => failure(503, 'PAGE_DOCUMENT_030', { 'retry-after': '1' }),
    PAGE_IMAGE_UNAVAILABLE,
  ],
  ['BFF 연결 실패', () => failure(503, 'BFF_002'), PAGE_IMAGE_UNAVAILABLE],
  ['404 자산 없음', () => failure(404, 'PAGE_DOCUMENT_003'), PAGE_IMAGE_NOT_FOUND],
  ['401 로그인 만료', () => failure(401, 'SECURITY_001'), PAGE_IMAGE_UNAUTHORIZED],
  ['403 권한 없음', () => failure(403, 'SECURITY_005'), PAGE_IMAGE_FORBIDDEN],
  ['봉투가 아닌 오류', () => new Response('bad gateway', { status: 502 }), PAGE_IMAGE_FAILED],
  ['허용 밖 형식', () => image('image/svg+xml'), PAGE_IMAGE_FAILED],
  ['형식 없음', () => new Response(new Uint8Array([1])), PAGE_IMAGE_FAILED],
])('%s는 칸 안 문구를 보이고 자동으로 다시 부르지 않는다', async (_reason, respond, message) => {
  const fetchImpl = vi.fn<typeof fetch>(async () => respond());
  const urls = objectUrls();
  const store = createPageImagePreviewStore({ fetchImpl, ...urls });
  const release = store.retain(PAGE_ID, FIRST);
  await flush();
  await flush();
  expect(store.getState(PAGE_ID, FIRST)).toEqual({ status: 'error', message });
  expect(fetchImpl).toHaveBeenCalledTimes(1);
  expect(urls.createObjectURL).not.toHaveBeenCalled();

  // "다시 불러오기"만 같은 칸을 다시 요청한다
  fetchImpl.mockImplementation(async () => image());
  store.reload(PAGE_ID, FIRST);
  expect(store.getState(PAGE_ID, FIRST)).toBe(PAGE_IMAGE_LOADING);
  await flush();
  expect(fetchImpl).toHaveBeenCalledTimes(2);
  expect(store.getState(PAGE_ID, FIRST)).toMatchObject({ status: 'ready' });
  store.reload(PAGE_ID, FIRST);
  expect(fetchImpl).toHaveBeenCalledTimes(2);
  release();
  expect(urls.revokeObjectURL).toHaveBeenCalledTimes(1);
});

it('연결 실패는 일반 실패 문구이고, 형식이 틀린 페이지·자산 ID는 요청하지 않는다', async () => {
  const fetchImpl = vi.fn<typeof fetch>(async () => {
    throw new TypeError('Failed to fetch');
  });
  const store = createPageImagePreviewStore({ fetchImpl, ...objectUrls() });
  store.retain(PAGE_ID, FIRST);
  store.retain('0', SECOND);
  store.retain(PAGE_ID, FIRST.toUpperCase());
  await flush();
  expect(fetchImpl).toHaveBeenCalledTimes(1);
  for (const [pageId, assetId] of [
    [PAGE_ID, FIRST],
    ['0', SECOND],
    [PAGE_ID, FIRST.toUpperCase()],
  ] as const) {
    expect(store.getState(pageId, assetId)).toEqual({
      status: 'error',
      message: PAGE_IMAGE_FAILED,
    });
  }
});
