import { ApiError, moneyToDecimalString } from '@cf/api-client';
import { describe, expect, it, vi } from 'vitest';
import {
  CURRENCY_PRICES_RELOAD_CODES,
  CURRENCY_PRICES_VALIDATION,
  CURRENCY_REMOVE_BLOCK_TEXT,
  CURRENCY_ZERO_REQUIRED,
  currencyAmountFormat,
  currencyAmountTooLarge,
  currencyFieldKey,
  currencyFormsDirty,
  currencyFormsOf,
  currencyPanelBlock,
  currencyPricesLoadFailure,
  currencyPricesPatch,
  currencyRemoveBlock,
  currencySaveAllowed,
  currencySaveState,
  currencySkuRowsOf,
  currencyUnitLabel,
  isCurrencyPrices,
  loadCurrencyPrices,
  NO_SUPPORTED_SKU,
  parseCurrencyAmount,
  removeCurrencyPatch,
  type CurrencyForm,
} from './currency-prices';
import { LIST_PRICE_NOT_HIGHER, PRICE_REQUIRED } from './create';
import { CURRENCY_PRICE_ZERO_HINT, SKU_PRICE_HINTS, skuPriceHintsOf } from './options';
import { sectionFailure } from './section';
import { adminProduct, currencyPrices } from './test-fixtures';
import { UPDATE_CONFLICT } from './update';

const decimal = (amount: number, currency: string) => moneyToDecimalString({ amount, currency });

const product = adminProduct();
const rows = currencySkuRowsOf(product);
const formsOf = (prices = currencyPrices()) => currencyFormsOf(prices, rows);
const edit = (forms: CurrencyForm[], currency: string, patch: Partial<CurrencyForm>) =>
  forms.map((form) => (form.currency === currency ? { ...form, ...patch } : form));

describe('금액 글자 ↔ 최소 단위(#20 B2)', () => {
  it('최소 단위 정수를 칸 글자로 — `moneyToDecimalString`(글자로만 자릿수를 나눈다)', () => {
    expect(decimal(1237, 'USD')).toBe('12.37');
    expect(decimal(5, 'USD')).toBe('0.05');
    expect(decimal(0, 'USD')).toBe('0.00');
    expect(decimal(100_000_000, 'USD')).toBe('1000000.00');
    expect(decimal(3000, 'KRW')).toBe('3000');
    expect(decimal(0, 'KRW')).toBe('0');
  });

  it('달러 글자를 센트 정수로 — 부동소수 오차 없이(0.1 + 0.2 류) 읽는다', () => {
    expect(parseCurrencyAmount('12.37', 'USD')).toEqual({ ok: true, amount: 1237 });
    expect(parseCurrencyAmount('0.1', 'USD')).toEqual({ ok: true, amount: 10 });
    expect(parseCurrencyAmount('0.29', 'USD')).toEqual({ ok: true, amount: 29 });
    expect(parseCurrencyAmount('1.005', 'USD').ok).toBe(false);
    expect(parseCurrencyAmount('19.99', 'USD')).toEqual({ ok: true, amount: 1999 });
    expect(parseCurrencyAmount(' 1,000.50 ', 'USD')).toEqual({ ok: true, amount: 100050 });
    expect(parseCurrencyAmount('12', 'USD')).toEqual({ ok: true, amount: 1200 });
    // 0 은 실제 0, 빈 칸은 값 없음
    expect(parseCurrencyAmount('0', 'USD')).toEqual({ ok: true, amount: 0 });
    expect(parseCurrencyAmount('  ', 'USD')).toEqual({ ok: null });
  });

  it('칸 글자 ↔ 최소 단위는 왕복해도 같다', () => {
    for (const amount of [0, 1, 9, 10, 99, 101, 1237, 8950, 99_999_999, 100_000_000]) {
      expect(parseCurrencyAmount(decimal(amount, 'USD'), 'USD')).toEqual({
        ok: true,
        amount,
      });
      expect(parseCurrencyAmount(decimal(amount, 'KRW'), 'KRW')).toEqual({
        ok: true,
        amount,
      });
    }
  });

  it('소수 3자리 이상 · 음수 · 숫자 아님 · 상한 초과를 막는다', () => {
    expect(parseCurrencyAmount('12.345', 'USD')).toEqual({
      ok: false,
      message: currencyAmountFormat('USD'),
    });
    expect(parseCurrencyAmount('-1', 'USD')).toEqual({
      ok: false,
      message: currencyAmountFormat('USD'),
    });
    expect(parseCurrencyAmount('1e3', 'USD').ok).toBe(false);
    expect(parseCurrencyAmount('1000000.00', 'USD')).toEqual({ ok: true, amount: 100_000_000 });
    expect(parseCurrencyAmount('1000000.01', 'USD')).toEqual({
      ok: false,
      message: currencyAmountTooLarge('USD'),
    });
    expect(currencyAmountTooLarge('USD')).toContain('1,000,000.00');
  });

  it('0자리 통화(KRW)도 같은 규칙이다 — 소수는 막는다', () => {
    expect(parseCurrencyAmount('3,000', 'KRW')).toEqual({ ok: true, amount: 3000 });
    expect(parseCurrencyAmount('1.5', 'KRW')).toEqual({
      ok: false,
      message: currencyAmountFormat('KRW'),
    });
    expect(currencyAmountFormat('KRW')).toContain('정수');
    expect(currencyAmountTooLarge('KRW')).toContain('100,000,000');
    expect(currencyUnitLabel('KRW')).toBe('KRW, 정수');
    expect(currencyUnitLabel('USD')).toBe('USD, 소수 2자리까지');
  });
});

describe('폼(#20 B2)', () => {
  it('응답을 폼으로 — 편집 통화는 editableCurrencies 순서, 미등록 SKU 는 빈 칸', () => {
    const forms = formsOf();
    expect(forms).toEqual([
      {
        currency: 'USD',
        saved: true,
        open: true,
        salePrice: '89.50',
        listPrice: '99.00',
        skus: { '401': '0.00', '402': '' },
      },
    ]);
    // 가격이 없는 편집 통화는 닫힌 칸이다
    const unsaved = formsOf(
      currencyPrices({ editableCurrencies: ['JPY', 'USD'], currencyPrices: [] }),
    );
    expect(unsaved.map((form) => [form.currency, form.open, form.saved])).toEqual([
      ['JPY', false, false],
      ['USD', false, false],
    ]);
  });

  it('SKU 줄은 상세의 이름 · 판매 상태를 쓴다', () => {
    expect(rows.map(({ skuId, label, onSale }) => [skuId, label, onSale])).toEqual([
      ['401', '색상: 쪽빛 · 사이즈: M', true],
      ['402', '색상: 쪽빛 · 사이즈: L', false],
    ]);
  });

  it('글자가 바뀌면 고치는 중이다', () => {
    const forms = formsOf();
    expect(currencyFormsDirty(forms, formsOf())).toBe(false);
    expect(currencyFormsDirty(edit(forms, 'USD', { salePrice: '89.5' }), forms)).toBe(true);
  });
});

describe('PATCH 본문 — 바뀐 것만 싣는다(#20 B2)', () => {
  const build = (forms: CurrencyForm[], prices = currencyPrices()) =>
    currencyPricesPatch(forms, prices, rows, 3);

  it('바뀐 것이 없으면 본문이 없다 — 표기만 다르고 금액이 같아도 같다', () => {
    expect(build(formsOf())).toEqual({ ok: true, request: null });
    expect(build(edit(formsOf(), 'USD', { salePrice: '89.5', listPrice: '99' }))).toEqual({
      ok: true,
      request: null,
    });
  });

  it('판매가만 고치면 판매가 · 정가 쌍만 싣고 SKU 맵은 빼서 보존한다', () => {
    expect(build(edit(formsOf(), 'USD', { salePrice: '12.37' }))).toEqual({
      ok: true,
      request: { version: 3, currencyPrices: { USD: { salePrice: 1237, listPrice: 9900 } } },
    });
  });

  it('정가를 비우면 null 로 지운다', () => {
    expect(build(edit(formsOf(), 'USD', { listPrice: '' }))).toEqual({
      ok: true,
      request: { version: 3, currencyPrices: { USD: { salePrice: 8950, listPrice: null } } },
    });
  });

  it('SKU 하나만 고치면 그 SKU 만 싣는다 — 빈 칸은 null(이 통화로 팔지 않음), 0 은 실제 0', () => {
    const added = build(edit(formsOf(), 'USD', { skus: { '401': '0.00', '402': '3.50' } }));
    expect(added).toEqual({
      ok: true,
      request: {
        version: 3,
        currencyPrices: {
          USD: { salePrice: 8950, listPrice: 9900, skuAdditionalAmounts: { '402': 350 } },
        },
      },
    });
    const zero = build(edit(formsOf(), 'USD', { skus: { '401': '0', '402': '0' } }));
    expect(zero.ok && zero.request?.currencyPrices.USD?.skuAdditionalAmounts).toEqual({ '402': 0 });

    // 판매 종료 SKU 만 남기고 판매중 SKU 를 빼면 — 판매중 지원 SKU 가 없어 0 규칙은 따지지 않는다
    const removed = build(edit(formsOf(), 'USD', { skus: { '401': '', '402': '2' } }));
    expect(removed).toEqual({
      ok: true,
      request: {
        version: 3,
        currencyPrices: {
          USD: {
            salePrice: 8950,
            listPrice: 9900,
            skuAdditionalAmounts: { '401': null, '402': 200 },
          },
        },
      },
    });
  });

  it('새로 연 통화는 채운 SKU 만 싣는다(빈 칸은 키를 뺀다)', () => {
    const prices = currencyPrices({ editableCurrencies: ['USD'], currencyPrices: [] });
    const forms = edit(formsOf(prices), 'USD', {
      open: true,
      salePrice: '89.50',
      skus: { '401': '0', '402': '' },
    });
    expect(build(forms, prices)).toEqual({
      ok: true,
      request: {
        version: 3,
        currencyPrices: {
          USD: { salePrice: 8950, listPrice: null, skuAdditionalAmounts: { '401': 0 } },
        },
      },
    });
    // 열지 않은 통화는 싣지 않는다
    expect(build(formsOf(prices), prices)).toEqual({ ok: true, request: null });
  });

  it('바뀌지 않은 통화는 빼고 바뀐 통화만 싣는다', () => {
    const prices = currencyPrices({ editableCurrencies: ['JPY', 'USD'] });
    const forms = edit(formsOf(prices), 'JPY', {
      open: true,
      salePrice: '1,200',
      skus: { '401': '0', '402': '' },
    });
    const built = build(forms, prices);
    expect(built.ok && Object.keys(built.request?.currencyPrices ?? {})).toEqual(['JPY']);
    expect(built.ok && built.request?.currencyPrices.JPY).toEqual({
      salePrice: 1200,
      listPrice: null,
      skuAdditionalAmounts: { '401': 0 },
    });
  });

  it('"판매 안 함" 은 그 통화를 null 로 보낸다', () => {
    expect(removeCurrencyPatch('USD', 7)).toEqual({ version: 7, currencyPrices: { USD: null } });
  });

  it('형식 오류는 그 칸에 붙이고 보내지 않는다', () => {
    const built = build(
      edit(formsOf(), 'USD', { salePrice: '12.345', skus: { '401': '-1', '402': '' } }),
    );
    expect(built).toEqual({
      ok: false,
      errors: {
        [currencyFieldKey('USD', 'salePrice')]: [currencyAmountFormat('USD')],
        [currencyFieldKey('USD', 'sku.401')]: [currencyAmountFormat('USD')],
      },
    });
  });

  it('판매가 필수 · 정가 > 판매가를 미리 본다', () => {
    expect(build(edit(formsOf(), 'USD', { salePrice: '' }))).toEqual({
      ok: false,
      errors: { [currencyFieldKey('USD', 'salePrice')]: [PRICE_REQUIRED] },
    });
    expect(build(edit(formsOf(), 'USD', { listPrice: '89.50' }))).toEqual({
      ok: false,
      errors: { [currencyFieldKey('USD', 'listPrice')]: [LIST_PRICE_NOT_HIGHER] },
    });
  });

  it('그 통화로 파는 SKU 가 없으면 막는다(PRODUCT_PRICE_004 미리 보기)', () => {
    expect(build(edit(formsOf(), 'USD', { skus: { '401': '', '402': '' } }))).toEqual({
      ok: false,
      errors: { [currencyFieldKey('USD', 'skus')]: [NO_SUPPORTED_SKU] },
    });
  });

  it('판매중 지원 SKU 중 추가금 0 이 없으면 막는다(PRODUCT_PRICE_005 미리 보기)', () => {
    expect(build(edit(formsOf(), 'USD', { skus: { '401': '1', '402': '0' } }))).toEqual({
      ok: false,
      errors: { [currencyFieldKey('USD', 'skus')]: [CURRENCY_ZERO_REQUIRED] },
    });
  });

  it('표에 없는 SKU(그사이 바뀐 목록)에 저장된 등록은 남는 것으로 본다 — 표의 칸을 모두 비워도 막지 않는다', () => {
    const prices = currencyPrices();
    const usdPrice = prices.currencyPrices[0];
    if (!usdPrice) throw new Error('fixture');
    usdPrice.skus = [
      ...usdPrice.skus,
      { skuId: '499', registered: true, additionalPrice: { amount: 0, currency: 'USD' } },
    ];
    expect(build(edit(formsOf(prices), 'USD', { skus: { '401': '', '402': '' } }), prices)).toEqual(
      {
        ok: true,
        request: {
          version: 3,
          currencyPrices: {
            USD: { salePrice: 8950, listPrice: 9900, skuAdditionalAmounts: { '401': null } },
          },
        },
      },
    );
    // 표에 없는 SKU 라도 등록이 없으면 파는 SKU 가 없다
    const unregistered = currencyPrices();
    unregistered.currencyPrices[0]?.skus.push({
      skuId: '499',
      registered: false,
      additionalPrice: null,
    });
    expect(
      build(edit(formsOf(unregistered), 'USD', { skus: { '401': '', '402': '' } }), unregistered),
    ).toEqual({ ok: false, errors: { [currencyFieldKey('USD', 'skus')]: [NO_SUPPORTED_SKU] } });
  });

  it('바뀌지 않은 통화의 저장 상태는 따지지 않는다(읽기는 어긋난 데이터도 연다)', () => {
    const broken = currencyPrices();
    const usdPrice = broken.currencyPrices[0];
    if (!usdPrice) throw new Error('fixture');
    usdPrice.skus = usdPrice.skus.map((sku) => ({
      ...sku,
      registered: false,
      additionalPrice: null,
    }));
    expect(build(formsOf(broken), broken)).toEqual({ ok: true, request: null });
  });
});

describe('저장 · 판매 안 함을 막는 이유(#20 B2)', () => {
  const dirtyPreview = currencyPricesPatch(
    edit(formsOf(), 'USD', { salePrice: '12.37' }),
    currencyPrices(),
    rows,
    3,
  );

  it('상세 버전이 비었으면 다시 읽기 대신 버전 없음이 먼저다', () => {
    expect(currencyPanelBlock(null, 3)).toBe('versionMissing');
    expect(currencyPanelBlock(4, 3)).toBe('stale');
    expect(currencyPanelBlock(3, 3)).toBeNull();
  });

  it('고친 내용이 있어도 버전이 어긋나거나 비었으면 저장할 수 없다', () => {
    expect(dirtyPreview.ok && dirtyPreview.request).not.toBeNull();
    const allowed = (block: ReturnType<typeof currencyPanelBlock>, dirty = true) =>
      currencySaveAllowed(currencySaveState({ dirty, preview: dirtyPreview, block }));
    expect(allowed(null)).toBe(true);
    expect(allowed('stale')).toBe(false);
    expect(allowed('versionMissing')).toBe(false);
    expect(allowed(null, false)).toBe(false);
    // 표기만 달라 본문이 없으면 고치는 중이어도 저장할 것이 없다
    const same = currencyPricesPatch(
      edit(formsOf(), 'USD', { salePrice: '89.5' }),
      currencyPrices(),
      rows,
      3,
    );
    expect(
      currencySaveAllowed(currencySaveState({ dirty: true, preview: same, block: null })),
    ).toBe(false);
  });

  it('"판매 안 함" 을 막는 이유를 가른다 — 저장 중 · 버전 · 고친 내용 순', () => {
    expect(currencyRemoveBlock({ dirty: false, busy: false, block: null })).toBeNull();
    expect(currencyRemoveBlock({ dirty: true, busy: false, block: null })).toBe('dirty');
    expect(currencyRemoveBlock({ dirty: true, busy: true, block: 'stale' })).toBe('saving');
    expect(currencyRemoveBlock({ dirty: true, busy: false, block: 'stale' })).toBe('stale');
    expect(currencyRemoveBlock({ dirty: false, busy: false, block: 'versionMissing' })).toBe(
      'versionMissing',
    );
    expect(new Set(Object.values(CURRENCY_REMOVE_BLOCK_TEXT)).size).toBe(4);
  });
});

describe('조회 상태(#20 B2)', () => {
  const fetching = (result: unknown, fail = false) =>
    vi.fn(async () => {
      if (fail) throw result;
      return result;
    }) as unknown as <T>(path: string) => Promise<T>;

  it('409 PRODUCT_PRICE_001(기능 꺼짐)은 오류가 아니라 섹션 숨김이다', async () => {
    const off = new ApiError(
      'conflict',
      409,
      'PRODUCT_PRICE_001',
      '추가 통화 가격 편집이 꺼져 있습니다.',
    );
    expect(currencyPricesLoadFailure(off)).toEqual({ kind: 'disabled' });
    await expect(loadCurrencyPrices('1', fetching(off, true))).resolves.toEqual({
      kind: 'disabled',
    });
  });

  it('응답 경로와 모양을 확인한다', async () => {
    const fetcher = fetching(currencyPrices());
    await expect(loadCurrencyPrices('4611686018427387904', fetcher)).resolves.toEqual({
      kind: 'ok',
      prices: currencyPrices(),
    });
    expect(fetcher).toHaveBeenCalledWith(
      '/api/v1/admin/products/4611686018427387904/currency-prices',
    );
    await expect(loadCurrencyPrices('1', fetching({ version: 1 }))).resolves.toEqual({
      kind: 'failed',
    });
    expect(isCurrencyPrices(currencyPrices({ editableCurrencies: ['usd'] }))).toBe(false);
  });

  it('권한 · 없는 상품 · 그 밖의 실패', () => {
    expect(currencyPricesLoadFailure(new ApiError('forbidden', 403, 'SECURITY_005', null))).toEqual(
      { kind: 'denied', denied: 'forbidden' },
    );
    expect(currencyPricesLoadFailure(new ApiError('unauthorized', 401, null, null))).toEqual({
      kind: 'denied',
      denied: 'unauthorized',
    });
    expect(currencyPricesLoadFailure(new ApiError('notFound', 404, 'PRODUCT_001', null))).toEqual({
      kind: 'gone',
    });
    expect(currencyPricesLoadFailure(new ApiError('server', 500, 'COMMON_500', null))).toEqual({
      kind: 'failed',
    });
    // 다른 409 는 꺼짐이 아니다
    expect(currencyPricesLoadFailure(new ApiError('conflict', 409, 'PRODUCT_010', null))).toEqual({
      kind: 'failed',
    });
  });
});

describe('저장 실패(#20 B2)', () => {
  const options = {
    isField: () => false,
    validation: CURRENCY_PRICES_VALIDATION,
    reloadCodes: CURRENCY_PRICES_RELOAD_CODES,
  };

  it('409 PRODUCT_010(동시 변경)은 폼을 지키고 "최신 내용 불러오기" 를 낸다', () => {
    expect(
      sectionFailure(new ApiError('conflict', 409, 'PRODUCT_010', '버전 충돌'), options),
    ).toEqual({ kind: 'errors', errors: { form: [UPDATE_CONFLICT] }, reload: true });
  });

  it('SKU 소속 오류는 다시 읽기를 같이 내고, 지원 SKU 0개는 고칠 방법을 알린다', () => {
    expect(
      sectionFailure(new ApiError('server', 400, 'PRODUCT_PRICE_003', '소속 아님'), options),
    ).toEqual({
      kind: 'errors',
      errors: { form: [CURRENCY_PRICES_VALIDATION.PRODUCT_PRICE_003] },
      reload: true,
    });
    expect(
      sectionFailure(new ApiError('server', 400, 'PRODUCT_PRICE_004', 'null 로 보내'), options),
    ).toEqual({ kind: 'errors', errors: { form: [NO_SUPPORTED_SKU] }, reload: false });
  });

  it('가격 규칙(005)은 서버 문구 그대로다', () => {
    expect(
      sectionFailure(new ApiError('server', 400, 'PRODUCT_PRICE_005', '가격 규칙 위반'), options),
    ).toEqual({ kind: 'errors', errors: { form: ['가격 규칙 위반'] }, reload: false });
  });

  it('서버 칸 오류(Bean Validation 경로 `currencyPrices[USD].salePrice`)는 폼 전체 문구로 둔다', () => {
    const cause = new ApiError('validation', 400, 'COMMON_400', '입력값을 확인해 주세요.', [
      {
        code: 'PRODUCT_PRICE_102',
        field: 'currencyPrices[USD].salePrice',
        message: '판매가는 0~100000000 의 정수 필수입니다.',
      },
      {
        code: 'PRODUCT_PRICE_105',
        field: 'currencyPrices[USD].skuAdditionalAmounts[11]',
        message: 'SKU 추가금은 0~100000000 의 정수입니다.',
      },
    ]);
    expect(sectionFailure(cause, options)).toEqual({
      kind: 'errors',
      errors: {
        form: [
          CURRENCY_PRICES_VALIDATION.PRODUCT_PRICE_102,
          CURRENCY_PRICES_VALIDATION.PRODUCT_PRICE_105,
        ],
      },
      reload: false,
    });
    expect(CURRENCY_PRICES_VALIDATION.PRODUCT_PRICE_102).toBe(
      '판매가를 확인해 주세요. 0 이상, 최소 단위 1억 이하입니다.',
    );
  });

  it('SKU 저장 · 옵션 은퇴의 SKU_ADMIN_004 에는 추가 통화 가격 안내를 덧붙인다', () => {
    const message =
      'SKU 가격 설정이 올바르지 않습니다: 변경 후 통화별 가격규칙을 만족하지 않습니다';
    expect(
      sectionFailure(new ApiError('server', 400, 'SKU_ADMIN_004', message), {
        isField: () => false,
        hints: SKU_PRICE_HINTS,
      }),
    ).toEqual({
      kind: 'errors',
      errors: { form: [message, CURRENCY_PRICE_ZERO_HINT] },
      reload: false,
    });
    // 안내가 없으면 서버 문구만
    expect(
      sectionFailure(new ApiError('server', 400, 'SKU_ADMIN_004', message), {
        isField: () => false,
      }),
    ).toEqual({ kind: 'errors', errors: { form: [message] }, reload: false });
  });

  it('안내는 추가 통화 가격을 읽었고 저장된 추가 통화가 있을 때만 붙인다', () => {
    // 기능 꺼짐 · 아직 못 읽음
    expect(skuPriceHintsOf(null)).toBeUndefined();
    // 추가 통화가 없다 — 원인은 기준통화다
    expect(skuPriceHintsOf(currencyPrices({ currencyPrices: [] }))).toBeUndefined();
    expect(skuPriceHintsOf(currencyPrices())).toBe(SKU_PRICE_HINTS);
    // 옵션 은퇴가 기준통화로도 이미 깨진다고 본 경우
    expect(skuPriceHintsOf(currencyPrices(), true)).toBeUndefined();
  });
});
