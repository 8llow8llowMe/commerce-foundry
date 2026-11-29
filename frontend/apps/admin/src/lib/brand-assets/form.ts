import type { FormErrors } from '@/lib/api-errors';
import {
  BRAND_PREVIEW_PREFIX,
  LIMITS,
  type BrandAssetKind,
  type BrandAssets,
  type BrandAssetsDetail,
  type BrandDraftRequest,
} from './types';

/** 편집기의 칸 — 응답 필드 이름과 같다 */
export const SLOT_KEYS = ['logo', 'darkLogo', 'icon'] as const;
export type SlotKey = (typeof SLOT_KEYS)[number];

export const SLOT_KIND: Record<SlotKey, BrandAssetKind> = {
  logo: 'LOGO',
  darkLogo: 'DARK_LOGO',
  icon: 'ICON',
};

/** 칸마다 운영자에게 보이는 이름 · 쓰임 · 파일 안내. 권장 크기는 서버 허용 범위 안에서 고른 값이다 */
export const SLOTS: Record<
  SlotKey,
  { title: string; usage: string; file: string; altRequired: boolean; altHint: string }
> = {
  logo: {
    title: '메인 로고',
    usage: '쇼핑몰 맨 위 가운데에 보이는 로고입니다. 없으면 쇼핑몰 이름이 글자로 보입니다.',
    file: 'PNG · 1MB 이하 · 배경이 투명한 이미지. 권장 크기 가로 400~800px · 세로 80~200px (가능한 크기: 가로 16~1024px · 세로 16~512px)',
    altRequired: true,
    altHint: '화면 낭독기와 이미지가 안 보일 때 읽히는 글입니다. 보통 쇼핑몰 이름을 적습니다.',
  },
  darkLogo: {
    title: '어두운 배경용 로고 (선택)',
    usage:
      '어두운 배경 위에 올릴 밝은색 로고입니다. 지금 쇼핑몰 화면은 밝은 테마라 쓰이지 않고, 어두운 테마를 켤 때 쓰입니다. 비워 두면 그때 메인 로고를 씁니다.',
    file: 'PNG · 1MB 이하 · 배경이 투명한 이미지. 권장 크기 가로 400~800px · 세로 80~200px (가능한 크기: 가로 16~1024px · 세로 16~512px)',
    altRequired: true,
    altHint: '메인 로고와 같은 글을 적으면 됩니다.',
  },
  icon: {
    title: '사이트 아이콘',
    usage:
      '브라우저 탭과 휴대폰 홈 화면에 보이는 작은 아이콘입니다. 없으면 브라우저 기본 아이콘이 보입니다.',
    file: 'PNG · 1MB 이하 · 정사각형 · 배경이 투명한 이미지. 권장 크기 512×512px (가능한 크기: 32~512px 정사각형)',
    altRequired: false,
    altHint: '비워 두어도 됩니다.',
  },
};

/** 칸 하나의 값. previewUrl 은 업로드 · 상세가 준 관리자 미리보기 주소다 */
export type SlotValue = { assetId: string; previewUrl: string; altText: string };
/** 편집기 입력. 저장 전까지 화면에만 있다 — 미리보기도 이 값으로 그린다 */
export type BrandForm = Record<SlotKey, SlotValue | null>;

export const EMPTY_FORM: BrandForm = { logo: null, darkLogo: null, icon: null };

/** 상세 · 게시본의 자산 → 편집기 */
export function formOf(assets: BrandAssets | null | undefined): BrandForm {
  if (!assets) return EMPTY_FORM;
  const slot = (key: SlotKey): SlotValue | null => {
    const asset = assets[key];
    return asset
      ? { assetId: asset.assetId, previewUrl: asset.previewUrl, altText: asset.altText }
      : null;
  };
  return { logo: slot('logo'), darkLogo: slot('darkLogo'), icon: slot('icon') };
}

/** 저장 본문의 자산 부분 — 대체 텍스트는 앞뒤 공백을 지운다. 빈 칸은 null(그 칸을 비운다) */
export function assetsBodyOf(form: BrandForm): BrandDraftRequest['assets'] {
  const slot = (value: SlotValue | null) =>
    value ? { assetId: value.assetId, altText: value.altText.trim() } : null;
  return { logo: slot(form.logo), darkLogo: slot(form.darkLogo), icon: slot(form.icon) };
}

export function draftBodyOf(form: BrandForm, expectedVersion: string): BrandDraftRequest {
  return { expectedVersion, assets: assetsBodyOf(form) };
}

const keyOf = (form: BrandForm) => JSON.stringify(assetsBodyOf(form));

/** 두 자산 묶음이 같은가(이미지 · 대체 텍스트). 미리보기 주소는 보지 않는다 */
export function sameAssets(
  left: BrandAssets | null | undefined,
  right: BrandAssets | null | undefined,
): boolean {
  return keyOf(formOf(left)) === keyOf(formOf(right));
}

export const isEmpty = (form: BrandForm) => SLOT_KEYS.every((key) => form[key] === null);

/** 마지막 저장본(초안)과 입력이 다른가 */
export function isDirty(form: BrandForm, base: BrandAssetsDetail | null): boolean {
  return keyOf(form) !== keyOf(formOf(base?.draft));
}

/** 바뀐 칸 수(저장하지 않은 변경 n건) */
export function changeCount(form: BrandForm, base: BrandAssetsDetail | null): number {
  const saved = assetsBodyOf(formOf(base?.draft));
  const now = assetsBodyOf(form);
  return SLOT_KEYS.filter((key) => JSON.stringify(saved[key]) !== JSON.stringify(now[key])).length;
}

/**
 * 화면 상태.
 * - empty: 게시한 적 없고 초안도 비었다(첫 로고를 올리라는 안내)
 * - dirty: 저장하지 않은 변경이 있다(게시하려면 먼저 저장)
 * - unpublished: 저장한 초안이 게시본과 다르다(게시할 수 있다)
 * - published: 저장한 초안이 지금 게시본과 같다
 */
export type BrandState = 'empty' | 'dirty' | 'unpublished' | 'published';

export function brandStateOf(form: BrandForm, base: BrandAssetsDetail | null): BrandState {
  if (isDirty(form, base)) return 'dirty';
  const publication = base?.publication ?? null;
  if (!publication) return isEmpty(formOf(base?.draft)) ? 'empty' : 'unpublished';
  return sameAssets(base?.draft, publication.assets) ? 'published' : 'unpublished';
}

/** 공개 상태 한 줄 — 초안 저장은 공개되지 않고 게시만 공개된다는 것을 같이 알린다 */
export function publicStateText(state: BrandState, base: BrandAssetsDetail | null): string {
  const published = base?.publication != null;
  switch (state) {
    case 'empty':
      return '아직 등록한 브랜드 이미지가 없습니다. 쇼핑몰에는 쇼핑몰 이름이 글자로 보입니다.';
    case 'published':
      return '저장한 초안이 지금 쇼핑몰에 공개된 게시본과 같습니다.';
    case 'unpublished':
      return published
        ? '게시하지 않은 초안이 있습니다. 쇼핑몰에는 이전 게시본이 보입니다.'
        : '게시하지 않은 초안이 있습니다. 게시하기 전까지 쇼핑몰에는 쇼핑몰 이름이 글자로 보입니다.';
    case 'dirty':
      return published
        ? '저장하지 않은 변경이 있습니다. 쇼핑몰에는 지금 게시본이 그대로 보입니다.'
        : '저장하지 않은 변경이 있습니다. 쇼핑몰은 아직 바뀌지 않았습니다.';
  }
}

export const ALT_REQUIRED = `대체 텍스트를 줄바꿈이나 특수 기호 없이 ${LIMITS.altText}자 이내로 입력해 주세요.`;
export const ALT_TOO_LONG = `대체 텍스트는 줄바꿈이나 특수 기호 없이 ${LIMITS.altText}자 이내로 입력해 주세요.`;

// BE 와 같은 기준 — Java `Character.isISOControl`(C0 · DEL · C1)
const CONTROL = /[\u0000-\u001f\u007f-\u009f]/;

/** 대체 텍스트 문제. 로고 · 어두운 로고는 비울 수 없고, 아이콘은 비워도 된다 */
export function altTextProblem(key: SlotKey, value: string): string | null {
  const text = value.trim();
  if (CONTROL.test(value) || text.length > LIMITS.altText)
    return SLOTS[key].altRequired ? ALT_REQUIRED : ALT_TOO_LONG;
  if (SLOTS[key].altRequired && text === '') return ALT_REQUIRED;
  return null;
}

/** 저장 전 검사. 오류 키는 `logo.altText` 처럼 칸 · 필드다. 빈 칸은 보지 않는다 */
export function draftErrors(form: BrandForm): FormErrors {
  const errors: FormErrors = {};
  for (const key of SLOT_KEYS) {
    const value = form[key];
    if (!value) continue;
    const problem = altTextProblem(key, value.altText);
    if (problem) errors[`${key}.altText`] = [problem];
  }
  return errors;
}

/**
 * 관리자 미리보기 주소. `/api/v1/admin/store/brand-assets/uploads/` 로 시작하는 같은 origin 상대 경로이고
 * 그 뒤는 영문 · 숫자 · `-` · `_` 마디만 받는다. 아니면 null(그리지 않는다) — 다른 호스트 이미지를 어드민 화면에 올리지 않는다.
 */
export function safePreviewUrl(url: unknown): string | null {
  if (typeof url !== 'string' || url.length > 512 || !url.startsWith(BRAND_PREVIEW_PREFIX))
    return null;
  return /^[A-Za-z0-9_-]+(\/[A-Za-z0-9_-]+)*$/.test(url.slice(BRAND_PREVIEW_PREFIX.length))
    ? url
    : null;
}
