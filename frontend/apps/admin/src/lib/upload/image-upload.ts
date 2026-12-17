import { ApiError, apiFetch } from '@cf/api-client';
import { accessDeniedOf, type AccessDenied } from '@/lib/api-errors';

// 어드민 이미지 업로드(#29 · BE #9 F1, presigned PUT). 순서는 ① BFF 로 업로드 자리를 발급받고 ② 받은 주소로 파일을 스토리지에 직접 올린 뒤
// ③ 저장 본문에 `uploadKey` 를 싣는다. ② 는 게이트웨이 · BFF 를 지나지 않는다 — 쿠키를 싣지 않고, 서명 주소는 로그 · 화면에 남기지 않는다.
// 상품 이미지 발급(`PRODUCT_IMAGE_UPLOAD_PATH`)이 첫 사용처다. 전시 이미지는 같은 ①② 뒤에 확정을 더한다(아래 `uploadDisplayImage`).
// ①② · ③ 의 뼈대(`issueAndPut` · `confirmUpload` · 실패 해석 만들기)는 전시 영상(`video-upload.ts`, #71 · BE #796)도 같이 쓴다 — 문구 · 코드만 종류별이다.

export const PRODUCT_IMAGE_UPLOAD_PATH = '/api/v1/admin/products/image-uploads';

/** BE `ProductImageFormat` 과 같다 — JPEG · PNG · WebP */
export const IMAGE_CONTENT_TYPES = ['image/jpeg', 'image/png', 'image/webp'] as const;
/** 파일 고르기 창의 `accept` */
export const IMAGE_ACCEPT = IMAGE_CONTENT_TYPES.join(',');
/** BE `ProductImageFormat.MAX_BYTES`(10MB) */
export const IMAGE_MAX_BYTES = 10 * 1024 * 1024;

export const IMAGE_FORMAT_NOT_ALLOWED = 'JPG · PNG · WebP 이미지만 올릴 수 있습니다.';
export const IMAGE_SIZE_NOT_ALLOWED = '10MB 이하의 이미지만 올릴 수 있습니다.';
export const IMAGE_EMPTY = '빈 파일은 올릴 수 없습니다.';
export const UPLOAD_UNAVAILABLE =
  '지금은 이미지를 올릴 수 없습니다. 잠시 후 다시 시도해 주세요. 이미지 없이 저장할 수는 있습니다.';
export const UPLOAD_DISABLED =
  '이미지 저장소가 아직 연결되지 않았습니다. 이미지 없이 저장할 수는 있습니다.';
/** 발급 401 — 화면을 지킨다(§9 공통 규칙). 서버가 처리하지 않은 요청이라 다시 로그인한 뒤 같은 칸에서 다시 고르면 된다 */
export const UPLOAD_SESSION_EXPIRED =
  '로그인이 만료되어 이미지를 올리지 못했습니다. 입력한 값은 그대로 두었습니다. 새 탭에서 어드민에 다시 로그인한 뒤 다시 골라 주세요.';
/** ② 실패 — 서명 만료 · 스토리지 거절 · 연결 실패. 발급부터 다시 하면 된다(키 하나는 한 번 올리는 자리다) */
export const UPLOAD_FAILED = '이미지를 올리지 못했습니다. 파일을 다시 골라 주세요.';

/** 발급 응답 — BE `ProductImageUploadAdminResponse` */
export type ImageUploadTicket = {
  uploadKey: string;
  uploadUrl: string;
  method: string;
  headers: Record<string, string>;
  expiresAt: string;
};

/** ①② 실패 — 이미지 · 영상이 같은 모양을 쓴다. `cooldownSec` 은 429 뒤 같은 버튼을 막아 둘 초를 주는 화면만 채운다(페이지 이미지) */
export type UploadFailure =
  | { ok: false; kind: 'access'; denied: AccessDenied }
  | { ok: false; kind: 'error'; message: string; cooldownSec?: number };
export type UploadResult = { ok: true; uploadKey: string } | UploadFailure;
export type ImageUploadFailure = UploadFailure;
export type ImageUploadResult = UploadResult;

/** 올리기 전 검사(형식 · 크기). BE 도 같은 규칙으로 다시 본다 — 여기서는 왕복을 줄이고 문구를 바로 보인다 */
export function checkImageFile(file: Pick<File, 'type' | 'size'>): string | null {
  if (!(IMAGE_CONTENT_TYPES as readonly string[]).includes(file.type)) {
    return IMAGE_FORMAT_NOT_ALLOWED;
  }
  if (file.size <= 0) return IMAGE_EMPTY;
  if (file.size > IMAGE_MAX_BYTES) return IMAGE_SIZE_NOT_ALLOWED;
  return null;
}

/**
 * 서버가 준 업로드 자리를 따를지. 계약은 presigned **PUT** 이다(본문 = 파일 그대로 — POST 폼 업로드는 모양이 달라 받지 않는다).
 * 주소는 https 절대 주소만이고, 화면이 http(로컬 개발 · MinIO)일 때만 http 를 받는다. 모양이 다르면(빈 본문 등) 쓰지 않는다.
 */
export function usableTicket(
  ticket: unknown,
  pageProtocol: string | null = typeof location === 'undefined' ? null : location.protocol,
): ticket is ImageUploadTicket {
  if (typeof ticket !== 'object' || ticket === null) return false;
  const { uploadKey, uploadUrl, method, headers } = ticket as Partial<ImageUploadTicket>;
  if (typeof uploadKey !== 'string' || uploadKey === '') return false;
  if (typeof uploadUrl !== 'string' || typeof method !== 'string') return false;
  if (
    headers !== undefined &&
    (typeof headers !== 'object' ||
      headers === null ||
      Array.isArray(headers) ||
      !Object.values(headers).every((value) => typeof value === 'string'))
  ) {
    return false;
  }
  if (method.toUpperCase() !== 'PUT') return false;
  let url: URL;
  try {
    url = new URL(uploadUrl);
  } catch {
    return false;
  }
  return url.protocol === 'https:' || (url.protocol === 'http:' && pageProtocol === 'http:');
}

/** 코드 → 문구 표에서 찾는다. 표에 없는 코드(`toString` 같은 기본 속성 이름 포함)는 undefined */
function messageOf(table: Readonly<Record<string, string>>, code: string | null) {
  return code !== null && Object.hasOwn(table, code) ? table[code] : undefined;
}

/**
 * 발급 실패 해석을 만든다(이미지 · 영상 공용). 401 은 쓰기 중 세션 만료라 화면을 지키고 문구만, 403 은 접근 상태,
 * 표에 있는 업무 코드는 그 문구, 429 는 서버 문구, 그 밖 · 예상 못 한 예외는 일시 오류다.
 */
export function issueFailureWith({
  codes,
  sessionExpired,
  unavailable,
}: {
  codes: Readonly<Record<string, string>>;
  sessionExpired: string;
  unavailable: string;
}): (cause: unknown) => UploadFailure {
  return (cause) => {
    const denied = accessDeniedOf(cause);
    if (denied === 'unauthorized') return { ok: false, kind: 'error', message: sessionExpired };
    if (denied) return { ok: false, kind: 'access', denied };
    if (cause instanceof ApiError) {
      const message = messageOf(codes, cause.code);
      if (message !== undefined) return { ok: false, kind: 'error', message };
      // 429 는 서버 문구만 — 어드민 상품 API 는 게이트웨이 요청 제한 대상(장바구니 · 주문 쓰기)이 아니라 쿨다운을 두지 않는다
      if (cause.kind === 'rateLimited') return { ok: false, kind: 'error', message: cause.message };
    }
    // 발급은 저장이 아니다(키만 만든다) — 결과를 모르는 실패도 다시 고르면 새 키를 받는다
    return { ok: false, kind: 'error', message: unavailable };
  };
}

/**
 * 이미지 발급 실패 → 화면 처리. 형식 · 크기(`PRODUCT_033` · `034`)는 검사를 지나친 경우(브라우저가 형식을 다르게 알려 준 파일)다.
 * 상품(`PRODUCT_03x`, #9) · 전시(`MEDIA_UPLOAD_00x`, #508) 발급이 같은 뜻의 코드를 쓴다.
 */
export const uploadFailure = issueFailureWith({
  codes: {
    PRODUCT_033: IMAGE_FORMAT_NOT_ALLOWED,
    MEDIA_UPLOAD_003: IMAGE_FORMAT_NOT_ALLOWED,
    PRODUCT_034: IMAGE_SIZE_NOT_ALLOWED,
    MEDIA_UPLOAD_004: IMAGE_SIZE_NOT_ALLOWED,
    PRODUCT_036: UPLOAD_DISABLED,
    MEDIA_UPLOAD_006: UPLOAD_DISABLED,
    PRODUCT_035: UPLOAD_UNAVAILABLE,
    MEDIA_UPLOAD_007: UPLOAD_UNAVAILABLE,
  },
  sessionExpired: UPLOAD_SESSION_EXPIRED,
  unavailable: UPLOAD_UNAVAILABLE,
});

/**
 * ①② 공용(이미지 · 영상) — 검사를 지난 파일을 발급받은 자리에 올리고 `uploadKey` 를 돌려준다.
 * 실패는 던지지 않고 결과로 돌려준다 — 취소(`signal`)만 그대로 던진다.
 * ② 는 같은 origin 이 아니라 쿠키를 싣지 않는다(`credentials: 'omit'`). 헤더는 서명에 들어가 받은 그대로 보낸다.
 * 리다이렉트는 따르지 않는다(`redirect: 'error'`) — presigned PUT 에는 없어야 하고, 따르면 파일이 다른 호스트로 갈 수 있다.
 */
export async function issueAndPut(
  file: File,
  {
    issuePath,
    contentType,
    signal,
    issueFailure,
    unavailable,
    failed,
    acceptTicket,
  }: {
    issuePath: string;
    /** 발급 본문의 형식 — 서명에 들어간다 */
    contentType: string;
    signal?: AbortSignal;
    issueFailure: (cause: unknown) => UploadFailure;
    /** 발급 응답 모양이 계약과 다를 때 */
    unavailable: string;
    /** ② 실패(서명 만료 · 스토리지 거절 · 연결 실패) */
    failed: string;
    /** 종류별 추가 확인(예: 페이지 이미지 업로드 키 형식). false 면 올리지 않고 `unavailable` 이다. 없으면 `usableTicket` 만 본다 */
    acceptTicket?: (ticket: ImageUploadTicket) => boolean;
  },
  fetchImpl: typeof fetch,
): Promise<UploadResult> {
  let ticket: unknown;
  try {
    ticket = await apiFetch<unknown>(
      issuePath,
      { method: 'POST', json: { contentType, contentLength: file.size }, signal },
      fetchImpl,
    );
  } catch (cause) {
    if (signal?.aborted) throw cause;
    return issueFailure(cause);
  }
  if (!usableTicket(ticket) || (acceptTicket && !acceptTicket(ticket))) {
    return { ok: false, kind: 'error', message: unavailable };
  }

  try {
    const response = await fetchImpl(ticket.uploadUrl, {
      method: 'PUT',
      headers: ticket.headers ?? {},
      body: file,
      credentials: 'omit',
      redirect: 'error',
      signal,
    });
    if (!response.ok) return { ok: false, kind: 'error', message: failed };
  } catch (cause) {
    if (signal?.aborted) throw cause;
    return { ok: false, kind: 'error', message: failed };
  }
  return { ok: true, uploadKey: ticket.uploadKey };
}

/** 이미지 하나를 올리고 `uploadKey` 를 돌려준다 — 검사 뒤 `issueAndPut` */
export async function uploadImage(
  file: File,
  { issuePath, signal }: { issuePath: string; signal?: AbortSignal },
  fetchImpl: typeof fetch = fetch,
): Promise<ImageUploadResult> {
  const invalid = checkImageFile(file);
  if (invalid) return { ok: false, kind: 'error', message: invalid };
  return issueAndPut(
    file,
    {
      issuePath,
      contentType: file.type,
      signal,
      issueFailure: uploadFailure,
      unavailable: UPLOAD_UNAVAILABLE,
      failed: UPLOAD_FAILED,
    },
    fetchImpl,
  );
}

// 전시 · 룩 이미지(#71 · BE #508). 상품과 달리 저장 본문에 키가 아니라 **공개 주소**를 싣는다 —
// ①② 는 위와 같고, ③ 확정(`/{uploadKey}/confirm`, 본문 없음)이 검증한 사본의 `publicUrl` 을 돌려준다. 확정 전에는 전시를 저장하지 않는다.
// 확정은 같은 키로 다시 불러도 같은 주소를 준다(BE `display-media-upload-guide.md`) — 결과를 모르는 실패는 파일을 다시 올리지 않고 확정만 다시 한다.

export const DISPLAY_IMAGE_UPLOAD_PATH = '/api/v1/admin/displays/image-uploads';

/** ③ 결과를 모름(연결 끊김 · 일시 장애) — 같은 키로 확정만 다시 하면 된다 */
export const CONFIRM_UNKNOWN =
  '이미지를 올렸지만 마무리를 확인하지 못했습니다. "다시 확인"을 눌러 주세요. 파일을 다시 고를 필요는 없습니다.';
/** ③ 409 — 확정하는 동안 원본이 바뀌었다. 다시 확정하면 지금 원본으로 마무리한다 */
export const CONFIRM_CHANGED = '올린 파일이 확인 중에 바뀌었습니다. "다시 확인"을 눌러 주세요.';
/** ③ 404 · 잘못된 키 — 원본이 없다(하루가 지나 지워졌거나 다른 관리자의 키). 다시 올려야 한다 */
export const CONFIRM_GONE = '올린 파일을 찾지 못했습니다. 파일을 다시 골라 주세요.';
/** ③ 401 — 키는 하루 동안 남아 있어 다시 로그인한 뒤 확정만 다시 하면 된다 */
export const CONFIRM_SESSION_EXPIRED =
  '로그인이 만료되어 이미지를 마무리하지 못했습니다. 새 탭에서 어드민에 다시 로그인한 뒤 "다시 확인"을 눌러 주세요.';

/** ③ 실패. 다시 확정해 풀리는 실패만 `retryKey` 로 같은 파일을 다시 확정할 수 있다(키는 화면에 보이지 않는다) */
export type ConfirmFailure =
  | { ok: false; kind: 'access'; denied: AccessDenied }
  | { ok: false; kind: 'error'; message: string; retryKey?: string; cooldownSec?: number };
/** ③ 결과 — 성공 본문의 판독은 종류별이다(전시는 공개 주소, 페이지 이미지는 자산 ID) */
export type ConfirmResult<T> = { ok: true; value: T } | ConfirmFailure;
/** 전시 업로드 결과(이미지 · 영상) */
export type DisplayUploadResult = { ok: true; publicUrl: string } | ConfirmFailure;
export type DisplayImageResult = DisplayUploadResult;

/** 확정 응답 — BE `MediaImageUploadResponse` · `MediaVideoUploadResponse`. 주소는 업로드 주소와 같은 규칙(https, 로컬 http 화면만 http)으로 본다 */
function usablePublicUrl(
  body: unknown,
  pageProtocol: string | null = typeof location === 'undefined' ? null : location.protocol,
): string | null {
  if (typeof body !== 'object' || body === null) return null;
  const { publicUrl } = body as { publicUrl?: unknown };
  if (typeof publicUrl !== 'string') return null;
  let url: URL;
  try {
    url = new URL(publicUrl);
  } catch {
    return null;
  }
  return url.protocol === 'https:' || (url.protocol === 'http:' && pageProtocol === 'http:')
    ? publicUrl
    : null;
}

/**
 * 확정 실패 해석을 만든다(이미지 · 영상 공용). 다시 확정해 풀리는 실패만 `retryKey` 를 남긴다 —
 * 401 · `retry` 표의 코드 · 429 · 표에 없는 코드 · 결과 모름은 같은 키로 다시 확인하고, `final` 표의 코드는 파일을 다시 고르게 한다.
 */
export function confirmFailureWith({
  final,
  retry,
  sessionExpired,
  unknown,
}: {
  final: Readonly<Record<string, string>>;
  retry: Readonly<Record<string, string>>;
  sessionExpired: string;
  unknown: string;
}): (cause: unknown, uploadKey: string) => ConfirmFailure {
  return (cause, uploadKey) => {
    const again = (message: string): ConfirmFailure => ({
      ok: false,
      kind: 'error',
      message,
      retryKey: uploadKey,
    });
    const denied = accessDeniedOf(cause);
    if (denied === 'unauthorized') return again(sessionExpired);
    if (denied) return { ok: false, kind: 'access', denied };
    if (cause instanceof ApiError) {
      const message = messageOf(final, cause.code);
      if (message !== undefined) return { ok: false, kind: 'error', message };
      const retryMessage = messageOf(retry, cause.code);
      if (retryMessage !== undefined) return again(retryMessage);
      if (cause.kind === 'rateLimited') return again(cause.message);
    }
    // 저장소 장애 · 결과 모름 · 예상 못 한 예외 — 확정은 같은 키로 다시 불러도 안전하다
    return again(unknown);
  };
}

/** 이미지 확정 실패 → 화면 처리. 007(스토리지 장애)은 표에 없어 결과 모름과 같이 다시 확인이다 */
export const confirmFailure = confirmFailureWith({
  final: {
    MEDIA_UPLOAD_001: CONFIRM_GONE,
    MEDIA_UPLOAD_002: CONFIRM_GONE,
    MEDIA_UPLOAD_106: CONFIRM_GONE,
    MEDIA_UPLOAD_003: IMAGE_FORMAT_NOT_ALLOWED,
    MEDIA_UPLOAD_004: IMAGE_SIZE_NOT_ALLOWED,
    MEDIA_UPLOAD_006: UPLOAD_DISABLED,
  },
  retry: { MEDIA_UPLOAD_005: CONFIRM_CHANGED },
  sessionExpired: CONFIRM_SESSION_EXPIRED,
  unknown: CONFIRM_UNKNOWN,
});

/**
 * ③ 공용 뼈대 — 확정 경로를 부르고 성공 본문을 `decode` 로 판독한다. 취소(`signal`)만 그대로 던진다.
 * 본문 모양이 다르면(`decode` 가 null) 결과를 모르는 것과 같다 — 확정은 같은 키로 다시 불러도 같은 결과를 준다.
 */
export async function confirmUploadAs<T>(
  confirmPath: string,
  uploadKey: string,
  {
    signal,
    failure,
    decode,
  }: {
    signal?: AbortSignal;
    failure: (cause: unknown, uploadKey: string) => ConfirmFailure;
    decode: (body: unknown) => T | null;
  },
  fetchImpl: typeof fetch,
): Promise<ConfirmResult<T>> {
  let body: unknown;
  try {
    body = await apiFetch<unknown>(confirmPath, { method: 'POST', signal }, fetchImpl);
  } catch (cause) {
    if (signal?.aborted) throw cause;
    return failure(cause, uploadKey);
  }
  const value = decode(body);
  return value !== null ? { ok: true, value } : failure(null, uploadKey);
}

/** ③ 전시 공용 — 확정 경로를 부르고 공개 주소를 돌려준다. 취소(`signal`)만 그대로 던진다 */
export async function confirmUpload(
  confirmPath: string,
  uploadKey: string,
  {
    signal,
    failure,
  }: {
    signal?: AbortSignal;
    failure: (cause: unknown, uploadKey: string) => ConfirmFailure;
  },
  fetchImpl: typeof fetch,
): Promise<DisplayUploadResult> {
  const result = await confirmUploadAs(
    confirmPath,
    uploadKey,
    { signal, failure, decode: (body) => usablePublicUrl(body) },
    fetchImpl,
  );
  return result.ok ? { ok: true, publicUrl: result.value } : result;
}

/** 이미지 ③ 만 — 처음 확정과 "다시 확인"이 같이 쓴다. 취소(`signal`)만 그대로 던진다 */
export async function confirmDisplayImage(
  uploadKey: string,
  { signal }: { signal?: AbortSignal } = {},
  fetchImpl: typeof fetch = fetch,
): Promise<DisplayImageResult> {
  return confirmUpload(
    `${DISPLAY_IMAGE_UPLOAD_PATH}/${encodeURIComponent(uploadKey)}/confirm`,
    uploadKey,
    { signal, failure: confirmFailure },
    fetchImpl,
  );
}

/** 전시 이미지 ①② 만 — 버튼이 올리기와 마무리 확인을 나눠 보일 때 쓴다 */
export function uploadDisplayImageFile(
  file: File,
  { signal }: { signal?: AbortSignal } = {},
  fetchImpl: typeof fetch = fetch,
): Promise<ImageUploadResult> {
  return uploadImage(file, { issuePath: DISPLAY_IMAGE_UPLOAD_PATH, signal }, fetchImpl);
}

/** 전시 이미지 한 장 — ①② 는 `uploadImage`, ③ 확정까지 해 공개 주소를 돌려준다 */
export async function uploadDisplayImage(
  file: File,
  { signal }: { signal?: AbortSignal } = {},
  fetchImpl: typeof fetch = fetch,
): Promise<DisplayImageResult> {
  const uploaded = await uploadDisplayImageFile(file, { signal }, fetchImpl);
  if (!uploaded.ok) return uploaded;
  return confirmDisplayImage(uploaded.uploadKey, { signal }, fetchImpl);
}

/** 크기 표시 — 1MB 미만은 KB(올림), 그 위는 MB 소수 한 자리(.0 은 뺀다) */
export function formatBytes(bytes: number): string {
  if (bytes < 1024 * 1024) return `${Math.max(1, Math.ceil(bytes / 1024))}KB`;
  return `${Number((bytes / (1024 * 1024)).toFixed(1))}MB`;
}
