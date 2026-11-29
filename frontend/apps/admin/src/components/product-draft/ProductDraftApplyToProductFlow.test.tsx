// @vitest-environment jsdom
// AI 초안 기존 상품 적용 흐름(#360 PR2)의 상호작용 — 성공 · 409 뒤 다시 읽기 · refresh 와 다시 읽기의 버전 우선 · 결과 모름 잠금 ·
// 저장한 입력 복원/버림 · 다시 읽기 실패가 실제 렌더에서 맞물리는지 본다. 서버 호출(`apiFetch`) · 라우터 · 링크는 mock 한다(선례 `analytics-wiring.test.tsx`).
import { ApiError } from '@cf/api-client';
import { act, type ReactNode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { FORBIDDEN_TITLE } from '@/lib/api-errors';
import { toApplyDraft } from '@/lib/product-draft/apply';
import { applyToProductStorageKey } from '@/lib/product-draft/apply-storage';
import {
  CHANGED_ELSEWHERE,
  toApplyTarget,
  type ApplyTarget,
} from '@/lib/product-draft/apply-to-product';
import {
  APPLY_TO_PRODUCT_GONE,
  APPLY_TO_PRODUCT_RELOAD_FAILED,
  APPLY_TO_PRODUCT_RELOADED,
  APPLY_TO_PRODUCT_UNKNOWN,
} from '@/lib/product-draft/errors';
import { readyDraftFixture } from '@/lib/product-draft/test-fixtures';
import type { AdminProductDetail } from '@/lib/product/detail';
import { adminProduct } from '@/lib/product/test-fixtures';
import { VERSION_MISSING } from '@/lib/product/update';
import { ProductDraftApplyToProductFlow } from './ProductDraftApplyToProductFlow';

const router = vi.hoisted(() => ({ replace: vi.fn(), refresh: vi.fn(), push: vi.fn() }));
vi.mock('next/navigation', () => ({ useRouter: () => router }));
vi.mock('next/link', () => ({
  default: ({ href, children, ...rest }: { href: string; children: ReactNode }) => (
    <a href={href} {...rest}>
      {children}
    </a>
  ),
}));
const api = vi.hoisted(() => ({ apiFetch: vi.fn() }));
vi.mock('@cf/api-client', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@cf/api-client')>()),
  ...api,
}));

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const draft = toApplyDraft(readyDraftFixture());
const product = (overrides: Partial<AdminProductDetail> = {}) => adminProduct(overrides);
const targetOf = (overrides: Partial<AdminProductDetail> = {}) =>
  toApplyTarget(product(overrides)) as ApplyTarget;
const v3 = targetOf();
const KEY = applyToProductStorageKey(draft.draftId);
const APPLY_PATH = `/api/v1/admin/product-drafts/${draft.draftId}/apply-to-product`;

let container: HTMLDivElement;
let root: Root;

const render = (target: ApplyTarget = v3) =>
  act(async () =>
    root.render(
      <ProductDraftApplyToProductFlow draft={draft} categoryName={null} target={target} />,
    ),
  );
const flush = () => act(async () => new Promise((done) => setTimeout(done, 0)));
const text = () => container.textContent ?? '';
const buttonNamed = (name: string) =>
  [...container.querySelectorAll('button')].find((button) => button.textContent === name);
const click = async (element: Element | undefined) => {
  if (!element) throw new Error('누를 대상이 없다');
  await act(async () => {
    element.dispatchEvent(new MouseEvent('click', { bubbles: true }));
  });
};
/** 라벨 글자로 시작하는 칸 */
const field = (label: string) => {
  const found = [...container.querySelectorAll('label')].find((item) =>
    item.textContent?.startsWith(label),
  );
  const control = found ? document.getElementById(found.htmlFor) : null;
  if (!(control instanceof HTMLInputElement || control instanceof HTMLTextAreaElement)) {
    throw new Error(`${label} 칸이 없다`);
  }
  return control;
};
const type = (control: HTMLInputElement | HTMLTextAreaElement, value: string) =>
  act(async () => {
    const proto =
      control instanceof HTMLTextAreaElement
        ? HTMLTextAreaElement.prototype
        : HTMLInputElement.prototype;
    Object.getOwnPropertyDescriptor(proto, 'value')?.set?.call(control, value);
    control.dispatchEvent(new Event('input', { bubbles: true }));
  });
const confirmAll = async () => {
  for (const box of [...container.querySelectorAll<HTMLInputElement>('input[type="checkbox"]')]) {
    if (!box.checked) await click(box);
  }
};
const toConfirm = async () => {
  await confirmAll();
  await click(buttonNamed('다음: 확인'));
};
const pickLink = () =>
  [...container.querySelectorAll('a')].find((link) => link.textContent === '다른 상품 고르기');
const statusText = () => container.querySelector('[role="status"]')?.textContent ?? '';
const alertText = () => container.querySelector('[role="alert"]')?.textContent ?? '';
/** 확인 단계 비교의 한 칸 글자 */
const rowText = (label: string) =>
  [...container.querySelectorAll('li')].find((item) =>
    item.querySelector('p.font-medium')?.textContent?.startsWith(label),
  )?.textContent ?? '';
const lastBody = () => {
  const call = api.apiFetch.mock.calls.findLast(([path]) => path === APPLY_PATH);
  return (call?.[1] as { json: Record<string, unknown> } | undefined)?.json;
};
const conflict = () => new ApiError('conflict', 409, 'PRODUCT_010', '서버 문구');
const appliedResponse = () => ({
  product: product({ version: 4 }),
  descriptionHtmlSanitized: false,
});

beforeEach(() => {
  window.sessionStorage.clear();
  api.apiFetch.mockReset();
  router.replace.mockReset();
  router.refresh.mockReset();
  container = document.createElement('div');
  document.body.appendChild(container);
  root = createRoot(container);
});

afterEach(() => {
  act(() => root.unmount());
  container.remove();
});

describe('적용 성공', () => {
  it('바꾼 입력을 저장했다가 성공하면 지우고 그 상품 상세로 replace 한다', async () => {
    await render();
    await type(field('상품명'), '새 이름');
    expect(window.sessionStorage.getItem(KEY)).toContain('새 이름');
    await toConfirm();
    api.apiFetch.mockResolvedValueOnce(appliedResponse());
    await click(buttonNamed('이 상품에 적용'));
    await flush();
    expect(api.apiFetch).toHaveBeenCalledWith(APPLY_PATH, {
      method: 'POST',
      json: {
        productId: v3.productId,
        version: 3,
        name: '새 이름',
        summary: '가볍게 입는 저고리',
        descriptionHtml: '<p>소재 <strong>면</strong></p>',
        confirmedFacts: ['MATERIALS', 'ORIGIN'],
      },
    });
    expect(window.sessionStorage.getItem(KEY)).toBeNull();
    expect(router.replace).toHaveBeenCalledWith(`/products/${v3.productId}`);
  });

  it('값이 있는 칸의 "제안 쓰기" 는 확인을 묻고 칸을 바로 바꾸지 않는다', async () => {
    await render();
    await click(buttonNamed('제안 쓰기'));
    expect(text()).toContain('바꿀까요?');
    expect(field('상품명').value).toBe('테스트 저고리');
    await click(buttonNamed('바꾸기'));
    expect(field('상품명').value).toBe('AI 제안 저고리');
  });
});

describe('409 → 다시 읽기', () => {
  it('버전을 새로 고치고 손대지 않은 칸은 새 상품 값, 바꾼 칸은 운영자 값이다', async () => {
    await render();
    await type(field('상세 설명'), '<p>내 설명</p>');
    await toConfirm();
    api.apiFetch
      .mockRejectedValueOnce(conflict())
      .mockResolvedValueOnce(product({ version: 4, summary: '다른 사람이 고친 요약' }));
    await click(buttonNamed('이 상품에 적용'));
    await flush();
    expect(api.apiFetch).toHaveBeenLastCalledWith(`/api/v1/admin/products/${v3.productId}`);
    // 다시 읽기 성공은 실패가 아니라 안내다
    expect(statusText()).toContain(APPLY_TO_PRODUCT_RELOADED);
    expect(container.querySelector('[role="alert"]')).toBeNull();
    expect(rowText('요약')).toContain('그대로');
    expect(rowText('요약')).toContain('다른 사람이 고친 요약');
    expect(rowText('상세 설명')).toContain('<p>내 설명</p>');

    api.apiFetch.mockResolvedValueOnce(appliedResponse());
    await click(buttonNamed('이 상품에 적용'));
    await flush();
    expect(lastBody()).toMatchObject({
      version: 4,
      summary: '다른 사람이 고친 요약',
      descriptionHtml: '<p>내 설명</p>',
    });
  });

  it('바꾼 칸이 상품 쪽에서도 바뀌었으면 비교 행에 알리고, 단계를 옮기면 안내를 거둔다', async () => {
    await render();
    await type(field('요약'), '내 요약');
    await toConfirm();
    api.apiFetch
      .mockRejectedValueOnce(conflict())
      .mockResolvedValueOnce(product({ version: 4, summary: '다른 사람이 고친 요약' }));
    await click(buttonNamed('이 상품에 적용'));
    await flush();
    expect(rowText('요약')).toContain(CHANGED_ELSEWHERE);
    expect(rowText('요약')).toContain('내 요약');
    expect(rowText('상품명')).not.toContain(CHANGED_ELSEWHERE);

    await click(buttonNamed('이전'));
    expect(field('요약').value).toBe('내 요약');
    await click(buttonNamed('다음: 확인'));
    expect(text()).not.toContain(APPLY_TO_PRODUCT_RELOADED);
  });
});

describe('다시 읽은 대상과 서버가 다시 그린 대상', () => {
  it('더 새 버전을 쓴다 — 다시 읽은 v4 뒤 서버가 v5 를 그리면 v5, 옛 v3 를 다시 그리면 v4', async () => {
    await render();
    await toConfirm();
    api.apiFetch
      .mockRejectedValueOnce(conflict())
      .mockResolvedValueOnce(product({ version: 4, name: '네 번째 이름' }));
    await click(buttonNamed('이 상품에 적용'));
    await flush();
    expect(text()).toContain('적용할 상품: 네 번째 이름');

    await render(v3);
    expect(text()).toContain('적용할 상품: 네 번째 이름');

    await render(targetOf({ version: 5, name: '다섯 번째 이름' }));
    expect(text()).toContain('적용할 상품: 다섯 번째 이름');
    api.apiFetch.mockResolvedValueOnce(appliedResponse());
    await click(buttonNamed('이 상품에 적용'));
    await flush();
    expect(lastBody()).toMatchObject({ version: 5, name: '다섯 번째 이름' });
  });
});

describe('결과 모름', () => {
  it('"이전" · "다른 상품 고르기" 를 잠그고, 본문이 바뀌면(새 버전) 풀린다', async () => {
    await render();
    await toConfirm();
    expect(pickLink()).toBeDefined();
    api.apiFetch.mockRejectedValueOnce(new ApiError('network', null, null, ''));
    await click(buttonNamed('이 상품에 적용'));
    await flush();
    expect(alertText()).toContain(APPLY_TO_PRODUCT_UNKNOWN);
    expect(buttonNamed('이전')?.disabled).toBe(true);
    expect(buttonNamed('같은 내용으로 다시 적용')?.disabled).toBe(false);
    expect(pickLink()).toBeUndefined();

    await render(targetOf({ version: 4 }));
    expect(buttonNamed('이전')?.disabled).toBe(false);
    expect(buttonNamed('이 상품에 적용')).toBeDefined();
    expect(pickLink()).toBeDefined();
  });
});

describe('저장한 입력', () => {
  const stored = (patch: Record<string, unknown> = {}) =>
    JSON.stringify({
      v: 2,
      generationNo: draft.generationNo,
      productId: v3.productId,
      step: 'review',
      edited: { name: '저장한 이름' },
      confirmed: [],
      ...patch,
    });

  it('같은 회차 · 같은 상품이면 바꾼 칸만 이어 받고 나머지는 지금 상품 값이다', async () => {
    window.sessionStorage.setItem(KEY, stored());
    await render(targetOf({ summary: '지금 요약' }));
    expect(field('상품명').value).toBe('저장한 이름');
    expect(field('요약').value).toBe('지금 요약');
    expect(window.sessionStorage.getItem(KEY)).not.toBeNull();
  });

  it.each([
    ['다른 회차', { generationNo: draft.generationNo + 1 }],
    ['다른 상품', { productId: '999' }],
    ['옛 모양', { v: 1 }],
  ])('%s 의 저장값은 쓰지 않고 지운다', async (_, patch) => {
    window.sessionStorage.setItem(KEY, stored(patch));
    await render();
    expect(field('상품명').value).toBe('테스트 저고리');
    expect(window.sessionStorage.getItem(KEY)).toBeNull();
  });
});

describe('다시 읽기 실패', () => {
  const conflictThen = async (reload: () => Promise<unknown>) => {
    await render();
    await type(field('상품명'), '새 이름');
    await toConfirm();
    api.apiFetch.mockRejectedValueOnce(conflict()).mockImplementationOnce(reload);
    await click(buttonNamed('이 상품에 적용'));
    await flush();
  };

  it('403 이면 접근 안내다', async () => {
    await conflictThen(() => Promise.reject(new ApiError('forbidden', 403, 'AUTH_003', '')));
    expect(text()).toContain(FORBIDDEN_TITLE);
  });

  it('없음이면 다른 상품 고르기 · 보존 입력 삭제', async () => {
    await conflictThen(() => Promise.reject(new ApiError('notFound', 404, 'PRODUCT_001', '')));
    expect(alertText()).toContain(APPLY_TO_PRODUCT_GONE);
    expect(pickLink()).toBeDefined();
    expect(buttonNamed('이 상품에 적용')).toBeUndefined();
    expect(window.sessionStorage.getItem(KEY)).toBeNull();
  });

  it('버전이 없는 상품이면 404 와 같이 보존 입력을 지운다', async () => {
    await conflictThen(() => Promise.resolve(product({ version: null })));
    expect(alertText()).toContain(VERSION_MISSING);
    expect(pickLink()).toBeDefined();
    expect(window.sessionStorage.getItem(KEY)).toBeNull();
  });

  it('그 밖이면 "다시 불러오기" 이고 그동안 적용을 막는다 — 다시 불러오면 풀린다', async () => {
    await conflictThen(() => Promise.reject(new ApiError('network', null, null, '')));
    expect(alertText()).toContain(APPLY_TO_PRODUCT_RELOAD_FAILED);
    expect(buttonNamed('이 상품에 적용')?.disabled).toBe(true);
    expect(window.sessionStorage.getItem(KEY)).not.toBeNull();
    api.apiFetch.mockResolvedValueOnce(product({ version: 4 }));
    await click(buttonNamed('다시 불러오기'));
    await flush();
    expect(statusText()).toContain(APPLY_TO_PRODUCT_RELOADED);
    expect(buttonNamed('이 상품에 적용')?.disabled).toBe(false);
  });
});
