import { describe, expect, it } from 'vitest';
import {
  ALT_REQUIRED,
  ALT_TOO_LONG,
  altTextProblem,
  brandStateOf,
  changeCount,
  draftBodyOf,
  draftErrors,
  EMPTY_FORM,
  formOf,
  isDirty,
  publicStateText,
  safePreviewUrl,
  sameAssets,
  type BrandForm,
} from './form';
import type { BrandAsset, BrandAssets, BrandAssetsDetail } from './types';

const ID_A = '11111111-1111-4111-8111-111111111111';
const ID_B = '22222222-2222-4222-8222-222222222222';
const asset = (id: string, altText: string, kind = 'LOGO'): BrandAsset => ({
  assetId: id,
  altText,
  previewUrl: `/api/v1/admin/store/brand-assets/uploads/${kind}/${id}`,
});

const EMPTY: BrandAssets = { logo: null, darkLogo: null, icon: null };
const DRAFT: BrandAssets = {
  logo: asset(ID_A, '로고'),
  darkLogo: null,
  icon: asset(ID_B, '', 'ICON'),
};

const detail = (
  draft: BrandAssets,
  published: BrandAssets | null,
  version = '5',
): BrandAssetsDetail => ({
  version,
  draft,
  publication: published && {
    version: '4',
    actorMemberId: '9',
    createdAt: '2026-11-01T00:00:00Z',
    restoredFromVersion: null,
    assets: published,
  },
});

describe('formOf · draftBodyOf', () => {
  it('상세 → 편집기 → 저장 본문. 대체 텍스트는 앞뒤 공백을 지우고 빈 칸은 null 이다', () => {
    const form = formOf(DRAFT);
    expect(form.logo).toEqual({
      assetId: ID_A,
      previewUrl: DRAFT.logo!.previewUrl,
      altText: '로고',
    });
    const body = draftBodyOf({ ...form, logo: { ...form.logo!, altText: '  로고 ' } }, '5');
    expect(body).toEqual({
      expectedVersion: '5',
      assets: {
        logo: { assetId: ID_A, altText: '로고' },
        darkLogo: null,
        icon: { assetId: ID_B, altText: '' },
      },
    });
  });

  it('자산이 없으면 빈 편집기', () => {
    expect(formOf(null)).toEqual(EMPTY_FORM);
    expect(draftBodyOf(EMPTY_FORM, '0').assets).toEqual({ logo: null, darkLogo: null, icon: null });
  });
});

describe('isDirty · changeCount · sameAssets', () => {
  const base = detail(DRAFT, null);

  it('저장본과 같으면 변경 없음. 공백만 다른 대체 텍스트도 같다', () => {
    const form = formOf(DRAFT);
    expect(isDirty(form, base)).toBe(false);
    expect(isDirty({ ...form, logo: { ...form.logo!, altText: ' 로고 ' } }, base)).toBe(false);
  });

  it('이미지 교체 · 지우기 · 대체 텍스트 변경은 칸 단위로 센다', () => {
    const form: BrandForm = {
      ...formOf(DRAFT),
      logo: { ...formOf(DRAFT).logo!, altText: '새 로고' },
      icon: null,
      darkLogo: { assetId: ID_B, previewUrl: '/x', altText: '어두운' },
    };
    expect(isDirty(form, base)).toBe(true);
    expect(changeCount(form, base)).toBe(3);
  });

  it('미리보기 주소는 비교하지 않는다', () => {
    expect(sameAssets(DRAFT, { ...DRAFT, logo: { ...DRAFT.logo!, previewUrl: '/other' } })).toBe(
      true,
    );
    expect(sameAssets(DRAFT, EMPTY)).toBe(false);
    expect(sameAssets(null, EMPTY)).toBe(true);
  });
});

describe('brandStateOf · publicStateText', () => {
  it('처음(버전 0 · 빈 초안 · 게시본 없음)은 empty', () => {
    const base = detail(EMPTY, null, '0');
    expect(brandStateOf(EMPTY_FORM, base)).toBe('empty');
    expect(publicStateText('empty', base)).toContain('쇼핑몰 이름이 글자로');
  });

  it('저장하지 않은 입력이 있으면 dirty', () => {
    const base = detail(EMPTY, null, '0');
    expect(brandStateOf(formOf(DRAFT), base)).toBe('dirty');
  });

  it('저장한 초안이 게시본과 다르면 unpublished, 같으면 published', () => {
    expect(brandStateOf(formOf(DRAFT), detail(DRAFT, null))).toBe('unpublished');
    expect(brandStateOf(formOf(DRAFT), detail(DRAFT, EMPTY))).toBe('unpublished');
    expect(brandStateOf(formOf(DRAFT), detail(DRAFT, DRAFT))).toBe('published');
  });

  it('게시본이 있는데 초안을 모두 비웠으면 게시할 수 있는 초안이다(로고 내리기)', () => {
    expect(brandStateOf(EMPTY_FORM, detail(EMPTY, DRAFT))).toBe('unpublished');
    expect(publicStateText('unpublished', detail(EMPTY, DRAFT))).toContain('이전 게시본');
  });
});

describe('altTextProblem · draftErrors', () => {
  it('로고 · 어두운 로고는 비울 수 없고 아이콘은 비워도 된다', () => {
    expect(altTextProblem('logo', '  ')).toBe(ALT_REQUIRED);
    expect(altTextProblem('darkLogo', '')).toBe(ALT_REQUIRED);
    expect(altTextProblem('icon', '')).toBeNull();
  });

  it('공백을 지운 뒤 160자까지, 제어 문자는 막는다', () => {
    expect(altTextProblem('logo', ` ${'가'.repeat(160)} `)).toBeNull();
    expect(altTextProblem('logo', '가'.repeat(161))).toBe(ALT_REQUIRED);
    expect(altTextProblem('icon', '가'.repeat(161))).toBe(ALT_TOO_LONG);
    expect(altTextProblem('logo', '줄\n바꿈')).toBe(ALT_REQUIRED);
    expect(altTextProblem('icon', '\u0085')).toBe(ALT_TOO_LONG);
  });

  it('오류 키는 칸.altText 이고 빈 칸은 보지 않는다', () => {
    const form: BrandForm = { ...EMPTY_FORM, logo: { ...formOf(DRAFT).logo!, altText: '' } };
    expect(draftErrors(form)).toEqual({ 'logo.altText': [ALT_REQUIRED] });
    expect(draftErrors(EMPTY_FORM)).toEqual({});
  });
});

describe('safePreviewUrl', () => {
  it('관리자 미리보기 경로의 상대 주소만', () => {
    expect(safePreviewUrl(DRAFT.logo!.previewUrl)).toBe(DRAFT.logo!.previewUrl);
  });

  it.each([
    `https://example.com/api/v1/admin/store/brand-assets/uploads/LOGO/${ID_A}`,
    '/api/v1/admin/store/brand-assets/uploads/../../orders',
    `/api/v1/store/brand-assets/images/1/LOGO/${ID_A}`,
    '/api/v1/admin/store/brand-assets/uploads/LOGO/a?x=1',
    null,
  ])('%s 는 null', (url) => {
    expect(safePreviewUrl(url)).toBeNull();
  });
});
