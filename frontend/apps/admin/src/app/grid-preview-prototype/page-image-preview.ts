import { ApiError, unwrap } from '@cf/api-client';
import { isAssetId, isPositiveLong } from '@/app/grid-preview-prototype/grid-preview-draft';

// 관리자 이미지 미리보기(#75, `backend/docs/page-document-guide.md` 관리자 이미지 업로드와 미리보기 API).
// 미리보기 GET은 Bearer 인증이 필요해 `<img src>`로 직접 쓰지 않고, BFF에서 바이트를 받아 Blob URL로 보여 준다.
// 상태를 React 밖에 두어 DOM 없이 중복 요청 합치기·동시 요청 제한·해제를 시험한다(`media-upload-session.ts`와 같은 모양).

/** 서버가 확정해 둔 MIME만 그린다. 그 밖의 형식은 실패로 본다 */
export const PAGE_IMAGE_TYPES: ReadonlySet<string> = new Set([
  'image/jpeg',
  'image/png',
  'image/webp',
]);

/** 한 화면이 서버 전체 동시 미리보기(4건)를 다 쓰지 않게 묶는다 */
export const PAGE_IMAGE_PREVIEW_CONCURRENCY = 2;

export const PAGE_IMAGE_UNAVAILABLE =
  '지금은 이미지를 불러올 수 없습니다. 잠시 후 다시 불러와 주세요.';
export const PAGE_IMAGE_NOT_FOUND =
  '이 페이지에서 이미지를 찾을 수 없습니다. 이미지를 다시 올려야 할 수 있습니다.';
export const PAGE_IMAGE_UNAUTHORIZED =
  '로그인이 만료되어 이미지를 불러오지 못했습니다. 다시 로그인한 뒤 다시 불러와 주세요.';
export const PAGE_IMAGE_FORBIDDEN = '이미지를 볼 권한이 없습니다.';
export const PAGE_IMAGE_FAILED = '이미지를 불러오지 못했습니다. 다시 불러와 주세요.';

export type PageImagePreviewState =
  { status: 'loading' } | { status: 'ready'; url: string } | { status: 'error'; message: string };

/** 아직 붙지 않은 칸과 요청 대기·진행 중인 칸이 같이 쓰는 상태(같은 객체라 구독자가 다시 그리지 않는다) */
export const PAGE_IMAGE_LOADING: PageImagePreviewState = { status: 'loading' };

type Entry = {
  pageId: string;
  assetId: string;
  refs: number;
  state: PageImagePreviewState;
  controller: AbortController | null;
};

export type PageImagePreviewOptions = {
  fetchImpl: typeof fetch;
  /** 시험용 주입. 기본은 `URL.createObjectURL`·`URL.revokeObjectURL`이다 */
  createObjectURL?: (blob: Blob) => string;
  revokeObjectURL?: (url: string) => void;
  concurrency?: number;
};

export function pageImagePreviewPath(pageId: string, assetId: string): string {
  return `/api/v1/admin/pages/${pageId}/assets/${assetId}`;
}

function failureMessage(cause: unknown): string {
  if (!(cause instanceof ApiError)) return PAGE_IMAGE_FAILED;
  if (cause.status === 401) return PAGE_IMAGE_UNAUTHORIZED;
  if (cause.status === 403) return PAGE_IMAGE_FORBIDDEN;
  if (cause.status === 404) return PAGE_IMAGE_NOT_FOUND;
  // 503 `PAGE_DOCUMENT_030`(포화·스토리지 장애)·`BFF_002`. Retry-After가 있어도 자동으로 다시 부르지 않는다
  if (cause.status === 503) return PAGE_IMAGE_UNAVAILABLE;
  return PAGE_IMAGE_FAILED;
}

async function readImage(
  fetchImpl: typeof fetch,
  pageId: string,
  assetId: string,
  signal: AbortSignal,
): Promise<Blob> {
  const response = await fetchImpl(pageImagePreviewPath(pageId, assetId), {
    method: 'GET',
    cache: 'no-store',
    credentials: 'same-origin',
    headers: { accept: 'image/jpeg, image/png, image/webp, application/json;q=0.5' },
    signal,
  }).catch((cause: unknown) => {
    if (signal.aborted) throw cause;
    throw new ApiError('network', null, null, null);
  });
  if (!response.ok) {
    // 오류는 `Accept: image/*`에도 JSON 봉투다. 봉투가 아니면 unwrap이 invalidResponse로 던진다
    await unwrap<unknown>(response);
    throw new ApiError('invalidResponse', response.status, null, null);
  }
  const type = response.headers.get('content-type')?.split(';')[0]?.trim().toLowerCase() ?? '';
  if (!PAGE_IMAGE_TYPES.has(type))
    throw new ApiError('invalidResponse', response.status, null, null);
  // 서버가 준 형식 중 허용한 것으로 다시 지정한다(응답 헤더의 매개변수 등은 버린다)
  return new Blob([await response.arrayBuffer()], { type });
}

/**
 * 페이지 이미지 미리보기 저장소. `subscribe`·`getState`는 `useSyncExternalStore`의 모양이다.
 * - `retain`: 칸이 붙을 때 부른다. 같은 (pageId, assetId)는 요청 하나를 나눠 쓰고 참조 수를 센다. 돌려준 함수가 해제다
 * - 요청 시작은 마이크로태스크로 늦춘다. 개발 모드의 effect 재실행(붙였다 바로 뗌)이 요청을 만들지 않게 한다
 * - 참조 수가 0이 되면 진행 중 요청을 취소하거나 Blob URL을 해제한다
 * - `reload`: 실패한 칸만 다시 부른다. 자동 재시도는 하지 않는다
 * - `dispose`: 편집기가 사라질 때 모든 요청을 취소하고 모든 URL을 해제한다. 이후 다시 붙는 칸은 새로 요청한다
 */
export function createPageImagePreviewStore({
  fetchImpl,
  createObjectURL = (blob) => URL.createObjectURL(blob),
  revokeObjectURL = (url) => URL.revokeObjectURL(url),
  concurrency = PAGE_IMAGE_PREVIEW_CONCURRENCY,
}: PageImagePreviewOptions) {
  const entries = new Map<string, Entry>();
  const waiting: Entry[] = [];
  const running = new Set<Entry>();
  const listeners = new Set<() => void>();

  const keyOf = (pageId: string, assetId: string) => `${pageId}/${assetId}`;
  const notify = () => listeners.forEach((listener) => listener());
  const alive = (entry: Entry) => entries.get(keyOf(entry.pageId, entry.assetId)) === entry;

  function setState(entry: Entry, state: PageImagePreviewState) {
    entry.state = state;
    notify();
  }

  function enqueue(entry: Entry) {
    if (!alive(entry) || entry.refs === 0 || waiting.includes(entry) || running.has(entry)) return;
    if (!isPositiveLong(entry.pageId) || !isAssetId(entry.assetId)) {
      setState(entry, { status: 'error', message: PAGE_IMAGE_FAILED });
      return;
    }
    waiting.push(entry);
    pump();
  }

  function pump() {
    while (running.size < concurrency) {
      const entry = waiting.shift();
      if (!entry) return;
      void load(entry);
    }
  }

  async function load(entry: Entry) {
    const controller = new AbortController();
    entry.controller = controller;
    running.add(entry);
    try {
      const blob = await readImage(fetchImpl, entry.pageId, entry.assetId, controller.signal);
      if (controller.signal.aborted || !alive(entry)) return;
      setState(entry, { status: 'ready', url: createObjectURL(blob) });
    } catch (cause) {
      if (controller.signal.aborted || !alive(entry)) return;
      setState(entry, { status: 'error', message: failureMessage(cause) });
    } finally {
      running.delete(entry);
      if (entry.controller === controller) entry.controller = null;
      pump();
    }
  }

  function drop(entry: Entry) {
    entries.delete(keyOf(entry.pageId, entry.assetId));
    const position = waiting.indexOf(entry);
    if (position >= 0) waiting.splice(position, 1);
    // 취소한 요청의 자리는 바로 비운다. 브라우저 fetch는 취소 즉시 끝나지만 BFF 프록시는 취소를 게이트웨이로 넘기지
    // 않으므로 서버 쪽 요청은 끝까지 돈다. 그래서 칸을 빠르게 붙였다 떼면 서버 전체 한도(4건)에 걸려 503이 날 수 있고,
    // 그 칸은 다시 불러오기로 회복한다(`page-builder-grid-preview-prototype.md`).
    running.delete(entry);
    entry.controller?.abort();
    entry.controller = null;
    if (entry.state.status === 'ready') revokeObjectURL(entry.state.url);
  }

  return {
    subscribe(listener: () => void) {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    getState(pageId: string, assetId: string): PageImagePreviewState {
      return entries.get(keyOf(pageId, assetId))?.state ?? PAGE_IMAGE_LOADING;
    },
    retain(pageId: string, assetId: string): () => void {
      const key = keyOf(pageId, assetId);
      let entry = entries.get(key);
      if (entry) {
        entry.refs += 1;
      } else {
        const created: Entry = {
          pageId,
          assetId,
          refs: 1,
          state: PAGE_IMAGE_LOADING,
          controller: null,
        };
        entry = created;
        entries.set(key, created);
        queueMicrotask(() => enqueue(created));
      }
      const retained = entry;
      let released = false;
      return () => {
        if (released) return;
        released = true;
        if (!alive(retained)) return;
        retained.refs -= 1;
        if (retained.refs > 0) return;
        drop(retained);
        pump();
      };
    },
    reload(pageId: string, assetId: string) {
      const entry = entries.get(keyOf(pageId, assetId));
      if (!entry || entry.state.status !== 'error') return;
      setState(entry, PAGE_IMAGE_LOADING);
      enqueue(entry);
    },
    dispose() {
      const all = [...entries.values()];
      all.forEach(drop);
      if (all.length) notify();
    },
  };
}

export type PageImagePreviewStore = ReturnType<typeof createPageImagePreviewStore>;
