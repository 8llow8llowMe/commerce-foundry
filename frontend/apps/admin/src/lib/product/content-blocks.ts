import type { FormErrors } from '@/lib/api-errors';
import { SANITIZED_PARAM } from './create';
import type { AdminContentBlock, AdminProductDetail, AdminProductMedia } from './detail';
import { addError, INTEGER, isPlainText } from './form-text';

// 어드민 상품 상세 콘텐츠 블록 수정(#826 · BE #810) — `PUT /api/v1/admin/products/{productId}/content-blocks`.
// 제작 공정 · 소재 · 체형별 착용 정보 블록 전체 교체다. 배열 위치가 노출 순서이고 빈 배열은 모두 지운다. 블록 아이디는 저장마다 새로 발급되므로
// 화면은 아이디로 블록을 식별하지 않는다. 같은 유형을 여러 번 둘 수 있다. `fit`(착용 정보)은 FIT 블록에만 보낸다(그 밖에 보내거나 FIT 에 없으면 400 `PRODUCT_005`).
// 이미지는 새로 올리지 않고 이 상품의 **추가(GALLERY) 이미지**를 아이디로 가리킨다(블록마다 4장까지, 고른 순서가 노출 순서).
// 칸 규칙 정본은 BE `ProductContentBlocksUpdateRequest`, 오류 코드는 `backend/docs/api-design-guide.md` §2-21.
// 본문 HTML 은 서버가 상품 설명과 같은 허용 목록으로 정제해 저장한다(막지 않음) — 정제로 바뀐 블록이 있으면 응답 `sanitized` 가 true.

export const BLOCKS_MAX = 10;
export const BLOCK_TITLE_MAX = 60;
export const BLOCK_BODY_MAX = 5000;
export const BLOCK_IMAGES_MAX = 4;
export const MODEL_HEIGHT_MIN = 100;
export const MODEL_HEIGHT_MAX = 250;
export const WORN_SIZE_MAX = 20;
export const FIT_NOTE_MAX = 200;

export type ContentBlockType = 'CRAFT' | 'MATERIAL' | 'FIT';

/** 화면에 보이는 유형 이름과 고르는 순서 */
export const BLOCK_TYPES: readonly ContentBlockType[] = ['CRAFT', 'MATERIAL', 'FIT'];
export const BLOCK_TYPE_LABELS: Record<ContentBlockType, string> = {
  CRAFT: '제작 공정',
  MATERIAL: '소재',
  FIT: '체형별 착용 정보',
};

/** 착용 정보 칸. 유형을 FIT 가 아닌 것으로 바꿔도 입력은 남겨 두고(다시 FIT 로 바꾸면 되살아난다) 보내지만 않는다 */
export type ContentBlockFitForm = {
  modelHeightCm: string;
  wornSize: string;
  note: string;
  noteEn: string;
};

/** 블록 하나. `id` 는 화면 key 용(서버 `blockId` 는 저장마다 바뀐다). `imageIds` 는 고른 순서 */
export type ContentBlockForm = {
  id: string;
  type: ContentBlockType;
  title: string;
  titleEn: string;
  bodyHtml: string;
  bodyHtmlEn: string;
  imageIds: string[];
  fit: ContentBlockFitForm;
};

export type ContentBlockFitBody = {
  modelHeightCm: number;
  wornSize: string;
  note: string | null;
  noteEn: string | null;
};

export type ContentBlockBody = {
  type: ContentBlockType;
  title: string;
  titleEn: string | null;
  bodyHtml: string | null;
  bodyHtmlEn: string | null;
  imageIds: string[];
  /** FIT 블록에만 있다 */
  fit?: ContentBlockFitBody;
};

export type ContentBlocksRequest = { version: number; blocks: ContentBlockBody[] };

/** `ProductContentBlocksAdminResponse` — 저장 응답은 편집용 상세가 아니다 */
export type ContentBlocksSaved = {
  productId: string;
  /** 저장으로 1 오른 상품 버전 */
  version: number;
  contentBlocks: AdminContentBlock[];
  /** 정제로 본문이 바뀐 블록이 하나라도 있다 */
  sanitized: boolean;
};

const emptyFit = (): ContentBlockFitForm => ({
  modelHeightCm: '',
  wornSize: '',
  note: '',
  noteEn: '',
});

export const emptyContentBlock = (id: string): ContentBlockForm => ({
  id,
  type: 'CRAFT',
  title: '',
  titleEn: '',
  bodyHtml: '',
  bodyHtmlEn: '',
  imageIds: [],
  fit: emptyFit(),
});

const typeOf = (block: AdminContentBlock): ContentBlockType =>
  block.type.code === 'MATERIAL' || block.type.code === 'FIT' ? block.type.code : 'CRAFT';

/** 상세 → 폼. 서버 순서(노출 순서) 그대로다 */
export function contentBlocksFormOf(product: AdminProductDetail): ContentBlockForm[] {
  return product.contentBlocks.map((block) => ({
    id: block.blockId,
    type: typeOf(block),
    title: block.title,
    titleEn: block.titleEn ?? '',
    bodyHtml: block.bodyHtml ?? '',
    bodyHtmlEn: block.bodyHtmlEn ?? '',
    imageIds: block.images.map((image) => image.imageId),
    fit: block.fit
      ? {
          modelHeightCm: String(block.fit.modelHeightCm),
          wornSize: block.fit.wornSize,
          note: block.fit.note ?? '',
          noteEn: block.fit.noteEn ?? '',
        }
      : emptyFit(),
  }));
}

/** 블록에 넣을 수 있는 이미지 — 이 상품의 추가(GALLERY) 이미지만. 대표 · 영상은 서버가 400 으로 막는다 */
export const GALLERY_IMAGE = 'GALLERY';
export const galleryImages = (product: AdminProductDetail): AdminProductMedia[] =>
  product.images.filter((media) => media.imageType.code === GALLERY_IMAGE);

/** 이미지 하나 고르기 · 빼기. 이미 있으면 빼고, 없으면 맨 뒤에 더한다(고른 순서 유지). 이미 4장이면 그대로 */
export function toggleBlockImage(imageIds: readonly string[], imageId: string): string[] {
  if (imageIds.includes(imageId)) return imageIds.filter((id) => id !== imageId);
  if (imageIds.length >= BLOCK_IMAGES_MAX) return [...imageIds];
  return [...imageIds, imageId];
}

export const BLOCKS_TOO_MANY = `상세 콘텐츠는 ${BLOCKS_MAX}개까지 둘 수 있습니다.`;
export const TYPE_REQUIRED = '유형을 골라 주세요.';
export const TITLE_INVALID = `제목은 줄바꿈 · 탭 · 보이지 않는 문자 없이 1~${BLOCK_TITLE_MAX}자로 입력해 주세요.`;
export const TITLE_EN_INVALID = `영문 제목은 줄바꿈 · 탭 · 보이지 않는 문자 없이 ${BLOCK_TITLE_MAX}자 이하로 입력해 주세요.`;
export const BODY_TOO_LONG = `본문은 ${BLOCK_BODY_MAX.toLocaleString('ko-KR')}자 이하로 입력해 주세요.`;
export const IMAGES_INVALID = `이미지는 콘텐츠마다 ${BLOCK_IMAGES_MAX}장까지 고를 수 있습니다.`;
export const MODEL_HEIGHT_INVALID = `모델 키는 ${MODEL_HEIGHT_MIN}~${MODEL_HEIGHT_MAX} 사이의 정수(cm)로 입력해 주세요.`;
export const WORN_SIZE_INVALID = `착용 사이즈는 줄바꿈 · 탭 · 보이지 않는 문자 없이 1~${WORN_SIZE_MAX}자로 입력해 주세요.`;
export const FIT_NOTE_INVALID = `착용 메모는 줄바꿈 · 탭 · 보이지 않는 문자 없이 ${FIT_NOTE_MAX}자 이하로 입력해 주세요.`;
export const VERSION_INVALID =
  '수정 기준 버전을 확인하지 못했습니다. 상품 상세에서 이 화면을 다시 열어 주세요.';
/** `PRODUCT_005` — 착용 정보는 체형별 착용 정보 유형에만 있고, 그 유형에는 꼭 있어야 한다 */
export const FIT_TYPE_MISMATCH =
  '착용 정보는 "체형별 착용 정보" 유형에만 넣을 수 있고, 그 유형에는 꼭 필요합니다. 유형과 착용 정보 칸을 확인해 주세요.';
/** `PRODUCT_006` — 이미지 수정에서 지웠거나 대표 이미지로 바뀐 이미지를 골랐다 */
export const IMAGE_NOT_GALLERY =
  '고른 이미지 중에 이 상품의 추가 이미지가 아닌 것이 있습니다. 이미지 수정에서 지웠거나 대표 이미지로 바꾼 이미지일 수 있습니다. 상품 상세에서 이 화면을 다시 열어 이미지를 다시 골라 주세요.';

/** 요청 검증 · 업무 규칙 코드 → 문구. 원시 코드는 화면에 내지 않는다 */
export const CONTENT_BLOCKS_VALIDATION: Record<string, string> = {
  PRODUCT_EDIT_101: VERSION_INVALID,
  PRODUCT_EDIT_115: BLOCKS_TOO_MANY,
  PRODUCT_EDIT_116: TYPE_REQUIRED,
  PRODUCT_EDIT_117: TITLE_INVALID,
  PRODUCT_EDIT_118: TITLE_EN_INVALID,
  PRODUCT_EDIT_119: BODY_TOO_LONG,
  PRODUCT_EDIT_120: IMAGES_INVALID,
  PRODUCT_EDIT_121: MODEL_HEIGHT_INVALID,
  PRODUCT_EDIT_122: WORN_SIZE_INVALID,
  PRODUCT_EDIT_123: FIT_NOTE_INVALID,
  PRODUCT_005: FIT_TYPE_MISMATCH,
  PRODUCT_006: IMAGE_NOT_GALLERY,
};

const blankToNull = (value: string) => (value.trim() === '' ? null : value.trim());

export type BuildContentBlocks =
  { ok: true; request: ContentBlocksRequest } | { ok: false; errors: FormErrors };

/** 제목류 한 줄 칸: 앞뒤 공백을 빼고 길이 · 서식 문자를 본다 */
const lineOk = (value: string, min: number, max: number) =>
  value.length >= min && value.length <= max && isPlainText(value);

/**
 * 폼 → PUT 본문. 배열 순서가 노출 순서다. 빈 영문 · 본문은 null, 착용 정보는 FIT 블록에만 싣는다.
 * 칸 오류 키는 서버 `fieldErrors`(`blocks[0].title`)와 같은 `blocks.0.title` 이다. 검사는 서버와 같은 경계(개수 10 · 이미지 4 · 길이 · 키 100~250)다.
 */
export function contentBlocksRequest(
  form: readonly ContentBlockForm[],
  version: number,
): BuildContentBlocks {
  const errors: FormErrors = {};
  if (form.length > BLOCKS_MAX) addError(errors, 'blocks', BLOCKS_TOO_MANY);

  const blocks = form.map((block, index): ContentBlockBody => {
    const at = (name: string) => `blocks.${index}.${name}`;
    const title = block.title.trim();
    if (!lineOk(title, 1, BLOCK_TITLE_MAX)) addError(errors, at('title'), TITLE_INVALID);
    const titleEn = block.titleEn.trim();
    if (!lineOk(titleEn, 0, BLOCK_TITLE_MAX)) addError(errors, at('titleEn'), TITLE_EN_INVALID);
    const bodyHtml = block.bodyHtml.trim();
    if (bodyHtml.length > BLOCK_BODY_MAX) addError(errors, at('bodyHtml'), BODY_TOO_LONG);
    const bodyHtmlEn = block.bodyHtmlEn.trim();
    if (bodyHtmlEn.length > BLOCK_BODY_MAX) addError(errors, at('bodyHtmlEn'), BODY_TOO_LONG);
    if (block.imageIds.length > BLOCK_IMAGES_MAX) addError(errors, at('imageIds'), IMAGES_INVALID);

    const body: ContentBlockBody = {
      type: block.type,
      title,
      titleEn: blankToNull(titleEn),
      bodyHtml: blankToNull(bodyHtml),
      bodyHtmlEn: blankToNull(bodyHtmlEn),
      imageIds: [...block.imageIds],
    };
    if (block.type !== 'FIT') return body;

    const height = block.fit.modelHeightCm.trim();
    const heightCm = Number(height);
    if (!INTEGER.test(height) || heightCm < MODEL_HEIGHT_MIN || heightCm > MODEL_HEIGHT_MAX) {
      addError(errors, at('fit.modelHeightCm'), MODEL_HEIGHT_INVALID);
    }
    const wornSize = block.fit.wornSize.trim();
    if (!lineOk(wornSize, 1, WORN_SIZE_MAX)) {
      addError(errors, at('fit.wornSize'), WORN_SIZE_INVALID);
    }
    const note = block.fit.note.trim();
    if (!lineOk(note, 0, FIT_NOTE_MAX)) addError(errors, at('fit.note'), FIT_NOTE_INVALID);
    const noteEn = block.fit.noteEn.trim();
    if (!lineOk(noteEn, 0, FIT_NOTE_MAX)) addError(errors, at('fit.noteEn'), FIT_NOTE_INVALID);
    return {
      ...body,
      fit: {
        modelHeightCm: heightCm,
        wornSize,
        note: blankToNull(note),
        noteEn: blankToNull(noteEn),
      },
    };
  });

  if (Object.keys(errors).length > 0) return { ok: false, errors };
  return { ok: true, request: { version, blocks } };
}

/** 바뀐 것이 없나 — 본문(버전 제외)을 비교한다. 칸 오류가 있으면 다르다고 본다(저장을 눌러 오류를 보게) */
export function sameContentBlocks(
  a: readonly ContentBlockForm[],
  b: readonly ContentBlockForm[],
): boolean {
  const body = (form: readonly ContentBlockForm[]) => {
    const built = contentBlocksRequest(form, 0);
    return built.ok ? JSON.stringify(built.request.blocks) : null;
  };
  const left = body(a);
  return left !== null && left === body(b);
}

/** `?sanitized=blocks` — 저장 뒤 상세가 본문을 정리해 저장했다고 한 번 알린다(상세 설명의 `?sanitized=1` 과 구분) */
export const SANITIZED_BLOCKS = 'blocks';

/** 저장 뒤 상세로 — 본문이 정제됐으면 상세가 한 번 알린다 */
export function contentBlocksSavedHref(saved: ContentBlocksSaved): string {
  const base = `/products/${saved.productId}`;
  return saved.sanitized ? `${base}?${SANITIZED_PARAM}=${SANITIZED_BLOCKS}` : base;
}

/** 블록 요약 한 줄(상세) — 유형 이름 · 제목 · 이미지 수 */
export function contentBlockSummary(block: AdminContentBlock): string {
  const images = block.images.length > 0 ? ` · 이미지 ${block.images.length}장` : '';
  return `${block.type.name} · ${block.title}${images}`;
}
