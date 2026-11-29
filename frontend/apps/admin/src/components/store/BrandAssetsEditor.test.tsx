// @vitest-environment jsdom
// 브랜드 이미지 편집기(#601)의 상호작용 — 되돌리기 409 뒤 입력 유지 · 게시 결과 모름 뒤 다시 읽어 성공 판정 · 연타 한 번 · 확인 상자 포커스가
// 실제 렌더에서 맞물리는지 본다. 서버 호출(`apiFetch`) · 라우터 · 링크는 mock 한다(선례 `ProductDraftApplyToProductFlow.test.tsx`).
import { ApiError } from '@cf/api-client';
import { act, type ReactNode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { RESTORE_NOT_APPLIED } from '@/lib/brand-assets/errors';
import type { BrandAssets, BrandAssetsDetail, BrandPublication } from '@/lib/brand-assets/types';
import { BrandAssetsEditor } from './BrandAssetsEditor';

vi.mock('next/navigation', () => ({ useRouter: () => ({ replace: vi.fn() }) }));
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

const ID_A = '11111111-1111-4111-8111-111111111111';
const ID_B = '22222222-2222-4222-8222-222222222222';
const assets = (id: string, altText: string): BrandAssets => ({
  logo: { assetId: id, altText, previewUrl: `/api/v1/admin/store/brand-assets/uploads/LOGO/${id}` },
  darkLogo: null,
  icon: null,
});
const NOW = assets(ID_A, '로고');
const OLD = assets(ID_B, '옛 로고');
const publication = (version: string, value: BrandAssets): BrandPublication => ({
  version,
  actorMemberId: '1',
  createdAt: '2026-11-01T00:00:00Z',
  restoredFromVersion: null,
  assets: value,
});

let container: HTMLDivElement;
let root: Root;

/** 경로 · 메서드별 응답. 쓰기는 매번 `write` 를 부른다 */
function serve(
  detail: () => BrandAssetsDetail,
  rows: BrandPublication[],
  write: () => Promise<unknown>,
) {
  api.apiFetch.mockImplementation((path: string, init?: { method?: string }) => {
    if (init?.method === 'POST' || init?.method === 'PUT') return write();
    if (path.startsWith('/api/v1/admin/store/brand-assets/publications'))
      return Promise.resolve({
        contents: rows,
        page: 0,
        size: 10,
        totalElements: rows.length,
        totalPages: 1,
      });
    return Promise.resolve(detail());
  });
}
const writes = () =>
  api.apiFetch.mock.calls.filter(([, init]) => init?.method === 'POST' || init?.method === 'PUT');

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
const typeInto = async (input: HTMLInputElement, value: string) => {
  await act(async () => {
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(input, value);
    input.dispatchEvent(new Event('input', { bubbles: true }));
  });
};
const logoAlt = () => {
  const input = container.querySelector<HTMLInputElement>('[data-slot="logo"] input:not([type])');
  if (!input) throw new Error('대체 텍스트 칸이 없다');
  return input;
};

beforeEach(() => {
  api.apiFetch.mockReset();
  container = document.createElement('div');
  document.body.append(container);
  root = createRoot(container);
});

afterEach(() => {
  act(() => root.unmount());
  container.remove();
});

describe('BrandAssetsEditor', () => {
  it('되돌리기가 409 로 끝나 다시 읽어도 공개되지 않았으면 저장하지 않은 입력을 지킨다', async () => {
    const detail: BrandAssetsDetail = {
      version: '5',
      draft: NOW,
      publication: publication('5', NOW),
    };
    serve(
      () => detail,
      [publication('5', NOW), publication('3', OLD)],
      () => Promise.reject(new ApiError('conflict', 409, 'STORE_BRAND_020', null)),
    );
    await act(async () => root.render(<BrandAssetsEditor />));
    await flush();

    await typeInto(logoAlt(), '새 로고');
    await click(buttonNamed('이 게시본으로 되돌리기'));
    // 확인 상자가 열리면 "취소" 로 포커스
    expect(document.activeElement?.textContent).toBe('취소');
    await click(buttonNamed('되돌리기'));
    await flush();

    expect(writes()).toHaveLength(1);
    expect(writes()[0]?.[1]).toMatchObject({
      json: { expectedVersion: '5', restoreVersion: '3' },
    });
    expect(text()).toContain(RESTORE_NOT_APPLIED);
    expect(logoAlt().value).toBe('새 로고');
    // 확인 상자가 닫히면 연 버튼으로
    expect(document.activeElement?.getAttribute('data-restore-open')).toBe('3');
  });

  it('게시 결과를 모르면 다시 읽어 새 게시본이 초안과 같을 때 성공으로 본다', async () => {
    let detail: BrandAssetsDetail = { version: '3', draft: NOW, publication: null };
    serve(
      () => detail,
      [],
      () => {
        detail = { version: '4', draft: NOW, publication: publication('4', NOW) };
        return Promise.reject(new ApiError('unknownOutcome', 504, null, null));
      },
    );
    await act(async () => root.render(<BrandAssetsEditor />));
    await flush();

    await click(buttonNamed('저장한 초안 게시하기…'));
    await click(buttonNamed('게시'));
    await flush();

    expect(writes()).toHaveLength(1);
    expect(text()).toContain('게시했습니다.');
    expect(text()).toContain('저장한 초안이 이미 공개 중입니다.');
  });

  it('게시를 연달아 눌러도 요청은 한 번이고, 처리 중 버튼은 aria-disabled 다', async () => {
    let finish: (value: BrandAssetsDetail) => void = () => {};
    serve(
      () => ({ version: '3', draft: NOW, publication: null }),
      [],
      () => new Promise<BrandAssetsDetail>((resolve) => (finish = resolve)),
    );
    await act(async () => root.render(<BrandAssetsEditor />));
    await flush();

    await click(buttonNamed('저장한 초안 게시하기…'));
    await click(buttonNamed('게시'));
    await click(buttonNamed('게시 중…'));
    await click(buttonNamed('게시 중…'));

    expect(writes()).toHaveLength(1);
    expect(buttonNamed('게시 중…')?.getAttribute('aria-disabled')).toBe('true');
    expect(buttonNamed('게시 중…')?.disabled).toBe(false);

    await act(async () => finish({ version: '4', draft: NOW, publication: publication('4', NOW) }));
    await flush();
    expect(text()).toContain('게시했습니다.');
  });
});
