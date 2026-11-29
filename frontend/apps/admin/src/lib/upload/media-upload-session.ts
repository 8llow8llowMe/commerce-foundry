import type { AccessDenied } from '@/lib/api-errors';
import type { DisplayUploadResult, UploadResult } from './image-upload';

// 전시 파일 올리기 한 칸의 진행 상태(#71) — 컴포넌트(`DisplayMediaUploadButton`)는 이벤트를 넘기고 상태를 그리기만 한다.
// 상태를 React 밖에 두면 브라우저 DOM 없이도 올리기 · 다시 확인 · 취소 흐름을 시험할 수 있다(저장소 테스트는 node 환경이다).

/** 종류(이미지 · 영상)별로 다른 단계 — 발급 · 업로드 · 확정 호출과 안내 문구 */
export type MediaUploadSteps = {
  /** ①② — 검사 · 발급 · 스토리지 업로드 */
  put: (file: File, options: { signal: AbortSignal }) => Promise<UploadResult>;
  /** ③ — 처음 확정과 "다시 확인" */
  confirm: (uploadKey: string, options: { signal: AbortSignal }) => Promise<DisplayUploadResult>;
  /** 예상 못 한 예외 */
  unexpected: string;
  /** 올리는 동안의 안내 — 영상은 크고 오래 걸려 단계를 나눠 보인다 */
  putting: (file: File) => string;
  confirming: string;
};

/** 부르는 화면의 반응 — 끝난 뒤에는 그때의 것을 부른다(올리는 동안 부모가 다시 그려도 옛 칸을 고치지 않게) */
export type MediaUploadHandlers = {
  /** 확정까지 끝난 공개 주소 */
  onUploaded: (publicUrl: string) => void;
  /** 올리는(확정 포함) 중인지 — 바뀔 때만 부른다 */
  onUploadingChange?: (uploading: boolean) => void;
  /** 403 */
  onAccessDenied?: (denied: AccessDenied) => void;
};

export type MediaUploadState = {
  uploading: boolean;
  /** 올리는 중일 때 보이는 단계 안내 */
  status: string;
  error: string | null;
  /** 확정만 실패했을 때 같은 키로 다시 확정할 수 있게 남기는 키(화면에 보이지 않는다). 있으면 "다시 확인"을 둔다 */
  retryKey: string | null;
};

export const IDLE_UPLOAD_STATE: MediaUploadState = {
  uploading: false,
  status: '',
  error: null,
  retryKey: null,
};

/**
 * 파일 올리기 진행 상태. `getState` · `subscribe` 는 `useSyncExternalStore` 의 모양이다(상태는 바뀔 때만 새 객체다).
 * - `upload`: 고른 파일 하나를 ①② → ③ 으로 올린다. 이전 진행은 취소한다
 * - `retry`: 확정만 실패한 키를 같은 키로 다시 확정한다("다시 확인")
 * - `reject`: 올리지 않고 오류만 보인다(이 칸만의 추가 검사)
 * - `update`: 다시 그릴 때 단계 · 콜백을 최신으로 바꾼다
 * - `dispose`: 칸이 사라질 때 — 진행 중인 업로드를 취소하고, 올리는 중이었으면 끝났다고 알린다
 * 취소된 진행의 결과는 버린다(안내 · 콜백 모두).
 */
export function createMediaUploadSession(
  initialSteps: MediaUploadSteps,
  initialHandlers: MediaUploadHandlers,
) {
  // 부르는 화면이 다시 그려질 때 `update` 로 바꾼다 — 끝난 뒤에는 그때의 것을 쓴다
  let currentSteps = initialSteps;
  let currentHandlers = initialHandlers;
  const steps = () => currentSteps;
  const handlers = () => currentHandlers;
  let state = IDLE_UPLOAD_STATE;
  const listeners = new Set<() => void>();
  let controller: AbortController | null = null;
  let busy = false;

  const set = (patch: Partial<MediaUploadState>) => {
    state = { ...state, ...patch };
    listeners.forEach((listener) => listener());
  };
  // 바뀔 때만 알린다 — 부르는 화면이 올리는 칸 수를 센다
  const notifyBusy = (next: boolean) => {
    if (busy === next) return;
    busy = next;
    handlers().onUploadingChange?.(next);
  };

  async function run(
    firstStatus: string,
    task: (signal: AbortSignal) => Promise<DisplayUploadResult>,
  ) {
    controller?.abort();
    const current = new AbortController();
    controller = current;
    set({ uploading: true, status: firstStatus, error: null, retryKey: null });
    notifyBusy(true);
    try {
      const result = await task(current.signal);
      if (current.signal.aborted) return;
      if (result.ok) handlers().onUploaded(result.publicUrl);
      else if (result.kind === 'access') handlers().onAccessDenied?.(result.denied);
      else set({ error: result.message, retryKey: result.retryKey ?? null });
    } catch {
      // 취소는 안내하지 않는다. 그 밖(예상 못 한 예외)은 일시 오류로 보인다
      if (!current.signal.aborted) set({ error: steps().unexpected });
    } finally {
      // 새 진행이 이어받았으면 그쪽이 끝낼 때까지 올리는 중이다
      if (controller === current) {
        controller = null;
        set({ uploading: false });
        notifyBusy(false);
      }
    }
  }

  return {
    getState: () => state,
    update(nextSteps: MediaUploadSteps, nextHandlers: MediaUploadHandlers) {
      currentSteps = nextSteps;
      currentHandlers = nextHandlers;
    },
    subscribe(listener: () => void) {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    upload: (file: File) =>
      run(steps().putting(file), async (signal) => {
        const put = await steps().put(file, { signal });
        if (!put.ok) return put;
        if (!signal.aborted) set({ status: steps().confirming });
        return steps().confirm(put.uploadKey, { signal });
      }),
    retry() {
      const { retryKey } = state;
      if (retryKey === null || state.uploading) return Promise.resolve();
      return run(steps().confirming, (signal) => steps().confirm(retryKey, { signal }));
    },
    reject(message: string) {
      set({ error: message, retryKey: null });
    },
    dispose() {
      controller?.abort();
      notifyBusy(false);
    },
  };
}

export type MediaUploadSession = ReturnType<typeof createMediaUploadSession>;
