// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { CATEGORIES_PATH, type CategoryTree } from '@/lib/category/types';
import {
  CREATE_PRODUCT_PATH,
  emptyProductForm,
  type ProductCreateForm as Form,
} from '@/lib/product/create';
import { ProductCreateForm, type ProductCreateFormProps } from './ProductCreateForm';

const { apiFetch, replace } = vi.hoisted(() => ({ apiFetch: vi.fn(), replace: vi.fn() }));
vi.mock('@cf/api-client', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@cf/api-client')>()),
  apiFetch,
}));
vi.mock('next/navigation', () => ({ useRouter: () => ({ replace }) }));

const categoryTree: CategoryTree = {
  categories: [
    {
      categoryId: '12',
      parentId: null,
      name: '카테고리',
      displayOrder: 0,
      visible: true,
      children: [],
    },
  ],
};
const validForm = (patch: Partial<Form> = {}): Form => ({
  ...emptyProductForm(),
  name: '테스트 상품',
  categoryId: '12',
  salePrice: '59000',
  ...patch,
});

let host: HTMLElement;
let root: Root;
const dialogMethods = ['showModal', 'close'] as const;
const originalDialogMethods = Object.getOwnPropertyDescriptors(HTMLDialogElement.prototype);

beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  host = document.createElement('div');
  document.body.append(host);
  root = createRoot(host);
  // jsdom 양쪽 메서드를 구현하기 전까지 native open 상태를 흉내 낸다.
  for (const method of dialogMethods) {
    Object.defineProperty(HTMLDialogElement.prototype, method, {
      configurable: true,
      value(this: HTMLDialogElement) {
        this.open = method === 'showModal';
      },
    });
  }
  replace.mockReset();
  apiFetch.mockReset().mockImplementation(async (path: string) => {
    if (path === CATEGORIES_PATH) return categoryTree;
    if (path === CREATE_PRODUCT_PATH) {
      return { product: { productId: '42' }, descriptionHtmlSanitized: false };
    }
    throw new Error('Unexpected API request');
  });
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

const render = (props: ProductCreateFormProps = {}) =>
  act(async () =>
    root.render(<ProductCreateForm initialForm={validForm()} confirmHidden {...props} />),
  );
const dialog = () => host.querySelector('dialog');
const submit = () => host.querySelector<HTMLButtonElement>('button[type="submit"]')!;
const clickSubmit = () => act(async () => submit().click());
const dialogButton = (label: string) =>
  [...dialog()!.querySelectorAll('button')].find((button) => button.textContent === label)!;
const writes = () => apiFetch.mock.calls.filter(([path]) => path === CREATE_PRODUCT_PATH);

describe('수동 등록 숨김 확인', () => {
  it.each(['취소', 'Escape'])(
    '%s로 닫으면 폼 값을 두고 제출 버튼에 초점을 돌린다',
    async (action) => {
      await render();
      await clickSubmit();

      expect(dialog()?.open).toBe(true);
      expect(document.activeElement).toBe(dialogButton('취소'));
      expect(writes()).toHaveLength(0);

      await act(async () => {
        if (action === '취소') dialogButton('취소').click();
        else dialog()!.dispatchEvent(new Event('cancel', { bubbles: true, cancelable: true }));
      });
      expect(dialog()).toBeNull();
      expect(document.activeElement).toBe(submit());
      expect(host.querySelector<HTMLInputElement>('input[value="테스트 상품"]')?.value).toBe(
        '테스트 상품',
      );
      expect(writes()).toHaveLength(0);
    },
  );

  it('유효한 숨김 등록을 확인할 때만 현재 본문을 한 번 전송하고 상세로 이동한다', async () => {
    await render();
    await clickSubmit();
    const confirm = dialogButton('숨김 상태로 등록');

    await act(async () => {
      confirm.click();
      confirm.click();
    });

    expect(dialog()).toBeNull();
    expect(writes()).toEqual([
      [
        CREATE_PRODUCT_PATH,
        { method: 'POST', json: expect.objectContaining({ name: '테스트 상품', visible: false }) },
      ],
    ]);
    expect(replace).toHaveBeenCalledExactlyOnceWith('/products/42');
  });

  it('확인한 등록의 결과가 불명확하면 기존 중복 제출 잠금을 유지한다', async () => {
    await render();
    await clickSubmit();
    apiFetch.mockRejectedValueOnce(new Error('response not received'));

    await act(async () => dialogButton('숨김 상태로 등록').click());

    expect(dialog()).toBeNull();
    expect(submit().disabled).toBe(true);
    expect(host.textContent).toContain('상품이 이미 등록됐을 수 있으니');
    await act(async () =>
      host
        .querySelector('form')!
        .dispatchEvent(new Event('submit', { bubbles: true, cancelable: true })),
    );
    expect(dialog()).toBeNull();
    expect(writes()).toHaveLength(1);
  });

  it('공개 등록은 확인창 없이 제출한다', async () => {
    await render({ initialForm: validForm({ visible: true }) });
    await clickSubmit();
    expect(dialog()).toBeNull();
    expect(writes()).toEqual([
      [CREATE_PRODUCT_PATH, { method: 'POST', json: expect.objectContaining({ visible: true }) }],
    ]);
  });

  it('검증 실패는 수동 숨김 확인으로 넘어오지 않는다', async () => {
    await render({ initialForm: validForm({ name: '' }) });
    await clickSubmit();
    expect(dialog()).toBeNull();
    expect(writes()).toHaveLength(0);
  });

  it('AI 초안 적용으로는 검증된 본문을 넘기고 쓰거나 확인창을 열지 않는다', async () => {
    const onValid = vi.fn();
    await render({ confirmHidden: false, onValid });
    await clickSubmit();
    expect(onValid).toHaveBeenCalledExactlyOnceWith(expect.objectContaining({ visible: false }));
    expect(dialog()).toBeNull();
    expect(writes()).toHaveLength(0);
  });
});
