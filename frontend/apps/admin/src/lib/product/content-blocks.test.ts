import { ApiError } from '@cf/api-client';
import { describe, expect, it } from 'vitest';
import {
  BLOCKS_TOO_MANY,
  BODY_TOO_LONG,
  CONTENT_BLOCKS_VALIDATION,
  contentBlocksFormOf,
  contentBlocksRequest,
  contentBlocksSavedHref,
  contentBlockSummary,
  emptyContentBlock,
  FIT_NOTE_INVALID,
  FIT_TYPE_MISMATCH,
  galleryImages,
  IMAGE_NOT_GALLERY,
  IMAGES_INVALID,
  MODEL_HEIGHT_INVALID,
  sameContentBlocks,
  TITLE_EN_INVALID,
  TITLE_INVALID,
  toggleBlockImage,
  WORN_SIZE_INVALID,
  type ContentBlockForm,
} from './content-blocks';
import type { AdminContentBlock, AdminProductMedia } from './detail';
import { sectionFailure, underAny } from './section';
import { adminProduct } from './test-fixtures';
import { UPDATE_CONFLICT } from './update';

const gallery = (imageId: string): AdminProductMedia => ({
  imageId,
  imageType: { code: 'GALLERY', name: '추가', description: '' },
  url: `https://img.test/${imageId}.jpg`,
  width: 800,
  height: 800,
  altText: null,
  displayOrder: 2,
  posterUrl: null,
});

const craft: AdminContentBlock = {
  blockId: '9001',
  type: { code: 'CRAFT', name: '제작 공정', description: '' },
  displayOrder: 1,
  title: '손바느질 깃',
  titleEn: null,
  bodyHtml: '<p>깃을 감쳤습니다.</p>',
  bodyHtmlEn: null,
  images: [gallery('601'), gallery('602')],
  fit: null,
};
const fit: AdminContentBlock = {
  blockId: '9002',
  type: { code: 'FIT', name: '체형별 착용 정보', description: '' },
  displayOrder: 2,
  title: '착용 모습',
  titleEn: 'Fit',
  bodyHtml: null,
  bodyHtmlEn: null,
  images: [],
  fit: { modelHeightCm: 165, wornSize: 'M', note: '한 치수 크게', noteEn: null },
};
const product = adminProduct({ contentBlocks: [craft, fit] });

const block = (patch: Partial<ContentBlockForm> = {}): ContentBlockForm => ({
  ...emptyContentBlock('b'),
  title: '제목',
  ...patch,
});
const errorsOf = (form: ContentBlockForm[]) => {
  const built = contentBlocksRequest(form, 1);
  return built.ok ? null : built.errors;
};

describe('상세 → 폼 → 본문', () => {
  it('서버 순서 · 빈 칸 · 갤러리 이미지 순서를 폼으로 옮기고, 그대로 보내면 바뀐 것이 없다', () => {
    const form = contentBlocksFormOf(product);
    expect(form.map((item) => item.type)).toEqual(['CRAFT', 'FIT']);
    expect(form[0]).toMatchObject({ titleEn: '', bodyHtmlEn: '', imageIds: ['601', '602'] });
    expect(form[1]?.fit).toEqual({
      modelHeightCm: '165',
      wornSize: 'M',
      note: '한 치수 크게',
      noteEn: '',
    });
    expect(sameContentBlocks(form, contentBlocksFormOf(product))).toBe(true);
  });

  it('배열 순서 · 문자열 이미지 아이디 · 빈 영문은 null · FIT 에만 fit 을 싣는다', () => {
    const built = contentBlocksRequest(contentBlocksFormOf(product), 4);
    expect(built).toEqual({
      ok: true,
      request: {
        version: 4,
        blocks: [
          {
            type: 'CRAFT',
            title: '손바느질 깃',
            titleEn: null,
            bodyHtml: '<p>깃을 감쳤습니다.</p>',
            bodyHtmlEn: null,
            imageIds: ['601', '602'],
          },
          {
            type: 'FIT',
            title: '착용 모습',
            titleEn: 'Fit',
            bodyHtml: null,
            bodyHtmlEn: null,
            imageIds: [],
            fit: { modelHeightCm: 165, wornSize: 'M', note: '한 치수 크게', noteEn: null },
          },
        ],
      },
    });
  });

  it('유형을 FIT 에서 다른 유형으로 바꾸면 fit 을 보내지 않고 입력은 폼에 남는다', () => {
    const form = contentBlocksFormOf(product).map((item) =>
      item.type === 'FIT' ? { ...item, type: 'MATERIAL' as const } : item,
    );
    const built = contentBlocksRequest(form, 1);
    expect(built.ok && built.request.blocks[1]).not.toHaveProperty('fit');
    expect(form[1]?.fit.wornSize).toBe('M');
    expect(sameContentBlocks(form, contentBlocksFormOf(product))).toBe(false);
  });

  it('다른 유형을 FIT 로 바꾸면 착용 정보를 검사하고 채우면 보낸다', () => {
    const blank = block({ type: 'FIT' });
    expect(errorsOf([blank])).toMatchObject({
      'blocks.0.fit.modelHeightCm': [MODEL_HEIGHT_INVALID],
      'blocks.0.fit.wornSize': [WORN_SIZE_INVALID],
    });
    const filled = block({
      type: 'FIT',
      fit: { modelHeightCm: ' 170 ', wornSize: ' L ', note: '', noteEn: ' loose ' },
    });
    const built = contentBlocksRequest([filled], 1);
    expect(built.ok && built.request.blocks[0]?.fit).toEqual({
      modelHeightCm: 170,
      wornSize: 'L',
      note: null,
      noteEn: 'loose',
    });
  });

  it('빈 배열은 블록을 모두 지우는 본문이고, 바뀐 것이 있으면 다르다', () => {
    expect(contentBlocksRequest([], 2)).toEqual({ ok: true, request: { version: 2, blocks: [] } });
    expect(sameContentBlocks([], contentBlocksFormOf(product))).toBe(false);
    expect(sameContentBlocks([], [])).toBe(true);
  });

  it('칸 오류가 있으면 다르다고 본다(저장을 눌러 오류를 보게)', () => {
    expect(sameContentBlocks([block({ title: '' })], [block({ title: '' })])).toBe(false);
  });
});

describe('클라이언트 사전 검증 — 서버와 같은 경계', () => {
  it('블록은 10개까지', () => {
    const ten = Array.from({ length: 10 }, (_, i) => block({ id: `${i}` }));
    expect(errorsOf(ten)).toBeNull();
    expect(errorsOf([...ten, block({ id: 'x' })])).toEqual({ blocks: [BLOCKS_TOO_MANY] });
  });

  it('제목은 1~60자 · 서식 문자 불가, 영문 제목은 60자 이하', () => {
    expect(errorsOf([block({ title: '가'.repeat(60) })])).toBeNull();
    expect(errorsOf([block({ title: '  ' })])).toEqual({ 'blocks.0.title': [TITLE_INVALID] });
    expect(errorsOf([block({ title: '가'.repeat(61) })])).toEqual({
      'blocks.0.title': [TITLE_INVALID],
    });
    expect(errorsOf([block({ title: '두 줄\n제목' })])).toEqual({
      'blocks.0.title': [TITLE_INVALID],
    });
    expect(errorsOf([block({ titleEn: 'a'.repeat(61) })])).toEqual({
      'blocks.0.titleEn': [TITLE_EN_INVALID],
    });
  });

  it('본문은 한 · 영 각각 5000자까지', () => {
    expect(
      errorsOf([block({ bodyHtml: 'a'.repeat(5000), bodyHtmlEn: 'b'.repeat(5000) })]),
    ).toBeNull();
    expect(errorsOf([block({ bodyHtml: 'a'.repeat(5001), bodyHtmlEn: 'b'.repeat(5001) })])).toEqual(
      {
        'blocks.0.bodyHtml': [BODY_TOO_LONG],
        'blocks.0.bodyHtmlEn': [BODY_TOO_LONG],
      },
    );
  });

  it('이미지는 블록마다 4장까지', () => {
    expect(errorsOf([block({ imageIds: ['1', '2', '3', '4'] })])).toBeNull();
    expect(errorsOf([block({ imageIds: ['1', '2', '3', '4', '5'] })])).toEqual({
      'blocks.0.imageIds': [IMAGES_INVALID],
    });
  });

  it('모델 키는 100~250 정수, 사이즈는 1~20자, 메모는 200자 이하', () => {
    const fitBlock = (patch: Partial<ContentBlockForm['fit']>) =>
      block({
        type: 'FIT',
        fit: { modelHeightCm: '165', wornSize: 'M', note: '', noteEn: '', ...patch },
      });
    expect(errorsOf([fitBlock({ modelHeightCm: '100' })])).toBeNull();
    expect(errorsOf([fitBlock({ modelHeightCm: '250' })])).toBeNull();
    for (const bad of ['99', '251', '165.5', 'abc', '']) {
      expect(errorsOf([fitBlock({ modelHeightCm: bad })])).toEqual({
        'blocks.0.fit.modelHeightCm': [MODEL_HEIGHT_INVALID],
      });
    }
    expect(errorsOf([fitBlock({ wornSize: 'x'.repeat(21) })])).toEqual({
      'blocks.0.fit.wornSize': [WORN_SIZE_INVALID],
    });
    expect(errorsOf([fitBlock({ note: 'n'.repeat(201), noteEn: 'n'.repeat(201) })])).toEqual({
      'blocks.0.fit.note': [FIT_NOTE_INVALID],
      'blocks.0.fit.noteEn': [FIT_NOTE_INVALID],
    });
  });

  it('FIT 가 아닌 블록의 착용 정보 칸은 검사하지 않는다', () => {
    expect(
      errorsOf([block({ type: 'MATERIAL', fit: { ...emptyContentBlock('x').fit, wornSize: '' } })]),
    ).toBeNull();
  });
});

describe('이미지 고르기', () => {
  it('고른 순서를 유지하고 다시 누르면 빠지며 4장에서 멈춘다', () => {
    let ids: string[] = [];
    ids = toggleBlockImage(ids, '3');
    ids = toggleBlockImage(ids, '1');
    ids = toggleBlockImage(ids, '2');
    expect(ids).toEqual(['3', '1', '2']);
    expect(toggleBlockImage(ids, '1')).toEqual(['3', '2']);
    ids = toggleBlockImage(ids, '4');
    expect(toggleBlockImage(ids, '5')).toEqual(['3', '1', '2', '4']);
  });

  it('갤러리 이미지만 고를 수 있다 — 대표 · 영상은 뺀다', () => {
    const images = galleryImages(
      adminProduct({ images: [...adminProduct().images, gallery('601')] }),
    );
    expect(images.map((media) => media.imageId)).toEqual(['601']);
  });
});

describe('저장 결과 · 요약', () => {
  it('정제됐으면 상세가 알리게 표시를 단다', () => {
    const saved = { productId: '42', version: 5, contentBlocks: [], sanitized: false };
    expect(contentBlocksSavedHref(saved)).toBe('/products/42');
    expect(contentBlocksSavedHref({ ...saved, sanitized: true })).toBe(
      '/products/42?sanitized=blocks',
    );
  });

  it('요약은 유형 이름 · 제목 · 이미지 수이고 코드 원문은 없다', () => {
    expect(contentBlockSummary(craft)).toBe('제작 공정 · 손바느질 깃 · 이미지 2장');
    expect(contentBlockSummary(fit)).toBe('체형별 착용 정보 · 착용 모습');
  });
});

describe('오류 → 운영자 문구', () => {
  const options = { isField: underAny('blocks'), validation: CONTENT_BLOCKS_VALIDATION };
  const failure = (
    status: number,
    code: string | null,
    fieldErrors: ApiError['fieldErrors'] = [],
  ) =>
    sectionFailure(
      new ApiError(status === 409 ? 'conflict' : 'server', status, code, '서버 원문', fieldErrors),
      options,
    );

  it('칸 검증 코드는 해당 블록 칸에 문구로 붙고 원시 코드는 없다', () => {
    const result = failure(400, 'PRODUCT_EDIT_117', [
      { field: 'blocks[1].title', code: 'PRODUCT_EDIT_117', message: '서버 제목' },
      { field: 'blocks[0].imageIds[2]', code: 'PRODUCT_EDIT_120', message: '서버 이미지' },
      { field: 'blocks[0].fit.modelHeightCm', code: 'PRODUCT_EDIT_121', message: '서버 키' },
      { field: 'blocks', code: 'PRODUCT_EDIT_115', message: '서버 개수' },
    ]);
    expect(result).toEqual({
      kind: 'errors',
      reload: false,
      errors: {
        'blocks.1.title': [TITLE_INVALID],
        'blocks.0.imageIds': [IMAGES_INVALID],
        'blocks.0.fit.modelHeightCm': [MODEL_HEIGHT_INVALID],
        blocks: [BLOCKS_TOO_MANY],
      },
    });
    expect(JSON.stringify(result)).not.toContain('PRODUCT_');
  });

  it('유형과 착용 정보 관계(PRODUCT_005) · 갤러리가 아닌 이미지(PRODUCT_006)는 폼 전체 문구', () => {
    expect(failure(400, 'PRODUCT_005')).toEqual({
      kind: 'errors',
      reload: false,
      errors: { form: [FIT_TYPE_MISMATCH] },
    });
    expect(failure(400, 'PRODUCT_006')).toEqual({
      kind: 'errors',
      reload: false,
      errors: { form: [IMAGE_NOT_GALLERY] },
    });
  });

  it('동시 변경(409 PRODUCT_010)은 최신 내용 불러오기를 낸다', () => {
    expect(failure(409, 'PRODUCT_010')).toEqual({
      kind: 'errors',
      reload: true,
      errors: { form: [UPDATE_CONFLICT] },
    });
  });

  it('없는 상품(404 PRODUCT_001)은 gone', () => {
    expect(failure(404, 'PRODUCT_001')).toEqual({ kind: 'gone' });
  });
});
