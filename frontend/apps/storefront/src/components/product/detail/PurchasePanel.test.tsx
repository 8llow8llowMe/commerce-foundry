import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import type { DeliveryNote } from '@/lib/catalog/delivery-note';
import type { ProductSku, SaleStatusCode } from '@/lib/catalog/types';
import { LocaleProvider } from '@/components/i18n/LocaleProvider';
import { en } from '@/lib/i18n/dictionaries/en';
import { PurchasePanel, type PurchaseProduct } from './PurchasePanel';

vi.mock('next/navigation', () => ({ useRouter: () => ({ replace: vi.fn(), refresh: vi.fn() }) }));

const krw = (amount: number) => ({ amount, currency: 'KRW' as const });
const status = (code: SaleStatusCode, name: string = code) => ({ code, name, description: '' });
const sku = (
  skuId: string,
  ids: string[],
  add: number,
  code: SaleStatusCode = 'ON_SALE',
): ProductSku => ({
  skuId,
  optionValueIds: ids,
  additionalPrice: krw(add),
  salePrice: krw(129000 + add),
  saleStatus: status(code),
});

const product = (overrides: Partial<PurchaseProduct> = {}): PurchaseProduct => ({
  productId: '1',
  name: '윤금 드레스',
  summary: null,
  thumbnail: null,
  salePrice: krw(129000),
  listPrice: krw(159000),
  discountRate: 18,
  saleStatus: status('ON_SALE', '판매중'),
  maxQuantityPerOrder: 3,
  optionGroups: [
    {
      optionGroupId: 'size',
      name: '사이즈',
      displayOrder: 0,
      values: [
        { optionValueId: 's', name: 'S', displayOrder: 0 },
        { optionValueId: 'm', name: 'M', displayOrder: 1 },
        { optionValueId: 'l', name: 'L', displayOrder: 2 },
      ],
    },
  ],
  skus: [sku('s', ['s'], 0), sku('m', ['m'], 0, 'SOLD_OUT'), sku('l', ['l'], 10000)],
  customOrder: null,
  preorder: null,
  ...overrides,
});

const render = (overrides?: Partial<PurchaseProduct>, delivery?: DeliveryNote | null) =>
  renderToStaticMarkup(<PurchasePanel product={product(overrides)} delivery={delivery} />);

/** 화면 아래 고정 바의 마크업 (뒤따르는 바텀시트는 뺀다) */
const bar = (html: string) =>
  html.match(/<div[^>]*class="fixed inset-x-0 bottom-0[\s\S]*?(?=<dialog)/)?.[0] ?? '';
/** 모바일 구매 바텀시트의 마크업 */
const sheet = (html: string) => html.match(/<dialog[\s\S]*<\/dialog>/)?.[0] ?? '';
/** 라디오 묶음(name) */
const radioNames = (markup: string) =>
  new Set(
    [...markup.matchAll(/<input[^>]*type="radio"[^>]*>/g)].map(
      (m) => /name="([^"]+)"/.exec(m[0])?.[1],
    ),
  );

/** 옵션 라디오 하나의 input 태그 */
const radio = (html: string, value: string) =>
  html.match(new RegExp(`<input[^>]*value="${value}"[^>]*>`))?.[0] ?? '';

describe('PurchasePanel (첫 렌더)', () => {
  it('옵션을 고르기 전에는 상품 최저가 · 정가 · 할인율에 ~ 를 붙인다', () => {
    const html = render();
    expect(html).toContain('18%');
    expect(html).toContain('129,000원<span aria-hidden="true">~</span>');
    expect(html).toMatch(/<del[^>]*>.*159,000원<\/del>/);
  });

  it('품절 SKU 만 있는 값은 막고 스크린리더에 품절을 알린다', () => {
    const html = render();
    expect(radio(html, 's')).not.toContain('disabled');
    expect(radio(html, 'm')).toContain('disabled');
    expect(html).toContain('(품절)');
  });

  it('옵션을 고르라고 안내하고 장바구니 버튼은 아직 비활성이다', () => {
    const html = render();
    expect(html).toContain('옵션을 선택해 주세요.');
    expect(html).toMatch(/<button[^>]*disabled=""[^>]*>장바구니 담기<\/button>/);
    expect(html).toContain('한 번에 최대 3개까지 주문할 수 있습니다.');
  });

  it('판매 종료 상품은 서버 상태 문구를 안내한다', () => {
    expect(render({ saleStatus: status('STOP_SELLING', '판매 종료') })).toContain('>판매 종료</p>');
  });

  it('옵션 없는 상품은 옵션 줄 없이 하나뿐인 SKU 로 바로 정해져 담을 수 있다', () => {
    const html = render({ optionGroups: [], skus: [sku('only', [], 0)] });
    expect(html).not.toContain('type="radio"');
    expect(html).not.toContain('~');
    expect(html).toContain('선택한 옵션을 담을 수 있습니다.');
    expect(html).toMatch(/<button(?![^>]*disabled="")[^>]*>장바구니 담기<\/button>/);
  });

  it('조회 전용일 때 판매 중인 SKU도 담을 수 없고 모바일 구매 진입을 막는다', () => {
    const html = renderToStaticMarkup(
      <PurchasePanel
        product={product({
          optionGroups: [],
          skus: [{ ...sku('only', [], 0), soldInCurrency: true }],
        })}
        browseOnly
      />,
    );
    expect(html).toContain('129,000원');
    expect(html).toMatch(/<button[^>]*disabled=""[^>]*>장바구니 담기<\/button>/);
    expect(html).toMatch(/<button[^>]*disabled=""[^>]*>구매하기<\/button>/);
    expect(sheet(html)).toMatch(/^<dialog[^>]* inert=""[^>]*>/);
    expect(sheet(html)).not.toMatch(/^<dialog[^>]* open=/);
  });

  it('맞춤 제작이면 제작 기간 · 안내 · 입력 항목(단위 · 필수 · 도움말)을 그린다', () => {
    const html = render({
      customOrder: {
        notice: '주문 후 제작합니다.',
        leadTimeDays: 14,
        fields: [
          {
            fieldKey: 'waist',
            label: '허리 둘레',
            inputType: 'NUMBER',
            unit: 'cm',
            required: true,
            min: 50,
            max: 120,
            step: 0.5,
            helpText: '배꼽 위치에서 잽니다.',
          },
        ],
      },
    });
    expect(html).toContain('제작 기간 약 14일');
    expect(html).toContain('주문 후 제작합니다.');
    const input = html.match(/<input[^>]*name="waist"[^>]*>/)?.[0] ?? '';
    for (const attr of ['type="number"', 'required=""', 'min="50"', 'max="120"', 'step="0.5"']) {
      expect(input).toContain(attr);
    }
    expect(html).toContain('(cm)');
    expect(html).toContain('배꼽 위치에서 잽니다.');
  });

  it('맞춤 제작 필수 칸이 비어 있으면 SKU 가 정해져도 담기를 막고 안내한다', () => {
    const html = render({
      optionGroups: [],
      skus: [sku('only', [], 0)],
      customOrder: {
        notice: null,
        leadTimeDays: null,
        fields: [
          {
            fieldKey: 'waist',
            label: '허리 둘레',
            inputType: 'NUMBER',
            unit: 'cm',
            required: true,
            min: null,
            max: null,
            step: null,
            helpText: null,
          },
        ],
      },
    });
    expect(html).toContain('맞춤 제작 필수 항목을 입력해 주세요.');
    expect(html).toMatch(/<button[^>]*disabled=""[^>]*>장바구니 담기<\/button>/);
  });
});

describe('PurchasePanel 배송 안내', () => {
  const delivery: DeliveryNote = {
    preorder: null,
    lines: ['배송비 3,000원', '50,000원 이상 구매 시 무료배송'],
  };
  const preorder: DeliveryNote = { ...delivery, preorder: '프리오더 · 11월 20일부터 순차 발송' };

  it('가격 바로 아래(옵션 위)에 안내 줄을 모두 보이고, 하단 바에는 첫 줄만 보인다', () => {
    const html = render({}, delivery);
    const line = html.indexOf('<li>배송비 3,000원</li>');
    expect(line).toBeGreaterThan(html.indexOf('129,000원'));
    expect(line).toBeLessThan(html.indexOf('type="radio"'));
    expect(html).toContain('<li>50,000원 이상 구매 시 무료배송</li>');
    const bottom = bar(html);
    expect(bottom).toContain('>배송비 3,000원</span>');
    expect(bottom).not.toContain('무료배송');
  });

  it('일반 상품은 배경 톤 블록(bg-accent) 없이 배송비 줄만 보인다', () => {
    const html = render({}, delivery);
    expect(html).not.toContain('bg-accent');
    expect(html).not.toContain('프리오더');
  });

  it('프리오더면 가격 바로 아래에 발송 예정을 배경 톤으로 구분해 보이고, 배송비 줄은 그대로 둔다', () => {
    const html = render({ preorder: { expectedShipDate: '2026-11-20' } }, preorder);
    const panel = html.slice(0, html.indexOf('fixed inset-x-0'));
    const note = panel.indexOf(
      '<p class="mt-1 bg-accent px-4 py-3 text-sm text-accent-fg">프리오더 · 11월 20일부터 순차 발송</p>',
    );
    expect(note).toBeGreaterThan(panel.indexOf('129,000원'));
    expect(note).toBeLessThan(panel.indexOf('<li>배송비 3,000원</li>'));
    expect(panel.indexOf('<li>배송비 3,000원</li>')).toBeLessThan(panel.indexOf('type="radio"'));
  });

  it('프리오더면 하단 바 한 줄은 배송비 대신 발송 예정이고, 바텀시트에도 보인다', () => {
    const html = render({ preorder: { expectedShipDate: null } }, preorder);
    const bottom = bar(html);
    expect(bottom).toContain('>프리오더 · 11월 20일부터 순차 발송</span>');
    expect(bottom).not.toContain('배송비 3,000원');
    expect(sheet(html)).toContain(
      '<p class="mt-4 bg-accent px-4 py-3 text-sm text-accent-fg">프리오더 · 11월 20일부터 순차 발송</p>',
    );
  });

  it('일반 상품은 바텀시트에 발송 예정 블록이 없다', () => {
    expect(sheet(render({}, delivery))).not.toContain('bg-accent');
  });

  it('배송비 정책이 없어도 프리오더 안내는 보인다', () => {
    const html = render({}, { preorder: '프리오더 · 발송일 추후 안내', lines: [] });
    expect(html).toContain('프리오더 · 발송일 추후 안내');
    expect(html).not.toContain('<ul class="flex flex-col gap-1 text-sm text-muted-fg">');
  });

  it('안내가 없으면 줄을 그리지 않는다', () => {
    const html = render();
    expect(html).not.toContain('<li>');
    expect(bar(html)).not.toContain('block truncate text-xs');
  });
});

describe('PurchasePanel 하단 바 옵션 요약', () => {
  it('고르기 전에는 그룹 이름과 지금 살 수 있는 값을 한 줄로 보인다(품절 M 은 뺀다)', () => {
    const bottom = bar(render());
    expect(bottom).toContain('<span class="text-muted-fg">사이즈</span> S · L</span>');
    expect(bottom).toContain('<span class="sr-only"> 옵션 선택</span>');
  });

  it('옵션 없는 상품 · 판매중이 아닌 상품은 요약 줄이 없다', () => {
    expect(bar(render({ optionGroups: [], skus: [sku('only', [], 0)] }))).not.toContain(
      '옵션 선택',
    );
    expect(bar(render({ saleStatus: status('SOLD_OUT', '품절') }))).not.toContain('옵션 선택');
  });
});

describe('PurchasePanel 모바일 하단 구매 바', () => {
  it('PC 에서는 숨기고, 표시가 · 구매하기 버튼을 둔다', () => {
    const html = bar(render());
    expect(html).toContain('lg:hidden');
    expect(html).toContain('129,000원<span aria-hidden="true">~</span>');
    expect(html).toMatch(/<button[^>]*>구매하기<\/button>/);
  });

  it('판매중이 아니면 버튼에 서버 상태 문구를 쓴다', () => {
    const html = bar(render({ saleStatus: status('SOLD_OUT', '품절') }));
    expect(html).toMatch(/<button[^>]*>품절<\/button>/);
  });
});

describe('PurchasePanel 모바일 구매 바텀시트', () => {
  it('닫힌 채로 옵션 · 수량 · 담기를 패널과 따로 그린다(라디오 묶음 · 안내 id 가 겹치지 않는다)', () => {
    const html = render();
    const body = sheet(html);
    expect(body).not.toContain(' open=""');
    // 여백은 안쪽 wrapper 에 — dialog 자신을 누른 것만 배경 클릭으로 닫는다
    const dialogTag = body.match(/<dialog[^>]*>/)?.[0] ?? '';
    expect(dialogTag).toMatch(/class="[^"]*\bp-0\b/);
    expect(dialogTag).not.toMatch(/\sp[xytb]-/);
    expect(dialogTag).toContain('overscroll-contain');
    expect(body).toContain('lg:hidden');
    expect(body).toContain('aria-label="옵션 선택 닫기"');
    expect(body).toContain('윤금 드레스');
    expect(body).toContain('사이즈');
    expect(body).toContain('aria-label="수량 늘리기"');
    expect(body).toMatch(/<button[^>]*>장바구니 담기<\/button>/);

    const panelNames = radioNames(html.replace(body, ''));
    const sheetNames = radioNames(body);
    expect(sheetNames.size).toBe(1);
    for (const name of sheetNames) expect(panelNames.has(name)).toBe(false);

    const describedBy = [...html.matchAll(/aria-describedby="([^"]+)"/g)].map((m) => m[1]);
    expect(describedBy).toHaveLength(2);
    expect(new Set(describedBy).size).toBe(2);
  });
});

describe('PurchasePanel (영문 스토어)', () => {
  it('문구 · 수량 안내 · 금액을 영문 스토어 표기로 보인다', () => {
    const html = renderToStaticMarkup(
      <LocaleProvider locale="en" prefix="/en" dict={en}>
        <PurchasePanel product={product()} />
      </LocaleProvider>,
    ).replaceAll('<!-- -->', '');
    expect(html).toContain('₩129,000');
    expect(html).toContain('Please select your options.');
    expect(html).toContain('You can order up to 3 per order.');
    expect(html).toContain('aria-label="Increase quantity"');
    expect(html).toContain('Add to bag');
    expect(html).not.toMatch(/장바구니|수량|옵션을/);
  });
});

describe('PurchasePanel 그 통화로 팔지 않는 SKU (#20 C3-1)', () => {
  const usd = (amount: number) => ({ amount, currency: 'USD' as const });
  const notSold = (skuId: string, ids: string[], code: SaleStatusCode = 'ON_SALE'): ProductSku => ({
    skuId,
    optionValueIds: ids,
    additionalPrice: null,
    salePrice: null,
    saleStatus: status(code),
    soldInCurrency: false,
  });
  const usdSku = (skuId: string, ids: string[], add: number): ProductSku => ({
    skuId,
    optionValueIds: ids,
    additionalPrice: usd(add),
    salePrice: usd(9900 + add),
    saleStatus: status('ON_SALE'),
    soldInCurrency: true,
  });
  const usdProduct = (skus: ProductSku[], overrides: Partial<PurchaseProduct> = {}) =>
    render({ salePrice: usd(9900), listPrice: null, discountRate: null, skus, ...overrides });

  it('모든 SKU 를 파는 명시 통화 응답(soldInCurrency=true)은 필드가 없는 지금 응답과 마크업이 같다', () => {
    const today = render();
    const explicit = render({
      skus: product().skus.map((item) => ({ ...item, soldInCurrency: true })),
    });
    expect(explicit).toBe(today);
    expect(today).not.toContain('이 통화로 판매하지 않음');
    expect(today).not.toContain('일부 옵션은 선택한 통화로 판매하지 않습니다.');
  });

  it('미지원 SKU 만 있는 값은 막고 품절과 다른 문구를 붙이며, 옵션 아래(패널 · 시트)에 안내한다', () => {
    const html = usdProduct([
      usdSku('s', ['s'], 0),
      notSold('m', ['m']),
      notSold('l', ['l'], 'SOLD_OUT'),
    ]);
    expect(radio(html, 's')).not.toContain('disabled');
    expect(radio(html, 'm')).toContain('disabled');
    expect(radio(html, 'l')).toContain('disabled');
    expect(html).toContain('M<span class="sr-only"> (이 통화로 판매하지 않음)</span>');
    expect(html).toContain('L<span class="sr-only"> (이 통화로 판매하지 않음)</span>');
    expect(html).not.toContain('(품절)');
    expect(html).toContain('$99.00');
    expect(html).not.toContain('~');
    expect(html.match(/일부 옵션은 선택한 통화로 판매하지 않습니다\./g)).toHaveLength(2);
    expect(sheet(html)).toContain('일부 옵션은 선택한 통화로 판매하지 않습니다.');
    // 하단 바 요약에는 살 수 있는 값만
    expect(bar(html)).toContain('<span class="text-muted-fg">사이즈</span> S</span>');
  });

  it('정해진 SKU 가 미지원이면 던지지 않고 담기를 막으며 추가금 줄을 그리지 않는다', () => {
    const html = usdProduct([notSold('only', [])], { optionGroups: [] });
    expect(html).toContain('선택한 옵션은 이 통화로 판매하지 않습니다.');
    expect(html).not.toContain('판매하지 않음 입니다');
    expect(html).toMatch(/<button[^>]*disabled=""[^>]*>장바구니 담기<\/button>/);
    expect(html).not.toContain('옵션 추가금');
    expect(html).toContain('$99.00');
  });

  it('미지원 SKU 가 판매 종료뿐이면 그 값은 선택 불가로 보이고 옵션 아래 안내는 없다', () => {
    const html = usdProduct([
      usdSku('s', ['s'], 0),
      usdSku('m', ['m'], 0),
      notSold('l', ['l'], 'STOP_SELLING'),
    ]);
    expect(radio(html, 'l')).toContain('disabled');
    expect(html).toContain('L<span class="sr-only"> (선택 불가)</span>');
    expect(html).not.toContain('이 통화로 판매하지 않음');
    expect(html).not.toContain('일부 옵션은 선택한 통화로 판매하지 않습니다.');
  });

  it('상품이 판매중이 아니면 미지원 SKU 가 있어도 옵션 아래 안내를 보이지 않는다', () => {
    const html = usdProduct([usdSku('s', ['s'], 0), notSold('m', ['m'])], {
      saleStatus: status('SOLD_OUT', '품절'),
    });
    expect(html).not.toContain('일부 옵션은 선택한 통화로 판매하지 않습니다.');
    expect(html).toContain('품절');
  });

  it('영문 스토어는 정해진 미지원 SKU 를 전용 문구로 알린다', () => {
    const html = renderToStaticMarkup(
      <LocaleProvider locale="en" prefix="/en" dict={en}>
        <PurchasePanel
          product={product({
            salePrice: usd(9900),
            listPrice: null,
            discountRate: null,
            optionGroups: [],
            skus: [notSold('only', [])],
          })}
        />
      </LocaleProvider>,
    );
    expect(html).toContain('The selected option isn’t sold in this currency.');
  });

  it('파는 SKU 의 추가금은 지금처럼 보인다 — 통화 미지정 · 명시 통화 모두', () => {
    expect(render({ optionGroups: [], skus: [sku('only', [], 10000)] })).toContain(
      '옵션 추가금 +10,000원',
    );
    const html = usdProduct([usdSku('only', [], 500)], { optionGroups: [] });
    expect(html).toContain('옵션 추가금 +$5.00');
    expect(html).toMatch(/<button(?![^>]*disabled="")[^>]*>장바구니 담기<\/button>/);
  });
});
