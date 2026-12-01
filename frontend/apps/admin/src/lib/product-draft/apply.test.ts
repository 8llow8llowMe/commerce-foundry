import { ApiError } from '@cf/api-client';
import { describe, expect, it } from 'vitest';
import { emptyProductForm } from '@/lib/product/create';
import {
  allConfirmed,
  applyBody,
  applyBodyKey,
  applyFlowKey,
  applyOutcome,
  confirmErrorTarget,
  confirmSummary,
  CONFIRM_REQUIRED,
  descriptionHtmlOf,
  initialApplyState,
  isReviewErrorKey,
  reviewErrors,
  stillUncertain,
  suggestedAltText,
  suggestionClick,
  suggestionWrite,
  toApplyDraft,
  toggleConfirmed,
  type ApplyState,
} from './apply';
import {
  APPLY_STORAGE_VERSION,
  applyStorageKey,
  clearApplyState,
  editsFor,
  loadApplyState,
  saveApplyState,
  saveEdits,
} from './apply-storage';
import {
  APPLY_FACTS_UNCONFIRMED,
  APPLY_GENERATION_CHANGED,
  APPLY_IMAGES_CHANGED,
  APPLY_UNKNOWN,
  applyFailure,
} from './errors';
import { draftFixture, readyDraftFixture } from './test-fixtures';

const draft = toApplyDraft(readyDraftFixture());
const CODES = ['MATERIALS', 'ORIGIN'];

/** 운영자가 모두 확인하고 가격 · 카테고리를 채운 상태 */
const filled = (patch: Partial<ApplyState> = {}): ApplyState => {
  const start = initialApplyState(draft);
  return {
    ...start,
    form: { ...start.form, categoryId: '10', salePrice: '59,000' },
    confirmed: CODES,
    ...patch,
  };
};

describe('처음 상태 — 운영자 입력이 우선이다', () => {
  it('상품명은 운영자 nameHint 로 시작하고 카테고리도 운영자가 고른 값이다', () => {
    const state = initialApplyState(
      toApplyDraft(readyDraftFixture({ facts: { ...draftFixture().facts, categoryId: '77' } })),
    );
    expect(state.form.name).toBe('린넨 저고리');
    expect(state.form.categoryId).toBe('77');
    expect(state.step).toBe('review');
  });

  it('AI 제안은 상품명 · 설명 · 대체 텍스트 어디에도 자동으로 들어가지 않는다', () => {
    const state = initialApplyState(draft);
    expect(state.form.name).not.toBe('AI 제안 저고리');
    expect(state.form.descriptionHtml).toBe('');
    expect(state.altTexts).toEqual(['']);
    expect(JSON.stringify(state)).not.toContain('AI 제안');
  });

  it('상품명 후보가 없으면 빈 칸이다(제안으로 채우지 않는다)', () => {
    const state = initialApplyState(
      toApplyDraft(readyDraftFixture({ facts: { ...draftFixture().facts, nameHint: null } })),
    );
    expect(state.form.name).toBe('');
  });

  it('클라이언트로 넘기는 초안에는 만든 회원 아이디가 없다', () => {
    expect(JSON.stringify(toApplyDraft(readyDraftFixture()))).not.toContain('9876543210123');
  });

  it('흐름 key 는 초안 · 회차라 다시 만들어 회차가 바뀌면 흐름을 새로 마운트한다', () => {
    expect(applyFlowKey(draft)).toBe('4611686018427387904:1');
    expect(applyFlowKey({ ...draft, generationNo: 2 })).not.toBe(applyFlowKey(draft));
    expect(applyFlowKey({ ...draft, generationNo: 1 })).toBe(applyFlowKey(draft));
  });
});

describe('제안 쓰기 — 확인 없이 덮어쓰지 않는다', () => {
  it('빈 칸(공백뿐 포함)이면 바로 넣는다', () => {
    expect(suggestionWrite('', 'AI 제안')).toBe('write');
    expect(suggestionWrite('   ', 'AI 제안')).toBe('write');
  });

  it('운영자가 입력한 값이 있으면 확인을 받는다', () => {
    expect(suggestionWrite('린넨 저고리', 'AI 제안 저고리')).toBe('confirm');
  });

  it('이미 같은 값이면 할 일이 없다', () => {
    expect(suggestionWrite(' AI 제안 저고리 ', 'AI 제안 저고리')).toBe('same');
  });

  it('제안 설명은 이스케이프한 문단으로 바꿔 넣고 칸에 있는 같은 값은 same 이다', () => {
    const html = descriptionHtmlOf('첫 줄\n둘째 줄 <b>&"\r\n\r\n  새 문단  ');
    expect(html).toBe('<p>첫 줄<br>둘째 줄 &lt;b&gt;&amp;&quot;</p>\n<p>새 문단</p>');
    expect(suggestionWrite(html, descriptionHtmlOf('첫 줄\n둘째 줄 <b>&"\n\n새 문단'))).toBe(
      'same',
    );
    expect(suggestionWrite('<p>직접 쓴 설명</p>', html)).toBe('confirm');
  });

  it('공백만 있는 줄도 문단 사이 빈 줄이다', () => {
    expect(descriptionHtmlOf('첫 문단\n   \n둘째 문단\n\t\n\n셋째')).toBe(
      '<p>첫 문단</p>\n<p>둘째 문단</p>\n<p>셋째</p>',
    );
    expect(descriptionHtmlOf('한 줄\n이어진 줄')).toBe('<p>한 줄<br>이어진 줄</p>');
  });

  it('클릭은 빈 칸만 바로 쓰고, 값이 있는 칸은 확인 상자를 연다(쓰지 않는다), 같은 값이면 아무것도 하지 않는다', () => {
    expect(suggestionClick('write')).toBe('write');
    expect(suggestionClick('confirm')).toBe('ask');
    expect(suggestionClick('same')).toBe('none');
    expect(suggestionClick(suggestionWrite('린넨 저고리', 'AI 제안 저고리'))).toBe('ask');
    expect(suggestionClick(suggestionWrite('', 'AI 제안 저고리'))).toBe('write');
  });

  it('사진 대체 텍스트 제안은 순번으로 찾고 없으면 null 이다', () => {
    expect(suggestedAltText(draft, 0)).toBe('AI 제안 대체 텍스트');
    expect(suggestedAltText(draft, 1)).toBeNull();
    expect(suggestedAltText(toApplyDraft(draftFixture()), 0)).toBeNull();
  });
});

describe('검토 단계', () => {
  it('확인이 필요한 사실을 모두 확인해야 한다', () => {
    expect(allConfirmed(draft, [])).toBe(false);
    expect(allConfirmed(draft, ['MATERIALS'])).toBe(false);
    expect(allConfirmed(draft, CODES)).toBe(true);
    expect(reviewErrors(draft, { altTexts: [''], confirmed: ['MATERIALS'] })).toEqual({
      confirmed: [CONFIRM_REQUIRED],
    });
  });

  it('확인 체크를 켜고 끈다', () => {
    expect(toggleConfirmed([], 'MATERIALS', true)).toEqual(['MATERIALS']);
    expect(toggleConfirmed(['MATERIALS', 'ORIGIN'], 'MATERIALS', false)).toEqual(['ORIGIN']);
    expect(toggleConfirmed(['MATERIALS'], 'MATERIALS', true)).toEqual(['MATERIALS']);
  });

  it('확인할 사실이 없는 초안은 바로 넘어간다', () => {
    const plain = toApplyDraft(readyDraftFixture({ result: null }));
    expect(allConfirmed(plain, [])).toBe(true);
  });

  it('대체 텍스트는 200자 이하 한 줄이다', () => {
    const errors = reviewErrors(draft, { altTexts: ['가'.repeat(201)], confirmed: CODES });
    expect(errors['altTexts.0']).toHaveLength(1);
    expect(
      reviewErrors(draft, { altTexts: ['a\nb'], confirmed: CODES })['altTexts.0'],
    ).toHaveLength(1);
    expect(reviewErrors(draft, { altTexts: ['가'.repeat(200)], confirmed: CODES })).toEqual({});
  });

  it('확인 칸 오류는 아직 확인하지 않은 첫 사실의 체크박스에, 모두 확인했으면 마지막 체크박스에 붙인다', () => {
    const facts = [{ code: 'MATERIALS' }, { code: 'ORIGIN' }];
    expect(confirmErrorTarget(facts, [])).toBe('MATERIALS');
    expect(confirmErrorTarget(facts, ['MATERIALS'])).toBe('ORIGIN');
    expect(confirmErrorTarget(facts, ['ORIGIN', 'MATERIALS'])).toBe('ORIGIN');
    expect(confirmErrorTarget([], [])).toBeNull();
  });

  it('검토 칸 키는 confirmed · altTexts 뿐이다', () => {
    expect(isReviewErrorKey('confirmed')).toBe(true);
    expect(isReviewErrorKey('altTexts.0')).toBe(true);
    expect(isReviewErrorKey('name')).toBe(false);
    expect(isReviewErrorKey('altTextsX')).toBe(false);
    expect(isReviewErrorKey('form')).toBe(false);
  });
});

describe('적용 본문', () => {
  it('이미지 없이 상품 본문 · 사진 수만큼의 대체 텍스트 · 확인한 사실 전부를 보낸다', () => {
    const built = applyBody(
      { ...draft, generationNo: 2 },
      filled({ altTexts: ['  정면 사진  '] }),
      '2026-11-29',
    );
    expect(built.ok).toBe(true);
    if (!built.ok) return;
    expect(built.body.product).not.toHaveProperty('images');
    expect(built.body.product).toMatchObject({
      name: '린넨 저고리',
      categoryId: '10',
      salePrice: { amount: 59000, currency: 'KRW' },
    });
    expect(built.body.imageAltTexts).toEqual(['정면 사진']);
    expect(built.body.confirmedFacts).toEqual(CODES);
    expect(built.body.generationNo).toBe(2);
  });

  it('빈 대체 텍스트는 null 이고 개수는 늘 초안 사진 수와 같다', () => {
    const two = toApplyDraft(
      readyDraftFixture({
        images: [
          ...readyDraftFixture().images,
          {
            url: 'https://cdn.example.test/products/media/7/u2/h2.jpg',
            imageType: 'GALLERY',
            width: null,
            height: null,
          },
        ],
      }),
    );
    const state = { ...initialApplyState(two), confirmed: CODES };
    const built = applyBody(two, {
      ...state,
      form: { ...state.form, categoryId: '10', salePrice: '1000' },
    });
    expect(built.ok && built.body.imageAltTexts).toEqual([null, null]);
    const none = toApplyDraft(readyDraftFixture({ images: [], result: null }));
    const noneState = initialApplyState(none);
    const noImages = applyBody(none, {
      ...noneState,
      form: { ...noneState.form, categoryId: '10', salePrice: '1000' },
    });
    expect(noImages.ok && noImages.body.imageAltTexts).toEqual([]);
  });

  it('같은 상태는 늘 같은 본문이다 — 서버 hash 로 같은 상품이 돌아오는 재시도의 조건', () => {
    const first = applyBody(draft, filled(), '2026-11-29');
    const second = applyBody(draft, filled(), '2026-11-29');
    expect(JSON.stringify(first)).toBe(JSON.stringify(second));
  });

  it('확인 체크 순서 · 켰다 끈 이력이 달라도 본문은 같다', () => {
    const forward = applyBody(draft, filled({ confirmed: ['MATERIALS', 'ORIGIN'] }));
    const reverse = applyBody(draft, filled({ confirmed: ['ORIGIN', 'MATERIALS'] }));
    let toggled: string[] = [];
    toggled = toggleConfirmed(toggled, 'ORIGIN', true);
    toggled = toggleConfirmed(toggled, 'MATERIALS', true);
    toggled = toggleConfirmed(toggled, 'ORIGIN', false);
    toggled = toggleConfirmed(toggled, 'ORIGIN', true);
    const history = applyBody(draft, filled({ confirmed: toggled }));
    expect(applyBodyKey(reverse)).toBe(applyBodyKey(forward));
    expect(applyBodyKey(history)).toBe(applyBodyKey(forward));
    expect(forward.ok && forward.body.confirmedFacts).toEqual(CODES);
  });

  it('검증 기준일(today)이 달라도 본문은 같다 — 날짜를 넘겨 다시 등록해도 같은 상품', () => {
    const today = applyBody(draft, filled(), '2026-11-29');
    const tomorrow = applyBody(draft, filled(), '2026-11-30');
    expect(applyBodyKey(tomorrow)).toBe(applyBodyKey(today));
    expect(applyBodyKey(today)).not.toBeNull();
  });

  it('검토 단계가 먼저, 그다음 상품 정보 오류를 돌려준다', () => {
    const unconfirmed = applyBody(draft, filled({ confirmed: [] }));
    expect(unconfirmed).toMatchObject({ ok: false, step: 'review' });
    const noPrice = initialApplyState(draft);
    const product = applyBody(draft, { ...noPrice, confirmed: CODES });
    expect(product.ok).toBe(false);
    if (!product.ok) {
      expect(product.step).toBe('product');
      expect(product.errors).toHaveProperty('salePrice');
      expect(product.errors).toHaveProperty('categoryId');
    }
  });

  it('운영자가 고친 값이 그대로 본문이 된다(제안으로 되돌리지 않는다)', () => {
    const state = filled();
    const built = applyBody(draft, { ...state, form: { ...state.form, name: '내가 고친 이름' } });
    expect(built.ok && built.body.product.name).toBe('내가 고친 이름');
  });
});

describe('확인 단계 요약', () => {
  it('상품명 · 판매가 · 노출 · 사진 수 · 확인한 사실을 보이고 공개 상태를 안내한다', () => {
    const built = applyBody(draft, filled({ altTexts: ['정면'] }));
    if (!built.ok) throw new Error('본문이 만들어져야 한다');
    const summary = confirmSummary(draft, built.body);
    const rows = Object.fromEntries(summary.rows);
    expect(rows['상품명']).toBe('린넨 저고리');
    expect(rows['판매가']).toBe('59,000원');
    expect(rows['스토어 노출']).toBe('숨김');
    expect(rows['사진']).toContain('1장');
    expect(rows['확인한 사실']).toBe('소재, 원산지');
    expect(summary.publicNote).toContain('고객에게 보이지 않습니다');

    const visible = applyBody(draft, filled({ form: { ...filled().form, visible: true } }));
    if (!visible.ok) throw new Error('본문이 만들어져야 한다');
    expect(confirmSummary(draft, visible.body).publicNote).toContain(
      '고객에게 바로 보일 수 있습니다',
    );
  });
});

describe('등록 결과 → 화면 상태', () => {
  const errorsFailure = (cause: unknown) => {
    const failure = applyFailure(cause);
    if (failure.kind !== 'errors') throw new Error('오류 처리여야 한다');
    return failure;
  };
  const validation = (fields: string[]) =>
    new ApiError(
      'validation',
      400,
      'PRODUCT_074',
      '서버 문구',
      fields.map((field) => ({ code: 'PRODUCT_074', field, message: '서버 문구' })),
    );

  it('결과 모름 안내는 결과를 몰랐던 본문과 지금 본문이 같을 때만 남는다', () => {
    const built = applyBody(draft, filled());
    const key = applyBodyKey(built);
    expect(stillUncertain(key, built)).toBe(true);
    expect(stillUncertain(key, applyBody(draft, filled()))).toBe(true);
    const changed = applyBody(draft, filled({ form: { ...filled().form, name: '바꾼 이름' } }));
    expect(stillUncertain(key, changed)).toBe(false);
    expect(stillUncertain(null, built)).toBe(false);
    expect(stillUncertain(key, applyBody(draft, filled({ confirmed: [] })))).toBe(false);
  });

  it('결과 모름은 확인 단계에 머물고 같은 내용 재시도 안내 · 저장 유지다', () => {
    const outcome = applyOutcome(errorsFailure(new ApiError('unknownOutcome', 504, null, 'x')));
    expect(outcome).toEqual({
      step: 'confirm',
      reviewErrors: {},
      productErrors: {},
      messages: [APPLY_UNKNOWN],
      uncertain: true,
      gone: false,
      clearStorage: false,
      refresh: false,
    });
  });

  it('더 등록할 수 없는 오류(gone)는 보존한 입력을 지우고 화면을 다시 읽는다', () => {
    const outcome = applyOutcome(
      errorsFailure(new ApiError('conflict', 409, 'PRODUCT_DRAFT_061', 'x')),
    );
    expect(outcome).toMatchObject({
      step: 'confirm',
      gone: true,
      clearStorage: true,
      refresh: true,
    });
    expect(outcome.uncertain).toBe(false);
  });

  it('확인 안 한 사실(062)은 검토 단계 확인 칸 · 상품 칸 오류 없음 · 화면 다시 읽기다', () => {
    const outcome = applyOutcome(
      errorsFailure(new ApiError('validation', 400, 'PRODUCT_DRAFT_062', 'x')),
    );
    expect(outcome).toMatchObject({
      step: 'review',
      reviewErrors: { confirmed: [APPLY_FACTS_UNCONFIRMED] },
      productErrors: {},
      messages: [],
      refresh: true,
      clearStorage: false,
    });
  });

  it('회차 충돌(064)은 결과 모름으로 잠그지 않고 최신 초안 검토를 안내한다', () => {
    const outcome = applyOutcome(
      errorsFailure(new ApiError('conflict', 409, 'PRODUCT_DRAFT_064', 'x')),
    );
    expect(outcome).toMatchObject({
      step: 'review',
      reviewErrors: { form: [APPLY_GENERATION_CHANGED] },
      refresh: true,
      uncertain: false,
      gone: false,
      clearStorage: false,
    });
  });

  it('검토 칸과 상품 칸이 함께 틀리면 검토 단계로 가되 칸은 단계별로 나눠 넣는다', () => {
    const outcome = applyOutcome(errorsFailure(validation(['imageAltTexts[0]', 'product.name'])));
    expect(outcome.step).toBe('review');
    expect(Object.keys(outcome.reviewErrors)).toEqual(['altTexts.0']);
    expect(Object.keys(outcome.productErrors)).toEqual(['name']);
  });

  it('상품 칸만 틀리면 상품 정보 단계이고 상품 칸 오류만 넣는다', () => {
    const outcome = applyOutcome(errorsFailure(validation(['product.name'])));
    expect(outcome.step).toBe('product');
    expect(outcome.reviewErrors).toEqual({});
    expect(Object.keys(outcome.productErrors)).toEqual(['name']);
    expect(outcome.messages).toEqual([]);
  });

  it('칸을 모르는 상품 오류(가격 규칙)는 확인 단계 문구다', () => {
    const outcome = applyOutcome(
      errorsFailure(new ApiError('validation', 400, 'PRODUCT_016', '가격 규칙')),
    );
    expect(outcome).toMatchObject({ step: 'confirm', reviewErrors: {}, productErrors: {} });
    expect(outcome.messages).toEqual(['가격 규칙']);
  });

  it('이미지 칸 오류는 상품 단계가 아니라 확인 단계의 초안 사진 바뀜 처리다', () => {
    const outcome = applyOutcome(errorsFailure(new ApiError('conflict', 409, 'PRODUCT_032', 'x')));
    expect(outcome).toMatchObject({
      step: 'confirm',
      productErrors: {},
      messages: [APPLY_IMAGES_CHANGED],
      gone: true,
      clearStorage: true,
    });
  });

  it('상품 정보 단계 오류에 폼 전체 문구가 섞이면 그 단계 폼 요약에도 붙인다', () => {
    const outcome = applyOutcome({
      kind: 'errors',
      errors: { name: ['상품명 오류'], form: ['폼 문구'] },
      step: 'product',
      uncertain: false,
      refresh: false,
      gone: false,
    });
    expect(outcome.productErrors).toEqual({ name: ['상품명 오류'], form: ['폼 문구'] });
    expect(outcome.messages).toEqual(['폼 문구']);
  });
});

describe('입력 보존(sessionStorage)', () => {
  const memory = () => {
    const map = new Map<string, string>();
    return {
      map,
      getItem: (key: string) => map.get(key) ?? null,
      setItem: (key: string, value: string) => void map.set(key, value),
      removeItem: (key: string) => void map.delete(key),
    };
  };

  it('저장한 입력을 그대로 이어받는다 — 운영자 값을 nameHint · AI 제안으로 되돌리지 않는다', () => {
    const storage = memory();
    const state = filled({ step: 'product', altTexts: ['내 대체 텍스트'] });
    state.form = { ...state.form, name: '내가 정한 이름', descriptionHtml: '<p>직접</p>' };
    saveApplyState(storage, draft, state);
    const loaded = loadApplyState(storage, draft);
    expect(loaded?.step).toBe('product');
    expect(loaded?.form.name).toBe('내가 정한 이름');
    expect(loaded?.form.descriptionHtml).toBe('<p>직접</p>');
    expect(loaded?.form.salePrice).toBe('59,000');
    expect(loaded?.altTexts).toEqual(['내 대체 텍스트']);
    expect(loaded?.confirmed).toEqual(CODES);
  });

  it('다시 만든 회차 · 사진 수가 다른 초안 · 깨진 값 · 모르는 버전은 쓰지 않는다', () => {
    const storage = memory();
    saveApplyState(storage, draft, filled());
    expect(loadApplyState(storage, { ...draft, generationNo: 2 })).toBeNull();
    expect(loadApplyState(storage, { ...draft, images: [] })).toBeNull();
    storage.map.set(applyStorageKey(draft.draftId), '{not json');
    expect(loadApplyState(storage, draft)).toBeNull();
    storage.map.set(applyStorageKey(draft.draftId), JSON.stringify({ v: 99 }));
    expect(loadApplyState(storage, draft)).toBeNull();
    storage.map.set(
      applyStorageKey(draft.draftId),
      JSON.stringify({ v: 1, generationNo: 1, step: 'x' }),
    );
    expect(loadApplyState(storage, draft)).toBeNull();
  });

  it('지금 초안에 없는 확인 코드는 버리고 이미지 칸은 비운다', () => {
    const storage = memory();
    saveApplyState(storage, draft, filled({ confirmed: ['MATERIALS', 'GONE'] }));
    const loaded = loadApplyState(storage, draft);
    expect(loaded?.confirmed).toEqual(['MATERIALS']);
    expect(loaded?.form.thumbnail.upload).toBeNull();
    expect(loaded?.form.gallery).toEqual([]);
  });

  it('초안마다 다른 키이고 지우면 없다', () => {
    const storage = memory();
    saveApplyState(storage, draft, filled());
    expect([...storage.map.keys()]).toEqual([applyStorageKey(draft.draftId)]);
    clearApplyState(storage, draft.draftId);
    expect(loadApplyState(storage, draft)).toBeNull();
  });

  it('저장소를 못 쓰면 예외 없이 메모리 상태로만 동작한다', () => {
    const broken = {
      getItem: () => {
        throw new Error('blocked');
      },
      setItem: () => {
        throw new Error('quota');
      },
      removeItem: () => {
        throw new Error('blocked');
      },
    };
    expect(() => saveApplyState(broken, draft, filled())).not.toThrow();
    expect(() => clearApplyState(broken, draft.draftId)).not.toThrow();
    expect(loadApplyState(broken, draft)).toBeNull();
  });

  it('칸 타입이 틀려 본문을 만들다 던지는 값(옛 폼 모양)은 쓰지 않고 키를 지운다', () => {
    const storage = memory();
    saveApplyState(storage, draft, filled());
    const key = applyStorageKey(draft.draftId);
    const stored = JSON.parse(storage.map.get(key) ?? '{}');
    storage.map.set(key, JSON.stringify({ ...stored, form: { ...stored.form, summary: 5 } }));
    expect(loadApplyState(storage, draft)).toBeNull();
    expect(storage.map.has(key)).toBe(false);
  });

  it('아직 다 채우지 않아 검증에 걸리는 입력은 정상 입력이라 그대로 이어받는다', () => {
    const storage = memory();
    saveApplyState(storage, draft, { ...initialApplyState(draft), step: 'product' });
    const loaded = loadApplyState(storage, draft);
    expect(loaded?.step).toBe('product');
    expect(storage.map.has(applyStorageKey(draft.draftId))).toBe(true);
  });

  it('저장 버전은 폼 칸 목록과 함께 고정한다 — 폼 모양을 바꿔 이 시험이 깨지면 APPLY_STORAGE_VERSION 을 올리고 고친다', () => {
    expect({
      version: APPLY_STORAGE_VERSION,
      formKeys: Object.keys(emptyProductForm()).sort(),
    }).toEqual({
      version: 1,
      formKeys: [
        'categoryId',
        'categoryIds',
        'currency',
        'customOrder',
        'descriptionHtml',
        'expectedShipDate',
        'gallery',
        'listPrice',
        'maxQuantityPerOrder',
        'name',
        'optionGroups',
        'preorder',
        'salePrice',
        'saleStatus',
        'skus',
        'summary',
        'thumbnail',
        'visible',
      ],
    });
  });

  it('바꾼 상태는 그 상태를 만든 회차에서만 쓴다', () => {
    const state = filled();
    expect(editsFor({ generationNo: 1, state }, 1)).toBe(state);
    expect(editsFor({ generationNo: 1, state }, 2)).toBeNull();
    expect(editsFor(null, 1)).toBeNull();
  });

  it('저장 effect 는 옛 회차에서 바꾼 값을 새 회차 키로 다시 쓰지 않는다', () => {
    const storage = memory();
    const regenerated = { ...draft, generationNo: 2 };
    expect(saveEdits(storage, regenerated, { generationNo: 1, state: filled() })).toBe(false);
    expect(storage.map.size).toBe(0);
    expect(saveEdits(storage, regenerated, null)).toBe(false);
    expect(saveEdits(null, draft, { generationNo: 1, state: filled() })).toBe(false);
    expect(saveEdits(storage, draft, { generationNo: 1, state: filled() })).toBe(true);
    expect(loadApplyState(storage, draft)?.confirmed).toEqual(CODES);
  });

  it('토큰 · 사진 파일 같은 값은 저장 본문에 없다', () => {
    const storage = memory();
    saveApplyState(storage, draft, filled());
    const raw = storage.map.get(applyStorageKey(draft.draftId)) ?? '';
    expect(raw).not.toMatch(/token|authorization|cookie/i);
  });
});
