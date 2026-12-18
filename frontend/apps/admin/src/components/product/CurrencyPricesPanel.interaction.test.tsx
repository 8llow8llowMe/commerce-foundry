// @vitest-environment jsdom
import { ApiError, type ApiFetchInit } from '@cf/api-client';
import { act, type ComponentProps } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { AdminProductDetail } from '@/lib/product/detail';
import { CURRENCY_PRICE_ZERO_HINT } from '@/lib/product/options';
import { adminProduct, currencyPrices } from '@/lib/product/test-fixtures';
import { CURRENCY_PANEL_TITLE, CURRENCY_SAVED } from './CurrencyPricesPanel';
import { ProductOptionsEditor } from './ProductOptionsEditor';

const { apiFetch } = vi.hoisted(() => ({ apiFetch: vi.fn() }));
vi.mock('@cf/api-client', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@cf/api-client')>()),
  apiFetch,
}));
vi.mock('next/link', () => ({
  default: ({ children, ...props }: ComponentProps<'a'>) => <a {...props}>{children}</a>,
}));
vi.mock('next/navigation', () => ({ useRouter: () => ({ replace: vi.fn(), refresh: vi.fn() }) }));

const PRODUCT = '/api/v1/admin/products/4611686018427387904';
const CURRENCY_PATH = `${PRODUCT}/currency-prices`;
const SKU_ADMIN_004 = new ApiError(
  'server',
  400,
  'SKU_ADMIN_004',
  'SKU 가격 설정이 올바르지 않습니다: 변경 후 통화별 가격규칙을 만족하지 않습니다',
);
const FLAG_OFF = new ApiError(
  'conflict',
  409,
  'PRODUCT_PRICE_001',
  '추가 통화 가격 편집이 꺼져 있습니다.',
);

type Handler = (init: ApiFetchInit | undefined) => unknown;
/** `METHOD path` → 응답(함수가 던지면 실패) */
function route(handlers: Record<string, Handler>) {
  apiFetch.mockImplementation(async (path: string, init?: ApiFetchInit) => {
    const handler = handlers[`${init?.method ?? 'GET'} ${path}`];
    if (!handler) throw new Error(`Unexpected API request ${init?.method ?? 'GET'} ${path}`);
    return handler(init);
  });
}
const callsOf = (method: string, path: string) =>
  (apiFetch.mock.calls as [string, ApiFetchInit | undefined][]).filter(
    ([called, init]) => called === path && (init?.method ?? 'GET') === method,
  );

let host: HTMLElement;
let root: Root;
const dialogMethods = ['showModal', 'close'] as const;
const originalDialogMethods = Object.getOwnPropertyDescriptors(HTMLDialogElement.prototype);

beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  vi.stubGlobal('requestAnimationFrame', (callback: FrameRequestCallback) => {
    callback(0);
    return 0;
  });
  host = document.createElement('div');
  document.body.append(host);
  root = createRoot(host);
  for (const method of dialogMethods) {
    Object.defineProperty(HTMLDialogElement.prototype, method, {
      configurable: true,
      value(this: HTMLDialogElement) {
        this.open = method === 'showModal';
      },
    });
  }
  apiFetch.mockReset();
});

afterEach(async () => {
  await act(async () => root.unmount());
  host.remove();
  for (const method of dialogMethods) {
    const original = originalDialogMethods[method];
    if (original) Object.defineProperty(HTMLDialogElement.prototype, method, original);
    else Reflect.deleteProperty(HTMLDialogElement.prototype, method);
  }
  vi.unstubAllGlobals();
});

const flush = async () => {
  for (let i = 0; i < 3; i += 1) await act(async () => {});
};
const render = async (product: AdminProductDetail = adminProduct()) => {
  await act(async () =>
    root.render(<ProductOptionsEditor product={product} canManageCatalog={true} />),
  );
  await flush();
};
const formTitled = (title: string) => {
  const form = [...host.querySelectorAll('form')].find(
    (item) => item.querySelector('h2')?.textContent === title,
  );
  if (!form) throw new Error(`form ${title} not found`);
  return form;
};
const inputLabelled = (scope: ParentNode, label: string): HTMLInputElement => {
  const byAria = scope.querySelector<HTMLInputElement>(`input[aria-label="${label}"]`);
  if (byAria) return byAria;
  const labelElement = [...scope.querySelectorAll('label')].find(
    (item) => item.textContent === label,
  );
  const input = labelElement && document.getElementById(labelElement.htmlFor);
  if (!(input instanceof HTMLInputElement)) throw new Error(`input ${label} not found`);
  return input;
};
const type = async (input: HTMLInputElement, value: string) => {
  await act(async () => {
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(input, value);
    input.dispatchEvent(new Event('input', { bubbles: true }));
  });
};
const click = async (element: Element | null | undefined) => {
  if (!(element instanceof HTMLElement)) throw new Error('nothing to click');
  await act(async () => element.click());
  await flush();
};
const buttonNamed = (scope: ParentNode, name: string) =>
  [...scope.querySelectorAll('button')].find((button) => button.textContent === name);
const submitOf = (form: HTMLFormElement) =>
  form.querySelector<HTMLButtonElement>('button[type="submit"]');

describe('추가 통화 가격 — 저장과 버전 공유(#20 B2)', () => {
  it('바뀐 판매가만 상세 버전과 함께 PATCH 하고, 응답 버전을 다음 SKU 저장이 쓴다', async () => {
    const saved = currencyPrices({ version: 4 });
    route({
      [`GET ${CURRENCY_PATH}`]: () => currencyPrices(),
      [`PATCH ${CURRENCY_PATH}`]: () => saved,
      [`PUT ${PRODUCT}/skus`]: () => adminProduct({ version: 5 }),
    });
    await render();

    const currency = formTitled(CURRENCY_PANEL_TITLE);
    await type(inputLabelled(currency, '판매가 (USD, 소수 2자리까지)'), '12.37');
    await click(submitOf(currency));

    expect(callsOf('PATCH', CURRENCY_PATH)).toEqual([
      [
        CURRENCY_PATH,
        {
          method: 'PATCH',
          json: { version: 3, currencyPrices: { USD: { salePrice: 1237, listPrice: 9900 } } },
        },
      ],
    ]);
    expect(host.querySelector('p[role="status"]')?.textContent).toBe(CURRENCY_SAVED);
    // 저장 응답과 버전이 같아 다시 읽지 않는다
    expect(callsOf('GET', CURRENCY_PATH)).toHaveLength(1);

    const skus = formTitled('SKU 2개');
    await type(inputLabelled(skus, '색상: 쪽빛 · 사이즈: M 무게'), '500');
    await click(submitOf(skus));

    const [put] = callsOf('PUT', `${PRODUCT}/skus`);
    expect((put?.[1] as ApiFetchInit & { json: { version: number } }).json.version).toBe(4);
    // SKU 저장으로 버전이 5 가 되어 통화 가격을 다시 읽는다
    expect(callsOf('GET', CURRENCY_PATH)).toHaveLength(2);
  });

  it('"판매 안 함" — 확인 대화상자는 취소에 먼저 포커스를 두고, 확인하면 그 통화를 null 로 보낸다', async () => {
    route({
      [`GET ${CURRENCY_PATH}`]: () => currencyPrices(),
      [`PATCH ${CURRENCY_PATH}`]: () => currencyPrices({ version: 4, currencyPrices: [] }),
    });
    await render();

    await click(buttonNamed(formTitled(CURRENCY_PANEL_TITLE), 'USD 판매 안 함'));
    const dialog = host.querySelector('dialog');
    expect(dialog?.open).toBe(true);
    expect(document.activeElement?.textContent).toBe('취소');
    expect(callsOf('PATCH', CURRENCY_PATH)).toHaveLength(0);

    await click(dialog && buttonNamed(dialog, 'USD 판매 안 함'));
    expect(callsOf('PATCH', CURRENCY_PATH)).toEqual([
      [CURRENCY_PATH, { method: 'PATCH', json: { version: 3, currencyPrices: { USD: null } } }],
    ]);
    expect(host.querySelector('p[role="status"]')?.textContent).toContain('USD 가격을 지웠습니다');
  });

  it('상세와 통화 가격 버전이 다르면 고쳐도 저장 버튼이 막혀 있다', async () => {
    route({ [`GET ${CURRENCY_PATH}`]: () => currencyPrices({ version: 9 }) });
    await render();

    const currency = formTitled(CURRENCY_PANEL_TITLE);
    await type(inputLabelled(currency, '판매가 (USD, 소수 2자리까지)'), '12.37');
    expect(currency.textContent).not.toContain('바뀐 내용이 없습니다.');
    expect(submitOf(currency)?.disabled).toBe(true);
  });
});

describe('SKU_ADMIN_004 의 추가 통화 가격 안내(#20 B2)', () => {
  const summaryOf = (title: string) =>
    formTitled(title).querySelector('[role="alert"]')?.textContent ?? '';
  const saveSkus = async () => {
    const skus = formTitled('SKU 2개');
    await type(inputLabelled(skus, '색상: 쪽빛 · 사이즈: M 무게'), '500');
    await click(submitOf(skus));
  };

  it('SKU 저장 — 저장된 추가 통화가 있으면 안내를 붙인다', async () => {
    route({
      [`GET ${CURRENCY_PATH}`]: () => currencyPrices(),
      [`PUT ${PRODUCT}/skus`]: () => {
        throw SKU_ADMIN_004;
      },
    });
    await render();
    await saveSkus();
    expect(summaryOf('SKU 2개')).toContain(SKU_ADMIN_004.message);
    expect(summaryOf('SKU 2개')).toContain(CURRENCY_PRICE_ZERO_HINT);
  });

  it('SKU 저장 — 기능이 꺼져 섹션이 없거나 추가 통화가 없으면 붙이지 않는다', async () => {
    route({
      [`GET ${CURRENCY_PATH}`]: () => {
        throw FLAG_OFF;
      },
      [`PUT ${PRODUCT}/skus`]: () => {
        throw SKU_ADMIN_004;
      },
    });
    await render();
    expect(host.textContent).not.toContain(CURRENCY_PANEL_TITLE);
    await saveSkus();
    expect(summaryOf('SKU 2개')).toContain(SKU_ADMIN_004.message);
    expect(summaryOf('SKU 2개')).not.toContain(CURRENCY_PRICE_ZERO_HINT);

    await act(async () => root.unmount());
    root = createRoot(host);
    route({
      [`GET ${CURRENCY_PATH}`]: () => currencyPrices({ currencyPrices: [] }),
      [`PUT ${PRODUCT}/skus`]: () => {
        throw SKU_ADMIN_004;
      },
    });
    await render();
    await saveSkus();
    expect(summaryOf('SKU 2개')).not.toContain(CURRENCY_PRICE_ZERO_HINT);
  });

  const retire = async (value: string) => {
    const form = formTitled('옵션 은퇴');
    const checkbox = [...form.querySelectorAll('label')]
      .find((label) => label.textContent === value)
      ?.querySelector('input');
    await click(checkbox);
    await click(
      [...formTitled('옵션 은퇴').querySelectorAll('label')]
        .find((label) => label.textContent === '되돌릴 수 없음을 확인했습니다')
        ?.querySelector('input'),
    );
    await click(submitOf(formTitled('옵션 은퇴')));
  };

  it('옵션 은퇴 — 기준통화로는 맞으면 안내를 붙인다', async () => {
    route({
      [`GET ${CURRENCY_PATH}`]: () => currencyPrices(),
      [`POST ${PRODUCT}/option-retirements`]: () => {
        throw SKU_ADMIN_004;
      },
    });
    await render();
    // M 을 은퇴하면 남는 판매중 SKU 가 없어 기준통화 규칙은 깨지지 않는다
    await retire('M');
    expect(callsOf('POST', `${PRODUCT}/option-retirements`)).toHaveLength(1);
    expect(summaryOf('옵션 은퇴')).toContain(CURRENCY_PRICE_ZERO_HINT);
  });

  it('옵션 은퇴 — 기준통화로도 깨진다고 미리 본 경우에는 붙이지 않는다', async () => {
    const base = adminProduct();
    const [, sizes] = base.optionGroups;
    if (!sizes) throw new Error('fixture');
    const product = adminProduct({
      optionGroups: [
        {
          ...sizes,
          values: [
            { optionValueId: '311', name: 'M', nameEn: null, displayOrder: 0, retiredAt: null },
            { optionValueId: '313', name: 'S', nameEn: null, displayOrder: 1, retiredAt: null },
          ],
        },
      ],
      skus: [
        {
          skuId: '401',
          optionValueIds: ['311'],
          additionalPrice: { amount: 0, currency: 'KRW' },
          saleStatus: { code: 'ON_SALE', name: '판매중', description: '' },
          weightGrams: null,
          hsCode: null,
        },
        {
          skuId: '403',
          optionValueIds: ['313'],
          additionalPrice: { amount: 5000, currency: 'KRW' },
          saleStatus: { code: 'ON_SALE', name: '판매중', description: '' },
          weightGrams: null,
          hsCode: null,
        },
      ],
    });
    route({
      [`GET ${CURRENCY_PATH}`]: () => currencyPrices(),
      [`POST ${PRODUCT}/option-retirements`]: () => {
        throw SKU_ADMIN_004;
      },
    });
    await render(product);
    // M 을 은퇴하면 남는 판매중 SKU(S)의 추가금이 0 이 아니다
    await retire('M');
    expect(formTitled('옵션 은퇴').textContent).toContain('저장되지 않습니다');
    expect(summaryOf('옵션 은퇴')).toContain(SKU_ADMIN_004.message);
    expect(summaryOf('옵션 은퇴')).not.toContain(CURRENCY_PRICE_ZERO_HINT);
  });
});
