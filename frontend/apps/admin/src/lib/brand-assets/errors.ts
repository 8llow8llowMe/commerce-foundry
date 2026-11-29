import { ApiError } from '@cf/api-client';
import {
  accessDeniedOf,
  SAVE_FAILED,
  SESSION_EXPIRED_ON_SAVE,
  type AccessDenied,
  type FormErrors,
} from '@/lib/api-errors';
import { sameAssets } from './form';
import { STORAGE_UNAVAILABLE } from './upload';
import { VERSION_CONFLICT, type BrandAssets, type BrandAssetsDetail } from './types';

// 브랜드 이미지 쓰기(초안 저장 · 게시 · 되돌리기) 실패 → 화면 처리. 코드 정본은 `backend/docs/store-brand-assets-guide.md` "오류와 운영".
// 서버 원문 대신 업무 문구를 보인다(푸터 · 메뉴와 같은 규칙).

export const CHECK_FIELDS = '입력값을 확인해 주세요.';
export const ALT_TEXT_REJECTED =
  '대체 텍스트를 확인해 주세요. 로고는 비울 수 없고, 줄바꿈이나 특수 기호 없이 160자 이내로 입력해야 합니다.';
export const ASSET_REJECTED =
  '올린 이미지를 찾지 못했습니다. 해당 칸의 이미지를 다시 올린 뒤 저장해 주세요.';
/** 되돌리기의 자산 오류 — 그 게시본의 이미지가 저장소에 없다(다시 올릴 칸이 없다) */
export const RESTORE_ASSET_MISSING =
  '이 게시본의 이미지를 찾지 못해 되돌릴 수 없습니다. 다른 게시본을 고르거나, 이미지를 다시 올려 새로 게시해 주세요.';
export const NOT_FOUND_NOTICE =
  '되돌릴 게시본이나 이미지를 찾지 못했습니다. 화면을 새로 고쳐 최신 상태를 확인해 주세요.';
export const CONFLICT_NOTICE =
  '다른 관리자가 브랜드 이미지를 먼저 바꿨습니다. 입력은 그대로 두고 최신 상태를 다시 불러왔습니다. 최신 값으로 바꾸거나, 확인한 뒤 내 입력으로 다시 저장해 주세요.';
export const UNKNOWN_OUTCOME_NOTICE =
  '처리 결과를 확인하지 못해 최신 상태를 다시 불러왔습니다. 공개 상태와 게시 이력으로 반영됐는지 확인한 뒤 필요하면 다시 시도해 주세요.';

export type WriteFailure =
  | { kind: 'access'; denied: AccessDenied }
  /** 경합(409) · 결과 모름 — 입력은 지키고 최신 상세를 다시 읽는다 */
  | { kind: 'reload'; notice: string; conflict: boolean }
  | { kind: 'errors'; errors: FormErrors };

/**
 * 초안 저장 · 게시 · 되돌리기 실패.
 * - 401 은 입력을 지키고 다시 로그인을 안내한다(`SESSION_EXPIRED_ON_SAVE`). 403 은 권한 안내.
 * - 409 `STORE_BRAND_020` · 버전 오류(`101`) · 결과 모름(502 · 504)은 다시 읽는다. **자동으로 다시 보내지 않는다**
 *   (저장은 멱등이 아니다 — 같은 본문도 새 버전).
 * - 대체 텍스트(`102`) · 자산(`103`)은 업무 문구, 저장소 장애(`030`)는 잠시 후 다시.
 *   되돌리기의 `103` 은 다시 올릴 칸이 없으므로 따로 알린다(`RESTORE_ASSET_MISSING`).
 */
export function writeFailure(
  cause: unknown,
  mode: 'save' | 'publish' | 'restore' = 'save',
): WriteFailure {
  const denied = accessDeniedOf(cause);
  if (denied === 'unauthorized')
    return { kind: 'errors', errors: { form: [SESSION_EXPIRED_ON_SAVE] } };
  if (denied) return { kind: 'access', denied };
  if (!(cause instanceof ApiError)) return { kind: 'errors', errors: { form: [SAVE_FAILED] } };
  if (cause.kind === 'unknownOutcome')
    return { kind: 'reload', notice: UNKNOWN_OUTCOME_NOTICE, conflict: false };
  switch (cause.code) {
    case VERSION_CONFLICT:
    // 버전 오류는 화면이 들고 있는 기준이 틀어졌다는 뜻이다 — 다시 읽는다
    case 'STORE_BRAND_101':
      return { kind: 'reload', notice: CONFLICT_NOTICE, conflict: true };
    case 'STORE_BRAND_102':
      return { kind: 'errors', errors: { form: [ALT_TEXT_REJECTED] } };
    case 'STORE_BRAND_103':
      return {
        kind: 'errors',
        errors: { form: [mode === 'restore' ? RESTORE_ASSET_MISSING : ASSET_REJECTED] },
      };
    case 'STORE_BRAND_001':
      return { kind: 'errors', errors: { form: [NOT_FOUND_NOTICE] } };
    case 'STORE_BRAND_030':
      return { kind: 'errors', errors: { form: [STORAGE_UNAVAILABLE] } };
  }
  if (cause.kind === 'conflict') return { kind: 'reload', notice: CONFLICT_NOTICE, conflict: true };
  return {
    kind: 'errors',
    errors: {
      form: [
        cause.kind === 'rateLimited'
          ? cause.message
          : cause.status === 400
            ? CHECK_FIELDS
            : SAVE_FAILED,
      ],
    },
  };
}

const DECIMAL = /^(0|[1-9]\d{0,18})$/;

/** 10진 문자열 버전 비교(long 범위라 BigInt). 모양이 틀리면 false — 성공으로 보지 않는다 */
export function newerVersion(candidate: string, base: string): boolean {
  return DECIMAL.test(candidate) && DECIMAL.test(base) && BigInt(candidate) > BigInt(base);
}

/** 이 게시 · 되돌리기 실패가 다시 읽어 봐야 하는 것인가 */
export const publishNeedsReload = (cause: unknown) => writeFailure(cause).kind === 'reload';

/** 게시가 경합 · 결과 모름으로 끝나 다시 읽었더니 공개되지 않았다 */
export const PUBLISH_NOT_APPLIED =
  '게시되지 않았습니다. 다른 관리자가 먼저 바꿨을 수 있어 최신 상태를 다시 불러왔습니다. 확인한 뒤 다시 게시해 주세요.';
export const RESTORE_NOT_APPLIED =
  '되돌리지 못했습니다. 다른 관리자가 먼저 바꿨을 수 있어 최신 상태를 다시 불러왔습니다. 확인한 뒤 다시 시도해 주세요.';

/**
 * 게시 · 되돌리기 실패 뒤 판정(푸터 · 메뉴의 `publishOutcome` 과 같은 자리).
 * `writeFailure` 가 다시 읽기로 본 실패(409 · 결과 모름 · 버전 오류)만 다시 읽은 상세(`reloaded`)로 가른다.
 * - 다시 읽은 게시본이 요청 전 기준(`beforeVersion`)보다 **새 버전**이고 그 이미지 · 대체 텍스트가 공개하려던 것
 *   (`intended` — 게시면 저장한 초안, 되돌리기면 그 게시본)과 같으면 성공이다(응답 유실 · 같은 내용의 동시 게시 — 공개 상태가 원하던 것이다).
 *   버전 조건은 요청 전부터 같은 내용이 공개 중이던 경우(되돌리기 대상이 지금 게시본과 같은 내용)를 성공으로 잘못 보지 않게 한다.
 * - 아니면 실패 안내. 게시는 저장한 초안만 하므로 화면을 다시 읽은 초안으로 바꾼다(`resetForm`) — 남기면 "저장하지 않은 변경" 으로 잘못 보인다.
 *   되돌리기는 초안을 건드리지 않으므로 입력을 지킨다(`resetForm: false`).
 */
export type PublishOutcome = { kind: 'done' } | (WriteFailure & { resetForm: boolean });

export function publishOutcome(
  cause: unknown,
  reloaded: BrandAssetsDetail | null,
  intended: BrandAssets,
  mode: 'publish' | 'restore',
  beforeVersion: string,
): PublishOutcome {
  const failure = writeFailure(cause, mode);
  if (failure.kind !== 'reload') return { ...failure, resetForm: false };
  const publication = reloaded?.publication;
  if (
    publication &&
    newerVersion(publication.version, beforeVersion) &&
    sameAssets(publication.assets, intended)
  )
    return { kind: 'done' };
  return {
    kind: 'reload',
    notice: mode === 'publish' ? PUBLISH_NOT_APPLIED : RESTORE_NOT_APPLIED,
    conflict: false,
    resetForm: mode === 'publish',
  };
}

/** 게시 실패 뒤 다시 읽기도 실패했다 — 공개 상태를 모른다 */
export const PUBLISH_RELOAD_FAILED =
  '게시 결과를 확인하지 못했습니다. 화면을 새로 고쳐 공개 상태를 확인한 뒤 필요하면 다시 시도해 주세요.';
