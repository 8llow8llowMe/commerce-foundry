import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import {
  CURRENCY_REMOVE_BLOCK_TEXT,
  CURRENCY_STALE_READ_ONLY,
  type CurrencyPrices,
} from '@/lib/product/currency-prices';
import { adminProduct, currencyPrices } from '@/lib/product/test-fixtures';
import { UPDATE_CONFLICT, VERSION_MISSING } from '@/lib/product/update';
import {
  CURRENCY_PANEL_TITLE,
  CURRENCY_READ_ONLY,
  CurrencyPricesView,
  type CurrencyPanelProps,
} from './CurrencyPricesPanel';
import { ProductOptionsEditor } from './ProductOptionsEditor';

vi.mock('next/navigation', () => ({ useRouter: () => ({ replace: vi.fn(), refresh: vi.fn() }) }));

const props = (overrides: Partial<CurrencyPanelProps> = {}): CurrencyPanelProps => ({
  product: adminProduct(),
  locked: false,
  onDirty: () => {},
  onReloaded: () => {},
  canManage: true,
  seed: null,
  onLoaded: () => {},
  onSaved: () => {},
  ...overrides,
});

const ok = (prices: CurrencyPrices = currencyPrices()) => ({ kind: 'ok' as const, prices });
const render = (
  load: Parameters<typeof CurrencyPricesView>[0]['load'],
  overrides: Partial<CurrencyPanelProps> = {},
  known = false,
) =>
  renderToStaticMarkup(
    <CurrencyPricesView {...props(overrides)} load={load} known={known} onRetry={() => {}} />,
  );

const submit = /<button(?=[^>]*type="submit")[^>]*>저장<\/button>/;
const submitDisabled = /<button(?=[^>]*type="submit")(?=[^>]*disabled="")[^>]*>저장<\/button>/;

describe('추가 통화 가격(#20 B2)', () => {
  it('기능이 꺼져 있으면(409 PRODUCT_PRICE_001) 섹션을 그리지 않는다', () => {
    expect(render({ kind: 'disabled' })).toBe('');
    // 켜져 있는지 모르는 첫 읽기 중에도 자리를 만들지 않는다
    expect(render({ kind: 'loading' })).toBe('');
    expect(render({ kind: 'loading' }, {}, true)).toContain('불러오는 중');
  });

  it('편집 통화가 없으면 그리지 않는다', () => {
    expect(render(ok(currencyPrices({ editableCurrencies: [], currencyPrices: [] })))).toBe('');
  });

  it('읽기 실패는 다시 불러오기를 둔다', () => {
    const html = render({ kind: 'failed' });
    expect(html).toContain(CURRENCY_PANEL_TITLE);
    expect(html).toContain('다시 불러오기');
  });

  it('저장된 통화의 판매가 · 정가 · SKU 추가금을 표시 단위로 채운다 — 미등록 SKU 는 빈 칸', () => {
    const html = render(ok());
    expect(html).toContain('판매가 (USD, 소수 2자리까지)');
    expect(html).toContain('value="89.50"');
    expect(html).toContain('value="99.00"');
    expect(html).toMatch(/aria-label="색상: 쪽빛 · 사이즈: M USD 추가금"[^>]*value="0.00"/);
    expect(html).toMatch(/aria-label="색상: 쪽빛 · 사이즈: L USD 추가금"[^>]*value=""/);
    expect(html).toContain('판매 종료');
    expect(html).toContain('기준통화(KRW)');
    expect(html).toMatch(submitDisabled);
    expect(html).toContain('USD 판매 안 함');
    // 아이디 원문은 보이지 않는다(#305)
    expect(html).not.toContain('>401<');
  });

  it('가격이 없는 편집 통화는 등록 버튼만 둔다(통화는 응답이 정한다)', () => {
    const html = render(ok(currencyPrices({ editableCurrencies: ['JPY', 'USD'] })));
    expect(html).toContain('JPY 가격 등록');
    expect(html).toContain('가격이 없어 JPY 로 팔지 않습니다.');
  });

  it('상품 쓰기 권한이 없으면 읽기 전용 — 칸을 잠그고 저장 · 판매 안 함 · 등록을 두지 않는다', () => {
    const html = render(ok(currencyPrices({ editableCurrencies: ['JPY', 'USD'] })), {
      canManage: false,
    });
    expect(html).toContain(CURRENCY_READ_ONLY);
    expect(html).toMatch(/<fieldset[^>]*disabled=""/);
    expect(html).not.toMatch(submit);
    expect(html).not.toContain('판매 안 함');
    expect(html).not.toContain('JPY 가격 등록');
    // 값은 보인다
    expect(html).toContain('value="89.50"');
  });

  it('역할을 모르면(null) 막지 않는다 — 서버 403 에 맡긴다', () => {
    const html = render(ok(), { canManage: null });
    expect(html).not.toContain(CURRENCY_READ_ONLY);
    expect(html).toMatch(submit);
  });

  // 고친 뒤에도 저장이 막히는지는 `CurrencyPricesPanel.interaction.test.tsx` · `currencySaveState` 시험이 본다
  it('상세와 통화 가격의 버전이 다르면 최신 내용 불러오기를 칸 묶음 밖에 낸다', () => {
    const html = render(ok(currencyPrices({ version: 4 })));
    expect(html).toContain(UPDATE_CONFLICT);
    // 잠긴 fieldset 밖이라 누를 수 있다
    const [beforeFieldset] = html.split('<fieldset');
    expect(beforeFieldset).toContain('최신 내용 불러오기');
    expect(html).toContain(CURRENCY_REMOVE_BLOCK_TEXT.stale);
    expect(html).toMatch(/aria-describedby="[^"]+"[^>]*>USD 판매 안 함/);
  });

  it('읽기 전용이면 버전 안내에서 저장 이야기를 빼고 다시 불러오기는 그대로 둔다', () => {
    const html = render(ok(currencyPrices({ version: 4 })), { canManage: false });
    expect(html).not.toContain(UPDATE_CONFLICT);
    expect(html).toContain(CURRENCY_STALE_READ_ONLY);
    const [beforeFieldset] = html.split('<fieldset');
    expect(beforeFieldset).toMatch(/<button type="button"[^>]*>최신 내용 불러오기<\/button>/);
  });

  it('상세 버전이 비었으면(이관 · 시드) 다시 불러오기 대신 버전 없음을 알린다', () => {
    const html = render(ok(), { product: adminProduct({ version: null }) });
    expect(html).toContain(VERSION_MISSING);
    expect(html).not.toContain('최신 내용 불러오기');
    expect(html).toContain(CURRENCY_REMOVE_BLOCK_TEXT.versionMissing);
  });

  it('옵션 · SKU 화면은 처음 읽기 전에는 추가 통화 가격 자리를 만들지 않는다', () => {
    const html = renderToStaticMarkup(
      <ProductOptionsEditor product={adminProduct()} canManageCatalog={false} />,
    );
    expect(html).not.toContain(CURRENCY_PANEL_TITLE);
    expect(html).toContain('SKU 2개');
  });
});
