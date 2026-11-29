import { ApiError } from '@cf/api-client';
import { describe, expect, it } from 'vitest';
import { SAVE_FAILED, SESSION_EXPIRED_ON_SAVE } from '@/lib/api-errors';
import {
  ALT_TEXT_REJECTED,
  ASSET_REJECTED,
  CHECK_FIELDS,
  CONFLICT_NOTICE,
  newerVersion,
  NOT_FOUND_NOTICE,
  PUBLISH_NOT_APPLIED,
  publishNeedsReload,
  publishOutcome,
  RESTORE_ASSET_MISSING,
  RESTORE_NOT_APPLIED,
  UNKNOWN_OUTCOME_NOTICE,
  writeFailure,
} from './errors';
import { STORAGE_UNAVAILABLE } from './upload';
import type { BrandAssets, BrandAssetsDetail } from './types';

const error = (kind: ApiError['kind'], status: number | null, code: string | null) =>
  new ApiError(kind, status, code, null);

const LOGO: BrandAssets = {
  logo: {
    assetId: '11111111-1111-4111-8111-111111111111',
    altText: '로고',
    previewUrl:
      '/api/v1/admin/store/brand-assets/uploads/LOGO/11111111-1111-4111-8111-111111111111',
  },
  darkLogo: null,
  icon: null,
};
const OTHER: BrandAssets = { ...LOGO, logo: { ...LOGO.logo!, altText: '다른 로고' } };

const detail = (published: BrandAssets | null): BrandAssetsDetail => ({
  version: '9',
  draft: LOGO,
  publication: published && {
    version: '9',
    actorMemberId: '1',
    createdAt: '2026-11-01T00:00:00Z',
    restoredFromVersion: null,
    assets: published,
  },
});

describe('writeFailure', () => {
  it('401 은 입력을 지키는 다시 로그인 안내, 403 은 권한 안내', () => {
    expect(writeFailure(error('unauthorized', 401, null))).toEqual({
      kind: 'errors',
      errors: { form: [SESSION_EXPIRED_ON_SAVE] },
    });
    expect(writeFailure(error('forbidden', 403, 'SECURITY_005'))).toEqual({
      kind: 'access',
      denied: 'forbidden',
    });
  });

  it('409 · 버전 오류는 경합, 결과 모름은 다시 읽기(자동 재전송 없음)', () => {
    expect(writeFailure(error('conflict', 409, 'STORE_BRAND_020'))).toEqual({
      kind: 'reload',
      notice: CONFLICT_NOTICE,
      conflict: true,
    });
    expect(writeFailure(error('server', 400, 'STORE_BRAND_101'))).toMatchObject({
      kind: 'reload',
      conflict: true,
    });
    expect(writeFailure(error('unknownOutcome', 504, null))).toEqual({
      kind: 'reload',
      notice: UNKNOWN_OUTCOME_NOTICE,
      conflict: false,
    });
  });

  it.each([
    ['STORE_BRAND_102', 400, ALT_TEXT_REJECTED],
    ['STORE_BRAND_103', 400, ASSET_REJECTED],
    ['STORE_BRAND_001', 404, NOT_FOUND_NOTICE],
    ['STORE_BRAND_030', 503, STORAGE_UNAVAILABLE],
    ['STORE_BRAND_100', 400, CHECK_FIELDS],
  ])('%s 는 업무 문구', (code, status, message) => {
    expect(writeFailure(error('server', status, code))).toEqual({
      kind: 'errors',
      errors: { form: [message] },
    });
  });

  it('예상 못 한 실패는 저장 실패 문구', () => {
    expect(writeFailure(new Error('boom'))).toEqual({
      kind: 'errors',
      errors: { form: [SAVE_FAILED] },
    });
    expect(writeFailure(error('server', 500, null))).toEqual({
      kind: 'errors',
      errors: { form: [SAVE_FAILED] },
    });
  });
});

describe('publishOutcome', () => {
  const conflict = error('conflict', 409, 'STORE_BRAND_020');

  it('다시 읽기 대상만 다시 읽는다', () => {
    expect(publishNeedsReload(conflict)).toBe(true);
    expect(publishNeedsReload(error('unknownOutcome', 502, null))).toBe(true);
    expect(publishNeedsReload(error('server', 400, 'STORE_BRAND_103'))).toBe(false);
  });

  it('다시 읽은 게시본이 요청 전보다 새 버전이고 공개하려던 것과 같으면 성공', () => {
    expect(publishOutcome(conflict, detail(LOGO), LOGO, 'publish', '8')).toEqual({
      kind: 'done',
    });
    expect(
      publishOutcome(error('unknownOutcome', 504, null), detail(OTHER), OTHER, 'restore', '8'),
    ).toEqual({ kind: 'done' });
  });

  it('같은 내용이어도 요청 전부터 공개 중이던 게시본이면 성공으로 보지 않는다', () => {
    expect(publishOutcome(conflict, detail(LOGO), LOGO, 'restore', '9')).toMatchObject({
      kind: 'reload',
      notice: RESTORE_NOT_APPLIED,
    });
    expect(publishOutcome(conflict, detail(LOGO), LOGO, 'publish', 'x')).toMatchObject({
      kind: 'reload',
    });
  });

  it('공개되지 않았으면 게시는 화면을 다시 읽은 초안으로, 되돌리기는 입력을 지킨다', () => {
    expect(publishOutcome(conflict, detail(OTHER), LOGO, 'publish', '8')).toEqual({
      kind: 'reload',
      notice: PUBLISH_NOT_APPLIED,
      conflict: false,
      resetForm: true,
    });
    expect(publishOutcome(conflict, detail(null), LOGO, 'restore', '8')).toEqual({
      kind: 'reload',
      notice: RESTORE_NOT_APPLIED,
      conflict: false,
      resetForm: false,
    });
  });

  it('다시 읽기 대상이 아니면 실패 그대로. 되돌리기의 자산 오류는 따로 알린다', () => {
    const missing = error('server', 400, 'STORE_BRAND_103');
    expect(publishOutcome(missing, null, LOGO, 'publish', '8')).toEqual({
      kind: 'errors',
      errors: { form: [ASSET_REJECTED] },
      resetForm: false,
    });
    expect(publishOutcome(missing, null, LOGO, 'restore', '8')).toEqual({
      kind: 'errors',
      errors: { form: [RESTORE_ASSET_MISSING] },
      resetForm: false,
    });
  });
});

describe('newerVersion', () => {
  it('10진 문자열을 수로 비교한다(long 범위)', () => {
    expect(newerVersion('10', '9')).toBe(true);
    expect(newerVersion('9', '10')).toBe(false);
    expect(newerVersion('9223372036854775807', '9223372036854775806')).toBe(true);
    expect(newerVersion('5', '5')).toBe(false);
    expect(newerVersion('05', '4')).toBe(false);
  });
});
