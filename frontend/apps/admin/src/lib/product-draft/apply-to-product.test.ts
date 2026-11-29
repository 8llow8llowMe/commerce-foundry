import { ApiError } from '@cf/api-client';
import { describe, expect, it } from 'vitest';
import { SESSION_EXPIRED_ON_SAVE } from '@/lib/api-errors';
import { NAME_REQUIRED, SUMMARY_INVALID } from '@/lib/product/create';
import { adminProduct } from '@/lib/product/test-fixtures';
import { CONFIRM_REQUIRED, descriptionHtmlOf, suggestionWrite, toApplyDraft } from './apply';
import {
  APPLY_TO_PRODUCT_STORAGE_VERSION,
  applyStorageKey,
  applyToProductStorageKey,
  clearApplyToProductState,
  loadApplyToProductState,
  saveApplyToProductState,
} from './apply-storage';
import {
  afterAppliedToProduct,
  applyToProductBody,
  applyToProductBodyKey,
  applyToProductFlowKey,
  applyToProductOutcome,
  applyToProductPath,
  applyToProductView,
  changedElsewhere,
  compareRows,
  dangerMessages,
  editText,
  infoMessage,
  initialApplyToProductState,
  messagesAfterMove,
  pickTarget,
  textFormFor,
  toApplyTarget,
  UNCHANGED_ITEMS,
  type ApplyTarget,
  type ApplyTextForm,
  type ApplyToProductState,
} from './apply-to-product';
import {
  APPLY_EXPIRED,
  APPLY_FACTS_UNCONFIRMED,
  APPLY_NOT_FOUND,
  APPLY_TO_PRODUCT_ALREADY,
  APPLY_TO_PRODUCT_BUSY,
  APPLY_TO_PRODUCT_CONFLICT,
  APPLY_TO_PRODUCT_FAILED,
  APPLY_TO_PRODUCT_GONE,
  APPLY_TO_PRODUCT_INVALID,
  APPLY_TO_PRODUCT_NOT_READY,
  APPLY_TO_PRODUCT_UNKNOWN,
  applyToProductFailure,
  productReloadFailure,
} from './errors';
import { readyDraftFixture } from './test-fixtures';

const draft = toApplyDraft(readyDraftFixture());
const target = toApplyTarget(adminProduct()) as ApplyTarget;
const ALL = ['MATERIALS', 'ORIGIN'];

const stateWith = (patch: Partial<ApplyToProductState> = {}): ApplyToProductState => ({
  ...initialApplyToProductState(target),
  confirmed: ALL,
  ...patch,
});
/** 세 칸을 운영자가 바꾼 상태 */
const editedWith = (form: ApplyTextForm, patch: Partial<ApplyToProductState> = {}) =>
  editText(stateWith(patch), target, form);

const bodyOf = (state: ApplyToProductState, on: ApplyTarget = target) => {
  const built = applyToProductBody(draft, on, state);
  if (!built.ok) throw new Error(`본문이어야 한다: ${JSON.stringify(built.errors)}`);
  return built.body;
};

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
  const failure = applyToProductFailure(cause);
  if (failure.kind !== 'errors') throw new Error('오류 처리여야 한다');
  return failure;
};

describe('대상 · 처음 값', () => {
  it('상세에서 버전 · 국문 문구만 넘기고(회원 아이디 없음) 버전이 없으면 적용할 수 없다', () => {
    expect(target).toEqual({
      productId: '4611686018427387904',
      version: 3,
      name: '테스트 저고리',
      summary: '가볍게 입는 저고리',
      descriptionHtml: '<p>소재 <strong>면</strong></p>',
    });
    expect(JSON.stringify(target)).not.toContain('9001');
    expect(toApplyTarget(adminProduct({ version: null }))).toBeNull();
  });

  it('처음 값은 지금 상품 값이고 AI 제안은 들어가지 않는다', () => {
    const state = initialApplyToProductState(target);
    expect(state).toEqual({ step: 'review', edited: {}, baseline: {}, confirmed: [] });
    expect(textFormFor(target, state)).toEqual({
      name: '테스트 저고리',
      summary: '가볍게 입는 저고리',
      descriptionHtml: '<p>소재 <strong>면</strong></p>',
    });
    expect(JSON.stringify(textFormFor(target, state))).not.toContain('AI 제안');
    const empty = textFormFor({ ...target, summary: null, descriptionHtml: null }, state);
    expect(empty).toEqual({ name: '테스트 저고리', summary: '', descriptionHtml: '' });
  });

  it('값이 있는 칸이라 "제안 쓰기" 는 바로 쓰지 않고 확인을 받는다(상세 설명은 변환한 값 기준)', () => {
    const form = textFormFor(target, initialApplyToProductState(target));
    const suggestion = draft.result?.suggestion;
    expect(suggestionWrite(form.name, suggestion?.name ?? '')).toBe('confirm');
    expect(
      suggestionWrite(form.descriptionHtml, descriptionHtmlOf(suggestion?.description ?? '')),
    ).toBe('confirm');
  });

  it('주소 · key 는 초안 · 회차 · 상품으로 나뉜다', () => {
    expect(applyToProductPath('7')).toBe('/api/v1/admin/product-drafts/7/apply-to-product');
    expect(applyToProductFlowKey(draft, '42')).toBe(`${draft.draftId}:1:42`);
  });
});

describe('운영자 입력 우선 — 바꾼 칸만 지킨다', () => {
  // A 가 v3(요약 S1)에서 상세 설명만 바꾸는 사이 B 가 요약을 S2 로 바꿔 v4 가 됐다
  const v4: ApplyTarget = { ...target, version: 4, summary: '다른 사람이 고친 요약' };
  const mine = editText(stateWith(), target, { descriptionHtml: '<p>내 설명</p>' });

  it('손대지 않은 칸은 새 대상 값을 따르고 바꾼 칸은 운영자 값이다', () => {
    expect(mine.edited).toEqual({ descriptionHtml: '<p>내 설명</p>' });
    expect(mine.baseline).toEqual({ descriptionHtml: '<p>소재 <strong>면</strong></p>' });
    expect(textFormFor(v4, mine)).toEqual({
      name: '테스트 저고리',
      summary: '다른 사람이 고친 요약',
      descriptionHtml: '<p>내 설명</p>',
    });
  });

  it('다시 읽은 대상으로 만든 본문은 다른 사람이 고친 요약을 되돌리지 않는다', () => {
    const body = bodyOf(mine, v4);
    expect(body).toMatchObject({
      version: 4,
      summary: '다른 사람이 고친 요약',
      descriptionHtml: '<p>내 설명</p>',
    });
    const rows = compareRows(v4, body, changedElsewhere(v4, mine));
    expect(rows.find((row) => row.field === 'summary')).toMatchObject({ changed: false });
  });

  it('원래 값으로 되돌려 써도 바꾼 칸이다 — 운영자 값으로 지킨다', () => {
    const back = editText(stateWith(), target, { summary: '가볍게 입는 저고리' });
    expect(textFormFor(v4, back).summary).toBe('가볍게 입는 저고리');
    expect(changedElsewhere(v4, back)).toEqual(['summary']);
  });

  it('바꾼 칸이 상품 쪽에서도 바뀌었으면 "다른 곳에서도 바뀐 칸" 이고, 같은 값이면 알리지 않는다', () => {
    const summary = editText(stateWith(), target, { summary: '내 요약' });
    expect(changedElsewhere(target, summary)).toEqual([]);
    expect(changedElsewhere(v4, summary)).toEqual(['summary']);
    const rows = compareRows(v4, bodyOf(summary, v4), changedElsewhere(v4, summary));
    expect(rows.find((row) => row.field === 'summary')?.changedElsewhere).toBe(true);
    expect(rows.find((row) => row.field === 'name')?.changedElsewhere).toBe(false);
    const same = editText(stateWith(), target, { summary: '다른 사람이 고친 요약' });
    expect(changedElsewhere(v4, same)).toEqual([]);
  });

  it('기준값은 처음 고친 때의 상품 값이고 다시 고쳐도 바뀌지 않는다', () => {
    const first = editText(stateWith(), target, { summary: 'a' });
    const second = editText(first, v4, { summary: 'b' });
    expect(second.baseline.summary).toBe('가볍게 입는 저고리');
    // 다시 읽은 뒤 처음 고친 칸은 그때 값이 기준이다
    const afterReload = editText(stateWith(), v4, { name: '새 이름' });
    expect(afterReload.baseline).toEqual({ name: '테스트 저고리' });
    expect(changedElsewhere(v4, afterReload)).toEqual([]);
  });

  it('복원한 입력의 기준값은 이 화면을 연 때의 상품 값이다(저장소에는 상품 값이 없다)', () => {
    const restored = initialApplyToProductState(target, {
      step: 'confirm',
      edited: { name: '저장한 이름' },
      confirmed: ALL,
    });
    expect(restored).toEqual({
      step: 'confirm',
      edited: { name: '저장한 이름' },
      baseline: { name: '테스트 저고리' },
      confirmed: ALL,
    });
    expect(textFormFor(v4, restored).summary).toBe('다른 사람이 고친 요약');
  });
});

describe('화면 판정', () => {
  const v4: ApplyTarget = { ...target, version: 4, name: '새 버전 이름' };

  it('pickTarget — 다시 읽은 대상과 서버가 다시 그린 대상 중 새 버전, 같으면 다시 읽은 쪽', () => {
    expect(pickTarget(target, null)).toBe(target);
    expect(pickTarget(target, v4)).toBe(v4);
    expect(pickTarget(v4, target)).toBe(v4);
    const sameVersion = { ...target, name: '다시 읽음' };
    expect(pickTarget(target, sameVersion)).toBe(sameVersion);
  });

  it('결과 모름은 본문이 그때와 같을 때만이고 잠근다 — 대상 버전이 바뀌면 풀린다', () => {
    const state = stateWith({ step: 'confirm' });
    const key = applyToProductBodyKey(applyToProductBody(draft, target, state));
    const view = applyToProductView({ draft, target, state, uncertainKey: key, saving: false });
    expect(view).toMatchObject({ step: 'confirm', uncertain: true, locked: true });
    const moved = applyToProductView({
      draft,
      target: v4,
      state,
      uncertainKey: key,
      saving: false,
    });
    expect(moved).toMatchObject({ uncertain: false, locked: false });
    expect(moved.form.name).toBe('새 버전 이름');
    expect(
      applyToProductView({ draft, target, state, uncertainKey: null, saving: true }).locked,
    ).toBe(true);
  });

  it('확인 단계인데 본문을 만들 수 없으면 검토 단계를 그리고 비교가 없다', () => {
    const state = stateWith({ step: 'confirm', confirmed: [] });
    const view = applyToProductView({ draft, target, state, uncertainKey: null, saving: false });
    expect(view.step).toBe('review');
    expect(view.rows).toBeNull();
  });

  it('단계를 옮기면 결과 모름이 아닐 때 확인 단계 문구를 비운다', () => {
    const messages = dangerMessages(['실패']);
    expect(messagesAfterMove(messages, false)).toEqual([]);
    expect(messagesAfterMove(messages, true)).toBe(messages);
    expect(infoMessage('안내')).toEqual([{ tone: 'info', text: '안내' }]);
    expect(messages).toEqual([{ tone: 'danger', text: '실패' }]);
  });
});

describe('본문', () => {
  it('대상 · 버전 · 세 칸 · 확인 속성만 싣고 이미지 · 대체 텍스트 · 판매 상태 · 노출은 없다', () => {
    const body = bodyOf(
      editedWith({ name: ' 새 이름 ', summary: '요약', descriptionHtml: '<p>설명</p>' }),
    );
    expect(body).toEqual({
      productId: '4611686018427387904',
      version: 3,
      name: '새 이름',
      summary: '요약',
      descriptionHtml: '<p>설명</p>',
      confirmedFacts: ALL,
    });
    expect(Object.keys(body).sort()).toEqual(
      ['confirmedFacts', 'descriptionHtml', 'name', 'productId', 'summary', 'version'].sort(),
    );
  });

  it('빈 요약 · 빈 설명은 null 로 보낸다(서버가 지운다)', () => {
    const body = bodyOf(editedWith({ name: '이름', summary: '   ', descriptionHtml: ' ' }));
    expect(body.summary).toBeNull();
    expect(body.descriptionHtml).toBeNull();
  });

  it('같은 상태 · 같은 버전은 같은 본문이다 — 확인 순서 · 켰다 끈 이력과 상관없다', () => {
    const a = applyToProductBody(draft, target, stateWith({ confirmed: ['MATERIALS', 'ORIGIN'] }));
    const b = applyToProductBody(draft, target, stateWith({ confirmed: ['ORIGIN', 'MATERIALS'] }));
    expect(applyToProductBodyKey(a)).toBe(applyToProductBodyKey(b));
    expect(applyToProductBodyKey(a)).not.toBeNull();
    // 버전이 바뀌면(충돌 뒤 다시 읽음) 다른 본문이다 — 결과 모름 안내를 거둔다
    const reloaded = applyToProductBody(draft, { ...target, version: 4 }, stateWith());
    expect(applyToProductBodyKey(reloaded)).not.toBe(applyToProductBodyKey(a));
  });

  it('확인할 사실을 다 확인하지 않았거나 칸이 틀리면 본문이 아니라 검토 칸 오류다', () => {
    const built = applyToProductBody(
      draft,
      target,
      editedWith(
        { name: '', summary: '줄\n바꿈', descriptionHtml: '' },
        { confirmed: ['MATERIALS'] },
      ),
    );
    expect(built).toEqual({
      ok: false,
      errors: { confirmed: [CONFIRM_REQUIRED], name: [NAME_REQUIRED], summary: [SUMMARY_INVALID] },
    });
    expect(applyToProductBodyKey(built)).toBeNull();
  });
});

describe('확인 단계 비교', () => {
  it('칸별 지금 값 → 바뀔 값이고 바뀌지 않은 칸은 changed=false(그대로)', () => {
    const body = bodyOf(editText(stateWith(), target, { name: '새 이름', summary: '' }));
    const plain = { trimmedOnly: false, changedElsewhere: false };
    expect(compareRows(target, body)).toEqual([
      {
        field: 'name',
        label: '상품명',
        before: '테스트 저고리',
        after: '새 이름',
        changed: true,
        ...plain,
      },
      {
        field: 'summary',
        label: '요약',
        before: '가볍게 입는 저고리',
        after: '',
        changed: true,
        ...plain,
      },
      {
        field: 'descriptionHtml',
        label: '상세 설명',
        before: '<p>소재 <strong>면</strong></p>',
        after: '<p>소재 <strong>면</strong></p>',
        changed: false,
        ...plain,
      },
    ]);
  });

  it('앞뒤 공백만 다르면 "앞뒤 공백 정리" 다(손대지 않은 칸도 본문은 앞뒤 공백을 뺀다)', () => {
    const spaced: ApplyTarget = { ...target, name: ' 테스트 저고리 ' };
    const rows = compareRows(spaced, bodyOf(stateWith(), spaced));
    expect(rows[0]).toMatchObject({ field: 'name', changed: true, trimmedOnly: true });
    expect(rows[1]).toMatchObject({ changed: false, trimmedOnly: false });
  });

  it('바뀌지 않는 것 목록은 계약의 항목을 운영자 언어로 담는다', () => {
    for (const item of [
      '판매 상태',
      '스토어 노출',
      '가격',
      '재고 수량',
      '옵션 · SKU',
      '카테고리',
      '이미지',
    ]) {
      expect(UNCHANGED_ITEMS).toContain(item);
    }
    expect(UNCHANGED_ITEMS.join(' ')).toContain('영문');
    expect(UNCHANGED_ITEMS.join(' ')).toContain('맞춤 제작');
    expect(UNCHANGED_ITEMS.join(' ')).toContain('예약');
  });
});

describe('오류 매핑(applyToProductFailure)', () => {
  it('409 PRODUCT_010 은 지금 값을 다시 불러오게 하고 입력을 지킨다', () => {
    const failure = errorsOf(business(409, 'PRODUCT_010', 'conflict'));
    expect(failure).toMatchObject({
      errors: { form: [APPLY_TO_PRODUCT_CONFLICT] },
      step: 'confirm',
      reload: true,
      gone: null,
      uncertain: false,
    });
  });

  it('404 PRODUCT_001 은 상품이 없다 — 다른 상품을 고르게 한다', () => {
    expect(errorsOf(business(404, 'PRODUCT_001', 'notFound'))).toMatchObject({
      errors: { form: [APPLY_TO_PRODUCT_GONE] },
      gone: 'product',
    });
  });

  it.each([
    ['PRODUCT_DRAFT_060', APPLY_TO_PRODUCT_NOT_READY, true],
    ['PRODUCT_DRAFT_061', APPLY_TO_PRODUCT_ALREADY, true],
    ['PRODUCT_DRAFT_022', APPLY_EXPIRED, true],
    ['PRODUCT_DRAFT_001', APPLY_NOT_FOUND, false],
    ['PRODUCT_DRAFT_127', APPLY_NOT_FOUND, false],
  ])('%s 는 이 초안으로 더 적용할 수 없다(gone=draft)', (code, message, refresh) => {
    const failure = errorsOf(business(409, code, 'conflict'));
    expect(failure).toMatchObject({ errors: { form: [message] }, gone: 'draft', refresh });
    expect(message).not.toMatch(/PRODUCT|0\d\d/);
  });

  it('025 는 화면을 다시 읽고 입력을 남긴다, 050 은 서버 운영자 문구다', () => {
    expect(errorsOf(business(409, 'PRODUCT_DRAFT_025', 'conflict'))).toMatchObject({
      errors: { form: [APPLY_TO_PRODUCT_BUSY] },
      refresh: true,
      gone: null,
    });
    expect(errorsOf(business(400, 'PRODUCT_DRAFT_050', 'validation'))).toMatchObject({
      errors: { form: ['서버 문구'] },
      step: 'confirm',
    });
  });

  it('062 · confirmedFacts 검증은 검토 단계 확인 칸이다', () => {
    for (const cause of [
      business(400, 'PRODUCT_DRAFT_062', 'validation'),
      validation([{ code: 'PRODUCT_017', field: 'confirmedFacts[0]' }]),
    ]) {
      expect(errorsOf(cause)).toMatchObject({
        errors: { confirmed: [APPLY_FACTS_UNCONFIRMED] },
        step: 'review',
        refresh: true,
      });
    }
  });

  it('PRODUCT_017(대상 · 버전 모양)은 지금 값을 다시 읽게 하는 확정 실패다', () => {
    expect(errorsOf(validation([{ code: 'PRODUCT_017', field: 'version' }]))).toEqual({
      kind: 'errors',
      errors: { form: [APPLY_TO_PRODUCT_INVALID] },
      step: 'confirm',
      reload: true,
      refresh: false,
      gone: null,
      uncertain: false,
    });
  });

  it('경로의 초안 아이디 위반(PRODUCT_017 · 필드 draftId)은 초안 없음이다', () => {
    expect(errorsOf(validation([{ code: 'PRODUCT_017', field: 'draftId' }]))).toMatchObject({
      errors: { form: [APPLY_NOT_FOUND] },
      gone: 'draft',
      reload: false,
    });
  });

  it('오류가 섞인 400 — confirmedFacts · 017 와 함께 온 상품 문구 칸 오류도 검토 칸에 붙인다', () => {
    const facts = errorsOf(
      validation([
        { code: 'PRODUCT_017', field: 'confirmedFacts[0]' },
        { code: 'PRODUCT_074', field: 'name' },
      ]),
    );
    expect(facts).toMatchObject({
      errors: { confirmed: [APPLY_FACTS_UNCONFIRMED], name: [NAME_REQUIRED] },
      step: 'review',
    });
    const shape = errorsOf(
      validation([
        { code: 'PRODUCT_017', field: 'version' },
        { code: 'PRODUCT_077', field: 'summary' },
      ]),
    );
    expect(shape).toMatchObject({
      errors: { form: [APPLY_TO_PRODUCT_INVALID], summary: [SUMMARY_INVALID] },
      step: 'review',
      reload: true,
    });
    expect(applyToProductOutcome(shape).reviewErrors).toEqual({
      summary: [SUMMARY_INVALID],
      form: [APPLY_TO_PRODUCT_INVALID],
    });
  });

  it('상품 문구 검증은 기본 정보 수정과 같은 칸 문구로 검토 단계에 붙는다', () => {
    expect(errorsOf(validation([{ code: 'PRODUCT_074', field: 'name' }]))).toMatchObject({
      errors: { name: [NAME_REQUIRED] },
      step: 'review',
    });
    // 칸 없이 온 아는 검증 코드도 기본 정보 수정 문구다
    expect(errorsOf(business(400, 'PRODUCT_074', 'validation')).errors).toEqual({
      form: [NAME_REQUIRED],
    });
  });

  it.each([
    ['429', business(429, 'COMMON_429', 'rateLimited')],
    ['그 밖의 409', business(409, 'PRODUCT_999', 'conflict')],
    ['그 밖의 400', business(400, 'PRODUCT_100', 'validation')],
  ])('이 흐름이 모르는 4xx(%s)는 서버 문구 대신 일반 실패 문구다', (_, cause) => {
    const failure = errorsOf(cause);
    expect(failure).toMatchObject({
      errors: { form: [APPLY_TO_PRODUCT_FAILED] },
      step: 'confirm',
      uncertain: false,
    });
    expect(JSON.stringify(failure)).not.toContain('서버 문구');
  });

  it.each([
    ['연결 실패', new ApiError('network', null, null, '')],
    ['500', business(500, 'COMMON_500', 'server')],
    ['502', business(502, 'COMMON_502', 'unknownOutcome')],
    ['503', business(503, 'COMMON_503', 'unavailable')],
    ['504', business(504, 'COMMON_504', 'unknownOutcome')],
    ['봉투 아님', new Error('boom')],
  ])('%s 는 결과 모름 — 같은 내용으로 다시 적용하게 한다', (_, cause) => {
    expect(errorsOf(cause)).toMatchObject({
      errors: { form: [APPLY_TO_PRODUCT_UNKNOWN] },
      uncertain: true,
      gone: null,
    });
  });

  it('401 은 입력을 지키고 다시 로그인을 안내하고, 403 은 접근 상태다', () => {
    expect(errorsOf(business(401, 'AUTH_001', 'unauthorized')).errors.form).toEqual([
      SESSION_EXPIRED_ON_SAVE,
    ]);
    expect(applyToProductFailure(business(403, 'AUTH_003', 'forbidden'))).toEqual({
      kind: 'access',
      denied: 'forbidden',
    });
  });
});

describe('결과 처리', () => {
  it('충돌 → 확인 단계에 머물며 다시 읽기, 저장 값은 지키고 결과 모름이 아니다', () => {
    const outcome = applyToProductOutcome(errorsOf(business(409, 'PRODUCT_010', 'conflict')));
    expect(outcome).toEqual({
      step: 'confirm',
      reviewErrors: {},
      messages: [APPLY_TO_PRODUCT_CONFLICT],
      uncertain: false,
      gone: null,
      clearStorage: false,
      refresh: false,
      reload: true,
    });
  });

  it('gone 이면 보존한 입력을 지운다', () => {
    const product = applyToProductOutcome(errorsOf(business(404, 'PRODUCT_001', 'notFound')));
    expect(product).toMatchObject({ gone: 'product', clearStorage: true });
    const used = applyToProductOutcome(errorsOf(business(409, 'PRODUCT_DRAFT_061', 'conflict')));
    expect(used).toMatchObject({
      gone: 'draft',
      clearStorage: true,
      refresh: true,
    });
  });

  it('검토 칸 오류는 검토 단계로 돌아가 칸에 붙인다', () => {
    const outcome = applyToProductOutcome(
      errorsOf(business(400, 'PRODUCT_DRAFT_062', 'validation')),
    );
    expect(outcome.step).toBe('review');
    expect(outcome.reviewErrors).toEqual({ confirmed: [APPLY_FACTS_UNCONFIRMED] });
  });

  it('결과 모름은 확인 단계에 남는다', () => {
    expect(applyToProductOutcome(errorsOf(new Error('x')))).toMatchObject({
      step: 'confirm',
      uncertain: true,
      clearStorage: false,
    });
  });

  it('성공하면 보존한 입력을 먼저 지우고 그 상품 상세로 옮긴다(정리 저장이면 알림 표시)', () => {
    const order: string[] = [];
    const deps = { clear: () => order.push('clear'), replace: (href: string) => order.push(href) };
    afterAppliedToProduct({ product: adminProduct(), descriptionHtmlSanitized: true }, deps);
    expect(order).toEqual(['clear', '/products/4611686018427387904?sanitized=1']);
  });

  it('충돌 뒤 다시 읽기 실패 — 403 · 없음 · 그 밖', () => {
    expect(productReloadFailure(business(403, 'AUTH_003', 'forbidden'))).toBe('forbidden');
    expect(productReloadFailure(business(404, 'PRODUCT_001', 'notFound'))).toBe('gone');
    expect(productReloadFailure(new Error('x'))).toBe('failed');
  });
});

describe('입력 보존', () => {
  const memory = () => {
    const items = new Map<string, string>();
    return {
      items,
      getItem: (key: string) => items.get(key) ?? null,
      setItem: (key: string, value: string) => void items.set(key, value),
      removeItem: (key: string) => void items.delete(key),
    };
  };
  // 상품명 · 상세 설명만 바꿨다 — 요약은 손대지 않았다
  const edited = editText(stateWith({ step: 'confirm' }), target, {
    name: '고친 이름',
    descriptionHtml: '<p>x</p>',
  });

  it('새 상품 적용과 다른 키에 바꾼 칸만 담고, 같은 회차 · 같은 상품이면 그대로 돌려준다', () => {
    const storage = memory();
    saveApplyToProductState(storage, draft, target.productId, edited);
    expect(applyToProductStorageKey(draft.draftId)).toBe(
      `cf.productdraft.applyToProduct.${draft.draftId}`,
    );
    expect(applyToProductStorageKey(draft.draftId)).not.toBe(applyStorageKey(draft.draftId));
    expect(storage.items.has(applyStorageKey(draft.draftId))).toBe(false);
    expect(loadApplyToProductState(storage, draft, target.productId)).toEqual({
      step: 'confirm',
      edited: { name: '고친 이름', descriptionHtml: '<p>x</p>' },
      confirmed: ALL,
    });
    const raw = storage.items.get(applyToProductStorageKey(draft.draftId)) ?? '';
    expect(APPLY_TO_PRODUCT_STORAGE_VERSION).toBe(2);
    expect(JSON.parse(raw)).toEqual({
      v: 2,
      generationNo: draft.generationNo,
      productId: target.productId,
      step: 'confirm',
      edited: { name: '고친 이름', descriptionHtml: '<p>x</p>' },
      confirmed: ALL,
    });
    // 상품 값(손대지 않은 칸 · 기준값) · 버전은 담지 않는다
    expect(raw).not.toContain('테스트 저고리');
    expect(raw).not.toContain('가볍게 입는 저고리');
    expect(raw).not.toContain('baseline');
    expect(raw).not.toContain('"version"');
  });

  it('복원한 뒤 손대지 않은 칸은 지금 상품 값을 따른다 — 옛 값으로 되돌리지 않는다', () => {
    const storage = memory();
    saveApplyToProductState(storage, draft, target.productId, edited);
    const saved = loadApplyToProductState(storage, draft, target.productId);
    const v4: ApplyTarget = { ...target, version: 4, summary: '그사이 바뀐 요약' };
    const state = initialApplyToProductState(v4, saved);
    expect(textFormFor(v4, state)).toEqual({
      name: '고친 이름',
      summary: '그사이 바뀐 요약',
      descriptionHtml: '<p>x</p>',
    });
  });

  it('옛 모양(v1 · 세 칸 전부) · 모르는 칸 · 글자가 아닌 값은 버린다', () => {
    const storage = memory();
    const key = applyToProductStorageKey(draft.draftId);
    const shape = {
      generationNo: draft.generationNo,
      productId: target.productId,
      step: 'review',
      confirmed: [],
    };
    storage.setItem(
      key,
      JSON.stringify({ ...shape, v: 1, form: { name: 'a', summary: '', descriptionHtml: '' } }),
    );
    expect(loadApplyToProductState(storage, draft, target.productId)).toBeNull();
    storage.setItem(key, JSON.stringify({ ...shape, v: 2, edited: { price: '1' } }));
    expect(loadApplyToProductState(storage, draft, target.productId)).toBeNull();
    storage.setItem(key, JSON.stringify({ ...shape, v: 2, edited: { name: 3 } }));
    expect(loadApplyToProductState(storage, draft, target.productId)).toBeNull();
    storage.setItem(key, JSON.stringify({ ...shape, v: 2, edited: {} }));
    expect(loadApplyToProductState(storage, draft, target.productId)).toEqual({
      step: 'review',
      edited: {},
      confirmed: [],
    });
  });

  it('회차 · 고른 상품이 다르면 버린다', () => {
    const storage = memory();
    saveApplyToProductState(storage, draft, target.productId, edited);
    expect(loadApplyToProductState(storage, draft, '999')).toBeNull();
    const next = { ...draft, generationNo: 2 };
    expect(loadApplyToProductState(storage, next, target.productId)).toBeNull();
  });

  it('깨진 값 · 옛 버전은 버리고, 지금 초안에 없는 확인 코드는 뺀다', () => {
    const storage = memory();
    const key = applyToProductStorageKey(draft.draftId);
    storage.setItem(key, '{oops');
    expect(loadApplyToProductState(storage, draft, target.productId)).toBeNull();
    storage.setItem(key, JSON.stringify({ v: 0 }));
    expect(loadApplyToProductState(storage, draft, target.productId)).toBeNull();
    const stale = { ...edited, confirmed: ['ORIGIN', 'GONE'] };
    saveApplyToProductState(storage, draft, target.productId, stale);
    const restored = loadApplyToProductState(storage, draft, target.productId);
    expect(restored?.confirmed).toEqual(['ORIGIN']);
    clearApplyToProductState(storage, draft.draftId);
    expect(storage.items.has(key)).toBe(false);
  });

  it('저장소를 못 쓰면 조용히 넘어간다', () => {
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
    expect(() => saveApplyToProductState(broken, draft, target.productId, edited)).not.toThrow();
    expect(() => clearApplyToProductState(broken, draft.draftId)).not.toThrow();
    expect(loadApplyToProductState(broken, draft, target.productId)).toBeNull();
  });
});
