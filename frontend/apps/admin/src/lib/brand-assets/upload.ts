import { ApiError, unwrap } from '@cf/api-client';
import { accessDeniedOf, FORBIDDEN_INLINE } from '@/lib/api-errors';
import { safePreviewUrl, type SlotKey } from './form';
import { LIMITS, uploadPathOf, type BrandAssetKind, type BrandUpload } from './types';

// 브랜드 이미지 업로드(#601 · BE #598). 상품 이미지(presigned PUT)와 달리 **PNG 바이트를 본문 그대로 BFF 로** 보낸다 —
// BFF(`createProxyHandler`)가 본문을 버퍼링해 게이트웨이로 넘기고, operations-service 가 검증 · 재인코딩해 비공개 저장소에 둔다.
// `apiFetch` 는 JSON 본문만 다루므로 fetch 로 보내고 봉투 · ApiError 해석은 같은 `unwrap` 을 쓴다.

export const PNG_SIGNATURE = [0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a] as const;

export const PNG_ONLY =
  'PNG 파일만 올릴 수 있습니다. JPG · SVG 같은 다른 형식은 PNG 로 바꿔 올려 주세요.';
export const PNG_TOO_LARGE = '1MB 이하의 PNG 파일만 올릴 수 있습니다.';
export const PNG_EMPTY = '빈 파일은 올릴 수 없습니다.';
export const LOGO_IMAGE_INVALID =
  '이 이미지는 쓸 수 없습니다. 가로 16~1024px · 세로 16~512px 의 PNG 여야 하고, 배경처럼 완전히 투명한 부분과 보이는 부분이 함께 있어야 합니다. 배경이 꽉 찬 이미지나 전부 투명한 이미지는 쓸 수 없습니다.';
export const ICON_IMAGE_INVALID =
  '이 이미지는 쓸 수 없습니다. 가로 · 세로가 같은 32~512px 정사각형 PNG 여야 하고, 모서리처럼 완전히 투명한 부분과 보이는 부분이 함께 있어야 합니다. 배경이 꽉 찬 이미지나 전부 투명한 이미지는 쓸 수 없습니다.';
export const STORAGE_UNAVAILABLE =
  '지금은 이미지를 올릴 수 없습니다. 잠시 후 다시 시도해 주세요. 초안과 공개 상태는 바뀌지 않았습니다.';
export const UPLOAD_SESSION_EXPIRED =
  '로그인이 만료되어 이미지를 올리지 못했습니다. 다른 입력은 그대로 두었습니다. 새 탭에서 어드민에 다시 로그인한 뒤 다시 골라 주세요.';
export const UPLOAD_FAILED = '이미지를 올리지 못했습니다. 잠시 후 파일을 다시 골라 주세요.';

/** 파일 고르기 창의 `accept` */
export const PNG_ACCEPT = 'image/png,.png';

/**
 * 올리기 전 검사 — PNG(형식 표시 · 파일 앞 8바이트 서명) · 1MB(1,048,576바이트) 이하만.
 * 해상도 · 투명 배경은 서버가 디코딩해 판정한다(여기서는 왕복을 줄이고 문구를 바로 보인다). 문제가 없으면 null.
 */
export async function checkBrandPng(file: Blob & { name?: string }): Promise<string | null> {
  const named = typeof file.name === 'string' && /\.png$/i.test(file.name);
  if (file.type !== 'image/png' && !(file.type === '' && named)) return PNG_ONLY;
  if (file.size <= 0) return PNG_EMPTY;
  if (file.size > LIMITS.uploadBytes) return PNG_TOO_LARGE;
  try {
    const head = new Uint8Array(await file.slice(0, PNG_SIGNATURE.length).arrayBuffer());
    return PNG_SIGNATURE.every((byte, index) => head[index] === byte) ? null : PNG_ONLY;
  } catch {
    return PNG_ONLY;
  }
}

const UUID = /^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$/;

/** 업로드 응답 모양. 미리보기 주소가 관리자 미리보기 경로가 아니면 쓰지 않는다 */
export function readUpload(body: unknown): BrandUpload | null {
  if (typeof body !== 'object' || body === null) return null;
  const record = body as Record<string, unknown>;
  const previewUrl = safePreviewUrl(record.previewUrl);
  if (typeof record.assetId !== 'string' || !UUID.test(record.assetId) || !previewUrl) return null;
  return { assetId: record.assetId, previewUrl };
}

/**
 * PNG 를 같은 origin BFF 로 올린다. Content-Type 은 정확히 `image/png` 다(서버가 다른 값을 415 로 거절한다).
 * 실패는 `ApiError`(연결 실패 network · 봉투 아님 invalidResponse 포함), 취소는 취소 reason 을 그대로 던진다(`apiFetch` 와 같다).
 */
export async function uploadBrandImage(
  kind: BrandAssetKind,
  file: Blob,
  signal?: AbortSignal,
  fetchImpl: typeof fetch = fetch,
): Promise<BrandUpload> {
  try {
    const response = await fetchImpl(uploadPathOf(kind), {
      method: 'POST',
      body: file,
      headers: { accept: 'application/json', 'content-type': 'image/png' },
      credentials: 'same-origin',
      signal,
    }).catch((cause: unknown) => {
      if (signal?.aborted) throw cause;
      throw new ApiError('network', null, null, null);
    });
    const upload = readUpload(await unwrap<unknown>(response));
    if (!upload) throw new ApiError('invalidResponse', response.status, null, null);
    return upload;
  } catch (cause) {
    if (signal?.aborted) throw signal.reason;
    throw cause;
  }
}

/**
 * 업로드 실패 → 칸 아래 문구. 업로드는 초안 · 게시본을 바꾸지 않으므로 어떤 실패든 다시 고르면 된다.
 * 서버 코드가 없을 때(앞단 프록시가 413 · 415 를 봉투 없이 줄 때)는 상태 코드로 같은 문구를 고른다.
 */
export function uploadFailure(key: SlotKey, cause: unknown): string {
  const denied = accessDeniedOf(cause);
  if (denied === 'unauthorized') return UPLOAD_SESSION_EXPIRED;
  if (denied === 'forbidden') return FORBIDDEN_INLINE;
  if (!(cause instanceof ApiError)) return UPLOAD_FAILED;
  if (cause.code === 'STORE_BRAND_104' || cause.status === 413) return PNG_TOO_LARGE;
  if (cause.code === 'STORE_BRAND_105' || cause.status === 415) return PNG_ONLY;
  if (cause.code === 'STORE_BRAND_106' || cause.status === 422)
    return key === 'icon' ? ICON_IMAGE_INVALID : LOGO_IMAGE_INVALID;
  if (cause.code === 'STORE_BRAND_030') return STORAGE_UNAVAILABLE;
  if (cause.kind === 'rateLimited') return cause.message;
  return UPLOAD_FAILED;
}
