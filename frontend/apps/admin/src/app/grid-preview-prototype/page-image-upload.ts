import { ApiError } from '@cf/api-client';
import {
  draftPath,
  isAssetId,
  isPositiveLong,
} from '@/app/grid-preview-prototype/grid-preview-draft';
import { previewCooldownSec } from '@/lib/display/errors';
import {
  checkImageFile,
  CONFIRM_CHANGED,
  CONFIRM_GONE,
  CONFIRM_SESSION_EXPIRED,
  CONFIRM_UNKNOWN,
  confirmFailureWith,
  confirmUploadAs,
  IMAGE_CONTENT_TYPES,
  IMAGE_FORMAT_NOT_ALLOWED,
  IMAGE_MAX_BYTES,
  IMAGE_SIZE_NOT_ALLOWED,
  issueAndPut,
  issueFailureWith,
  UPLOAD_FAILED,
  UPLOAD_SESSION_EXPIRED,
  type ConfirmFailure,
  type ConfirmResult,
  type UploadFailure,
  type UploadResult,
} from '@/lib/upload/image-upload';

// 페이지 문서 이미지 업로드(#75 FE-2, `backend/docs/page-document-guide.md` 관리자 이미지 업로드와 미리보기 API).
// ① BFF로 발급(`POST .../pages/{pageId}/image-uploads`) → ② presigned PUT(쿠키 없음, `issueAndPut` 재사용) →
// ③ BFF로 확정(`POST .../image-uploads/{uploadKey}/confirm`) → 응답의 `assetId`를 이미지 블록에 넣는다.
// 서명 주소·헤더·업로드 키는 로그·화면·브라우저 저장소에 남기지 않는다. 업로드 키는 다시 확정할 때만 이 모듈의 닫힘 안에 둔다.
// 상태를 React 밖에 두어 DOM 없이 흐름을 시험한다(`media-upload-session.ts`와 같은 모양).

/** 같은 업로드 키로 서비스에 닿은 확정의 최대 횟수 — 처음 확정 1회와 "다시 확인" 1회. 429(게이트웨이 거절)는 세지 않는다 */
export const PAGE_IMAGE_CONFIRM_ATTEMPTS = 2;

export const PAGE_IMAGE_UPLOAD_UNAVAILABLE =
  '지금은 이미지를 올릴 수 없습니다. 잠시 후 다시 골라 주세요. 다른 편집 내용은 그대로입니다.';
export const PAGE_IMAGE_PAGE_GONE =
  '페이지를 찾을 수 없어 이미지를 올리지 못했습니다. 페이지를 다시 열어 주세요.';
export const PAGE_IMAGE_UPLOAD_FORBIDDEN = '이미지를 올릴 권한이 없습니다.';
/** 같은 키로 다시 확정해도 마무리하지 못했다. 키를 버리고 새로 올리게 한다 */
export const PAGE_IMAGE_CONFIRM_EXHAUSTED =
  '이미지 마무리를 다시 확인하지 못했습니다. 파일을 다시 골라 주세요.';

/** 429 안내. 초는 `Retry-After`를 1~60초로 맞춘 값이고 그동안 같은 버튼을 막는다 */
export function pageImageRateLimited(seconds: number): string {
  return `요청이 많아 잠시 멈췄습니다. ${seconds}초 뒤 다시 시도해 주세요.`;
}

function rateLimitedSec(cause: unknown): number | null {
  return cause instanceof ApiError && cause.kind === 'rateLimited'
    ? previewCooldownSec(cause.retryAfterSec)
    : null;
}

/** BE `PageImageUploadKey.BASENAME_REGEX`와 같다 — 소문자 정규 UUID + `.jpg`·`.png`·`.webp` */
const PAGE_IMAGE_UPLOAD_KEY =
  /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\.(jpg|png|webp)$(?![\s\S])/;

/** 발급 응답의 업로드 키가 계약 형식인지. 다르면 올리지 않는다(확정 경로에 이상한 값이 들어가지 않게) */
export function isPageImageUploadKey(value: unknown): value is string {
  return typeof value === 'string' && PAGE_IMAGE_UPLOAD_KEY.test(value);
}

export function pageImageUploadPath(pageId: string): string {
  return `${draftPath(pageId)}/image-uploads`;
}

export function pageImageConfirmPath(pageId: string, uploadKey: string): string {
  return `${pageImageUploadPath(pageId)}/${encodeURIComponent(uploadKey)}/confirm`;
}

const issueBase = issueFailureWith({
  codes: {
    PAGE_DOCUMENT_114: IMAGE_FORMAT_NOT_ALLOWED,
    PAGE_DOCUMENT_115: IMAGE_SIZE_NOT_ALLOWED,
    PAGE_DOCUMENT_001: PAGE_IMAGE_PAGE_GONE,
    PAGE_DOCUMENT_030: PAGE_IMAGE_UPLOAD_UNAVAILABLE,
  },
  sessionExpired: UPLOAD_SESSION_EXPIRED,
  unavailable: PAGE_IMAGE_UPLOAD_UNAVAILABLE,
});

/** ① 발급 실패 → 화면 처리. 429는 남은 초를 알려 주고 그동안 고르기를 막는다 */
export function pageImageIssueFailure(cause: unknown): UploadFailure {
  const seconds = rateLimitedSec(cause);
  if (seconds !== null) {
    return {
      ok: false,
      kind: 'error',
      message: pageImageRateLimited(seconds),
      cooldownSec: seconds,
    };
  }
  return issueBase(cause);
}

const confirmBase = confirmFailureWith({
  final: {
    PAGE_DOCUMENT_001: PAGE_IMAGE_PAGE_GONE,
    // 다른 페이지·다른 운영자의 키도 없는 업로드와 같은 404다. 원본이 하루 뒤 지워졌을 수도 있다
    PAGE_DOCUMENT_002: CONFIRM_GONE,
    PAGE_DOCUMENT_113: CONFIRM_GONE,
    PAGE_DOCUMENT_114: IMAGE_FORMAT_NOT_ALLOWED,
    PAGE_DOCUMENT_115: IMAGE_SIZE_NOT_ALLOWED,
  },
  // 409 `022`는 검사와 복사 사이에 원본이 바뀐 경우다. 503 `030`·결과 모름은 표에 없어 아래 unknown(다시 확인)이다
  retry: { PAGE_DOCUMENT_022: CONFIRM_CHANGED },
  sessionExpired: CONFIRM_SESSION_EXPIRED,
  unknown: CONFIRM_UNKNOWN,
});

/** ③ 확정 실패 → 화면 처리. 다시 확정해 풀리는 실패만 `retryKey`를 남긴다 */
export function pageImageConfirmFailure(cause: unknown, uploadKey: string): ConfirmFailure {
  const seconds = rateLimitedSec(cause);
  if (seconds !== null) {
    return {
      ok: false,
      kind: 'error',
      message: pageImageRateLimited(seconds),
      retryKey: uploadKey,
      cooldownSec: seconds,
    };
  }
  return confirmBase(cause, uploadKey);
}

/** 확정 응답 — BE `PageImageAdminResponse.Confirmed`. 자산 ID·검사한 형식·크기가 계약과 맞을 때만 쓴다 */
export function decodeConfirmedAsset(body: unknown): string | null {
  if (typeof body !== 'object' || body === null) return null;
  const { assetId, contentType, contentLength } = body as Record<string, unknown>;
  return isAssetId(assetId) &&
    typeof contentType === 'string' &&
    (IMAGE_CONTENT_TYPES as readonly string[]).includes(contentType) &&
    typeof contentLength === 'number' &&
    Number.isSafeInteger(contentLength) &&
    contentLength > 0 &&
    contentLength <= IMAGE_MAX_BYTES
    ? assetId
    : null;
}

/** ①② — 검사한 파일을 발급받은 자리에 올리고 업로드 키를 돌려준다. 취소(`signal`)만 그대로 던진다 */
export async function putPageImage(
  file: File,
  { pageId, signal }: { pageId: string; signal?: AbortSignal },
  fetchImpl: typeof fetch,
): Promise<UploadResult> {
  const invalid = checkImageFile(file);
  if (invalid) return { ok: false, kind: 'error', message: invalid };
  if (!isPositiveLong(pageId)) {
    return { ok: false, kind: 'error', message: PAGE_IMAGE_UPLOAD_UNAVAILABLE };
  }
  return issueAndPut(
    file,
    {
      issuePath: pageImageUploadPath(pageId),
      contentType: file.type,
      signal,
      issueFailure: pageImageIssueFailure,
      unavailable: PAGE_IMAGE_UPLOAD_UNAVAILABLE,
      failed: UPLOAD_FAILED,
      acceptTicket: ({ uploadKey }) => isPageImageUploadKey(uploadKey),
    },
    fetchImpl,
  );
}

/** ③ — 처음 확정과 "다시 확인"이 같이 쓴다. 같은 키의 재확정은 서버가 같은 자산을 돌려준다(멱등) */
export function confirmPageImage(
  pageId: string,
  uploadKey: string,
  { signal }: { signal?: AbortSignal },
  fetchImpl: typeof fetch,
): Promise<ConfirmResult<string>> {
  return confirmUploadAs(
    pageImageConfirmPath(pageId, uploadKey),
    uploadKey,
    { signal, failure: pageImageConfirmFailure, decode: decodeConfirmedAsset },
    fetchImpl,
  );
}

export type PageImageUploadState = {
  phase: 'idle' | 'uploading' | 'confirming';
  error: string | null;
  /** 같은 키로 "다시 확인"할 수 있는지. 키 자체는 상태(화면)에 두지 않는다 */
  canRetry: boolean;
  /** 429 뒤 고르기·다시 확인을 막아 두는 동안 */
  coolingDown: boolean;
};

export const IDLE_PAGE_IMAGE_UPLOAD: PageImageUploadState = {
  phase: 'idle',
  error: null,
  canRetry: false,
  coolingDown: false,
};

export type PageImageUploadHandlers = {
  /** 확정까지 끝난 자산 ID */
  onAsset: (assetId: string) => void;
  /** 올리는(확정 포함) 중인지 — 바뀔 때만 부른다. 켜짐과 꺼짐이 늘 짝을 이룬다 */
  onUploadingChange?: (uploading: boolean) => void;
};

type Outcome = UploadFailure | ConfirmResult<string>;

/**
 * 페이지 이미지 한 칸의 업로드 진행. `getState`·`subscribe`는 `useSyncExternalStore`의 모양이다.
 * - `upload`: 고른 파일을 검사 → ①② → ③으로 올린다. 올리는 중이거나 429로 막힌 동안에는 무시한다
 * - `retry`: 확정만 실패했을 때 같은 키로 한 번 더 확정한다(`PAGE_IMAGE_CONFIRM_ATTEMPTS`, 429는 세지 않는다). 그 뒤에는 키를 버리고 다시 고르게 한다
 * - `update`: 다시 그릴 때 콜백을 최신으로 바꾼다
 * - `dispose`: 칸이 사라질 때 진행을 취소하고 대기 타이머를 지운다. 취소한 진행의 결과는 버린다
 */
export function createPageImageUploadSession(
  { pageId, fetchImpl }: { pageId: string; fetchImpl: typeof fetch },
  initialHandlers: PageImageUploadHandlers,
) {
  let handlers = initialHandlers;
  let state = IDLE_PAGE_IMAGE_UPLOAD;
  const listeners = new Set<() => void>();
  let controller: AbortController | null = null;
  let busy = false;
  let retryKey: string | null = null;
  let confirmAttempts = 0;
  let cooldown: ReturnType<typeof setTimeout> | null = null;

  const set = (patch: Partial<PageImageUploadState>) => {
    state = { ...state, ...patch };
    listeners.forEach((listener) => listener());
  };
  const notifyBusy = (next: boolean) => {
    if (busy === next) return;
    busy = next;
    handlers.onUploadingChange?.(next);
  };
  const clearCooldown = () => {
    if (cooldown !== null) clearTimeout(cooldown);
    cooldown = null;
  };
  const startCooldown = (seconds: number) => {
    clearCooldown();
    set({ coolingDown: true });
    cooldown = setTimeout(() => {
      cooldown = null;
      set({ coolingDown: false });
    }, seconds * 1000);
  };

  function settle(result: Outcome) {
    if (result.ok) {
      retryKey = null;
      set({ error: null, canRetry: false });
      handlers.onAsset(result.value);
      return;
    }
    if (result.kind === 'access') {
      // 401은 문구(다시 로그인)로 오고, 여기에는 403만 온다
      retryKey = null;
      set({ error: PAGE_IMAGE_UPLOAD_FORBIDDEN, canRetry: false });
      return;
    }
    let message = result.message;
    retryKey = ('retryKey' in result && result.retryKey) || null;
    // 429는 게이트웨이에서 멈춰 서비스에 닿지 않았다. 확정 횟수에 넣지 않는다
    if (retryKey !== null && result.cooldownSec !== undefined) confirmAttempts -= 1;
    if (retryKey !== null && confirmAttempts >= PAGE_IMAGE_CONFIRM_ATTEMPTS) {
      retryKey = null;
      message = PAGE_IMAGE_CONFIRM_EXHAUSTED;
    }
    if (result.cooldownSec !== undefined) startCooldown(result.cooldownSec);
    set({ error: message, canRetry: retryKey !== null });
  }

  async function run(
    phase: 'uploading' | 'confirming',
    task: (signal: AbortSignal) => Promise<Outcome>,
  ) {
    const current = new AbortController();
    controller = current;
    set({ phase, error: null, canRetry: false });
    notifyBusy(true);
    try {
      const result = await task(current.signal);
      if (!current.signal.aborted) settle(result);
    } catch {
      // 취소는 안내하지 않는다. 그 밖(예상 못 한 예외)은 키를 버리고 다시 고르게 한다
      if (!current.signal.aborted) {
        retryKey = null;
        set({ error: PAGE_IMAGE_UPLOAD_UNAVAILABLE, canRetry: false });
      }
    } finally {
      if (controller === current) {
        controller = null;
        set({ phase: 'idle' });
        notifyBusy(false);
      }
    }
  }

  return {
    getState: () => state,
    subscribe(listener: () => void) {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    update(next: PageImageUploadHandlers) {
      handlers = next;
    },
    upload(file: File): Promise<void> {
      if (busy || state.coolingDown) return Promise.resolve();
      retryKey = null;
      confirmAttempts = 0;
      const invalid = checkImageFile(file);
      if (invalid) {
        set({ error: invalid, canRetry: false });
        return Promise.resolve();
      }
      return run('uploading', async (signal) => {
        const put = await putPageImage(file, { pageId, signal }, fetchImpl);
        if (!put.ok) return put;
        if (!signal.aborted) set({ phase: 'confirming' });
        confirmAttempts = 1;
        return confirmPageImage(pageId, put.uploadKey, { signal }, fetchImpl);
      });
    },
    retry(): Promise<void> {
      const key = retryKey;
      if (
        busy ||
        state.coolingDown ||
        key === null ||
        confirmAttempts >= PAGE_IMAGE_CONFIRM_ATTEMPTS
      ) {
        return Promise.resolve();
      }
      confirmAttempts += 1;
      return run('confirming', (signal) => confirmPageImage(pageId, key, { signal }, fetchImpl));
    },
    dispose() {
      controller?.abort();
      controller = null;
      clearCooldown();
      notifyBusy(false);
    },
  };
}

export type PageImageUploadSession = ReturnType<typeof createPageImageUploadSession>;
