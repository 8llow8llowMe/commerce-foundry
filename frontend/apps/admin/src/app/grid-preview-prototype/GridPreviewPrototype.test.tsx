// @vitest-environment jsdom
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { expect, it, vi } from 'vitest';
import { GridPreviewPrototype } from '@/app/grid-preview-prototype/GridPreviewPrototype';

it('아래로 옮긴 첫 블록을 되돌릴 때 사용 가능한 이동 버튼에 포커스를 돌린다', async () => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  const host = document.createElement('div');
  document.body.append(host);
  const root = createRoot(host);

  const moveButton = (direction: '위로' | '아래로') => {
    const button = host.querySelector<HTMLButtonElement>(`[aria-label="소개 문구 ${direction}"]`);
    if (!button) throw new Error(`소개 문구 ${direction} 버튼이 없습니다.`);
    return button;
  };

  try {
    await act(async () => root.render(<GridPreviewPrototype />));
    const list = host.querySelector('[aria-label="최상위 블록 순서"]');
    const up = moveButton('위로');
    const down = moveButton('아래로');

    expect(up.disabled).toBe(true);
    down.focus();
    await act(async () => down.click());
    expect(list?.children[1]?.getAttribute('data-block-key')).toBe('intro');
    expect(up.disabled).toBe(false);

    up.focus();
    await act(async () => up.click());
    expect(list?.firstElementChild?.getAttribute('data-block-key')).toBe('intro');
    expect(up.disabled).toBe(true);
    expect(document.activeElement).toBe(down);
    expect(host.querySelector('p[role="status"]')?.textContent).toBe(
      '‘소개 문구’ 블록을 1번째로 옮겼습니다.',
    );
  } finally {
    await act(async () => root.unmount());
    host.remove();
    vi.unstubAllGlobals();
  }
});
