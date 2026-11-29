import { ApiError } from '@cf/api-client';
import { describe, expect, it } from 'vitest';
import { FORBIDDEN_INLINE, SESSION_EXPIRED_ON_SAVE } from '@/lib/api-errors';
import { ALT_TEXT_INVALID, NAME_REQUIRED } from '@/lib/product/create';
import { BUSY } from '@/lib/product/create-errors';
import { GENERATION_MAX, regenerateConfirmText } from './detail';
import {
  APPLY_ALREADY_APPLIED,
  APPLY_ALTS_MISMATCH,
  APPLY_BUSY,
  APPLY_EXPIRED,
  APPLY_FACTS_UNCONFIRMED,
  APPLY_IMAGE_STORAGE,
  APPLY_IMAGES_CHANGED,
  APPLY_NOT_FOUND,
  APPLY_NOT_READY,
  APPLY_UNKNOWN,
  applyFailure,
  applyFieldPath,
  GENERATION_UNKNOWN,
  REGENERATE_BUSY,
  REGENERATE_EXHAUSTED,
  REGENERATE_INVALID,
  REGENERATE_NEW_DRAFT,
  REGENERATE_STATE,
  regenerateBody,
  regenerateFailure,
} from './errors';

const business = (status: number, code: string, kind: ApiError['kind'] = 'server') =>
  new ApiError(kind, status, code, '서버 문구');
const validation = (items: { code: string; field: string }[]) =>
  new ApiError(
    'validation',
    400,
    items[0]?.code ?? 'PRODUCT_100',
    '서버 문구',
    items.map((item) => ({ ...item, message: '서버 문구' })),
  );
const errorsOf = (cause: unknown) => {
  const failure = applyFailure(cause);
  if (failure.kind !== 'errors') throw new Error('오류 처리여야 한다');
  return failure;
};

describe('다시 만들기', () => {
  it('본문은 화면에 보이는 지금 회차다', () => {
    expect(regenerateBody(2)).toEqual({ generationNo: 2 });
  });

  it.each([
    ['PRODUCT_DRAFT_054', REGENERATE_EXHAUSTED, true],
    ['PRODUCT_DRAFT_055', REGENERATE_NEW_DRAFT, true],
    ['PRODUCT_DRAFT_053', REGENERATE_BUSY, false],
    ['PRODUCT_DRAFT_051', REGENERATE_STATE, true],
  ])('409 %s 는 운영자 문구이고 코드 원문을 보이지 않는다', (code, message, refresh) => {
    const failure = regenerateFailure(business(409, code, 'conflict'));
    expect(failure).toEqual({ message, refresh });
    expect(failure.message).not.toMatch(/PRODUCT_DRAFT|0\d\d/);
  });

  it.each(['PRODUCT_DRAFT_022', 'PRODUCT_DRAFT_025'])(
    '%s 는 서버 문구를 보이고 화면을 다시 읽는다',
    (code) => {
      expect(regenerateFailure(business(409, code, 'conflict'))).toEqual({
        message: '서버 문구',
        refresh: true,
      });
    },
  );

  it('기능이 닫혀 있으면(050) 서버 문구, 결과 모름(502 · 504 · 연결 끊김)은 같은 회차 재시도 안내다', () => {
    expect(regenerateFailure(business(400, 'PRODUCT_DRAFT_050'))).toEqual({
      message: '서버 문구',
      refresh: false,
    });
    expect(regenerateFailure(new ApiError('unknownOutcome', 504, null, 'x'))).toEqual({
      message: GENERATION_UNKNOWN,
      refresh: false,
    });
    expect(regenerateFailure(new ApiError('network', null, null, 'x')).message).toBe(
      GENERATION_UNKNOWN,
    );
  });

  it.each(['PRODUCT_DRAFT_128', 'PRODUCT_DRAFT_129'])(
    '400 %s(본문 검증)는 결과 모름이 아니라 확정 실패 — 시작하지 않았다고 알리고 화면을 다시 읽는다',
    (code) => {
      const asBody = regenerateFailure(validation([{ code, field: 'generationNo' }]));
      expect(asBody).toEqual({ message: REGENERATE_INVALID, refresh: true });
      expect(asBody.message).not.toBe(GENERATION_UNKNOWN);
      // 칸 없이 최상위 코드로만 와도 같다
      expect(regenerateFailure(business(400, code, 'validation'))).toEqual({
        message: REGENERATE_INVALID,
        refresh: true,
      });
    },
  );

  it('확인 문구는 화면의 지금 회차 다음(n+1)을 알린다', () => {
    expect(regenerateConfirmText(1)).toContain(`2 / ${GENERATION_MAX}회차`);
    expect(regenerateConfirmText(2)).toContain(`3 / ${GENERATION_MAX}회차`);
    expect(regenerateConfirmText(1)).toContain('지금 제안은 사라지고');
    // 본문은 다음 회차가 아니라 화면의 지금 회차다(서버가 같은 회차면 다음을 시작)
    expect(regenerateBody(1)).toEqual({ generationNo: 1 });
  });
});

describe('applyFieldPath — 서버 경로의 product. 접두어', () => {
  it.each([
    ['product.name', 'name'],
    ['product.skus[0].additionalPrice.amount', 'skus[0].additionalPrice.amount'],
    ['product.customOrder.fields[1].label', 'customOrder.fields[1].label'],
    ['imageAltTexts[2]', 'images[2].altText'],
    ['imageAltTexts[1].<list element>', 'images[1].altText'],
    ['confirmedFacts[0].<list element>', 'confirmedFacts[0].<list element>'],
    ['salePrice', 'salePrice'],
  ])('%s → %s', (path, expected) => {
    expect(applyFieldPath(path)).toBe(expected);
  });
});

describe('applyFailure', () => {
  it('401 은 입력을 지키고 로그인 안내, 403 은 접근 상태다', () => {
    expect(errorsOf(new ApiError('unauthorized', 401, null, 'x')).errors).toEqual({
      form: [SESSION_EXPIRED_ON_SAVE],
    });
    expect(applyFailure(new ApiError('forbidden', 403, null, 'x'))).toMatchObject({
      kind: 'access',
      denied: 'forbidden',
    });
    expect(FORBIDDEN_INLINE).toBeTruthy();
  });

  it.each([
    ['PRODUCT_DRAFT_060', APPLY_NOT_READY],
    ['PRODUCT_DRAFT_061', APPLY_ALREADY_APPLIED],
    ['PRODUCT_DRAFT_022', APPLY_EXPIRED],
  ])('409 %s 는 이 초안으로 더 등록할 수 없다(gone)', (code, message) => {
    const failure = errorsOf(business(409, code, 'conflict'));
    expect(failure).toMatchObject({
      errors: { form: [message] },
      step: 'confirm',
      gone: true,
      uncertain: false,
    });
    expect(message).not.toMatch(/PRODUCT_/);
  });

  it('PRODUCT_015(초안 사진이 바뀜)는 새 초안 안내이고 gone 이다', () => {
    expect(errorsOf(business(409, 'PRODUCT_015', 'conflict'))).toMatchObject({
      errors: { form: [APPLY_IMAGES_CHANGED] },
      gone: true,
    });
  });

  it('025(동시 변경)는 화면을 다시 읽고 입력은 남긴다', () => {
    expect(errorsOf(business(409, 'PRODUCT_DRAFT_025', 'conflict'))).toMatchObject({
      errors: { form: [APPLY_BUSY] },
      refresh: true,
      gone: false,
    });
  });

  it('062(확인 안 한 사실)는 검토 단계로, 063(대체 텍스트 수)은 다시 읽는다', () => {
    expect(errorsOf(business(400, 'PRODUCT_DRAFT_062'))).toMatchObject({
      step: 'review',
      errors: { confirmed: [APPLY_FACTS_UNCONFIRMED] },
      refresh: true,
    });
    expect(errorsOf(business(400, 'PRODUCT_DRAFT_063'))).toMatchObject({
      errors: { form: [APPLY_ALTS_MISMATCH] },
      refresh: true,
    });
  });

  it('050(기능 닫힘)은 서버 문구를 보인다', () => {
    expect(errorsOf(business(400, 'PRODUCT_DRAFT_050')).errors).toEqual({ form: ['서버 문구'] });
  });

  it('상품 등록 검증 오류는 product. 접두어를 벗겨 상품 정보 칸에 붙인다', () => {
    const failure = errorsOf(
      validation([
        { code: 'PRODUCT_074', field: 'product.name' },
        { code: 'PRODUCT_084', field: 'product.skus[0].additionalPrice.amount' },
      ]),
    );
    expect(failure.step).toBe('product');
    expect(failure.errors.name).toEqual([NAME_REQUIRED]);
    expect(failure.errors['skus.0.additionalPrice']).toHaveLength(1);
    expect(failure.errors.form).toBeUndefined();
  });

  it('imageAltTexts 검증 오류는 검토 단계의 그 사진 칸이다', () => {
    const failure = errorsOf(validation([{ code: 'PRODUCT_017', field: 'imageAltTexts[1]' }]));
    expect(failure.step).toBe('review');
    expect(failure.errors['altTexts.1']).toEqual([ALT_TEXT_INVALID]);
  });

  it('confirmedFacts 검증 오류는 검토 단계 확인 칸이다', () => {
    const failure = errorsOf(validation([{ code: 'PRODUCT_017', field: 'confirmedFacts[0]' }]));
    expect(failure).toMatchObject({
      step: 'review',
      errors: { confirmed: [APPLY_FACTS_UNCONFIRMED] },
    });
  });

  it('목록 원소 제약 경로(<list element>)도 같은 칸이다 — 대체 텍스트 · 확인한 사실', () => {
    const alt = errorsOf(
      validation([{ code: 'PRODUCT_017', field: 'imageAltTexts[1].<list element>' }]),
    );
    expect(alt.step).toBe('review');
    expect(alt.errors['altTexts.1']).toEqual([ALT_TEXT_INVALID]);
    const fact = errorsOf(
      validation([{ code: 'PRODUCT_017', field: 'confirmedFacts[0].<list element>' }]),
    );
    expect(fact).toMatchObject({
      step: 'review',
      errors: { confirmed: [APPLY_FACTS_UNCONFIRMED] },
    });
  });

  it.each(['PRODUCT_DRAFT_001', 'PRODUCT_DRAFT_127'])(
    '%s(초안 없음 · 잘못된 아이디)는 이 초안으로 더 등록할 수 없다(gone)',
    (code) => {
      expect(errorsOf(business(404, code, 'notFound'))).toMatchObject({
        errors: { form: [APPLY_NOT_FOUND] },
        step: 'confirm',
        gone: true,
        uncertain: false,
      });
    },
  );

  it('카테고리 잠금 충돌(PRODUCT_045)은 확인 단계 문구이고 결과 모름이 아니다', () => {
    expect(errorsOf(business(409, 'PRODUCT_045', 'conflict'))).toMatchObject({
      errors: { form: [BUSY] },
      step: 'confirm',
      uncertain: false,
      gone: false,
    });
  });

  it('이미지 칸 오류(첨부 업무 오류 · 이미지 경로 검증)는 상품 단계가 아니라 초안 사진 바뀜 처리다', () => {
    for (const cause of [
      business(409, 'PRODUCT_032', 'conflict'),
      validation([{ code: 'PRODUCT_017', field: 'product.images[0].uploadKey' }]),
    ]) {
      expect(errorsOf(cause)).toMatchObject({
        errors: { form: [APPLY_IMAGES_CHANGED] },
        step: 'confirm',
        gone: true,
      });
    }
  });

  it('칸 없는 상품 등록 업무 오류(가격 규칙)는 확인 단계 문구다', () => {
    const failure = errorsOf(business(400, 'PRODUCT_016'));
    expect(failure.step).toBe('confirm');
    expect(failure.errors.form).toHaveLength(1);
  });

  it('카테고리가 없어졌으면(012) 상품 정보의 카테고리 칸이다', () => {
    const failure = errorsOf(business(400, 'PRODUCT_012'));
    expect(failure.step).toBe('product');
    expect(failure.errors.categoryId).toHaveLength(1);
  });

  it.each([
    ['network', null, null],
    ['invalidResponse', 200, null],
    ['unknownOutcome', 502, null],
    ['unknownOutcome', 504, null],
    ['unavailable', 503, null],
    ['server', 500, null],
  ] as const)(
    '%s(%s) 는 결과 모름 — 같은 내용으로 다시 등록하게 안내한다',
    (kind, status, code) => {
      const failure = errorsOf(new ApiError(kind, status, code, '서버 문구'));
      expect(failure).toMatchObject({ errors: { form: [APPLY_UNKNOWN] }, uncertain: true });
      expect(failure.gone).toBe(false);
    },
  );

  it('ApiError 가 아닌 예외도 결과 모름이다', () => {
    expect(errorsOf(new TypeError('x')).uncertain).toBe(true);
  });

  it('사진 저장소 503(PRODUCT_035 · 036)은 저장 전 오류라 결과 모름이 아니다', () => {
    for (const code of ['PRODUCT_035', 'PRODUCT_036']) {
      expect(errorsOf(business(503, code, 'unavailable'))).toMatchObject({
        errors: { form: [APPLY_IMAGE_STORAGE] },
        uncertain: false,
      });
    }
  });

  it('요청 제한(429)은 서버 문구다', () => {
    const failure = errorsOf(new ApiError('rateLimited', 429, 'GATEWAY_006', '요청이 많습니다'));
    expect(failure.errors).toEqual({ form: ['요청이 많습니다'] });
    expect(failure.uncertain).toBe(false);
  });
});
