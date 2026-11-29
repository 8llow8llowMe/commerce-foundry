// @vitest-environment jsdom
// 로고 로드 실패 폴백(#601) — 이미지 error 이벤트 · hydration 전에 이미 깨진 이미지가 텍스트 워드마크로 바뀌는지 본다.
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { BrandWordmark } from './BrandWordmark';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const LOGO = {
  url: '/api/v1/store/brand-assets/images/3/LOGO/a1b2c3d4-0000-4000-8000-000000000001',
  altText: '로고',
};

let container: HTMLDivElement;
let root: Root;

beforeEach(() => {
  container = document.createElement('div');
  document.body.append(container);
  root = createRoot(container);
});

afterEach(() => {
  act(() => root.unmount());
  container.remove();
});

describe('BrandWordmark', () => {
  it('로고가 없으면 텍스트 워드마크', () => {
    act(() => root.render(<BrandWordmark brandName="ACME" logo={null} />));
    expect(container.innerHTML).toBe('ACME');
  });

  it('이미지를 읽지 못하면 텍스트 워드마크로 바꾼다', () => {
    act(() => root.render(<BrandWordmark brandName="ACME" logo={LOGO} />));
    const image = container.querySelector('img');
    expect(image?.getAttribute('src')).toBe(LOGO.url);
    expect(image?.getAttribute('alt')).toBe('로고');
    act(() => {
      image?.dispatchEvent(new Event('error'));
    });
    expect(container.querySelector('img')).toBeNull();
    expect(container.textContent).toBe('ACME');
  });

  it('붙기 전에 이미 깨진 이미지(complete · 크기 0)도 텍스트로 바꾼다', () => {
    const complete = Object.getOwnPropertyDescriptor(HTMLImageElement.prototype, 'complete');
    Object.defineProperty(HTMLImageElement.prototype, 'complete', {
      configurable: true,
      get: () => true,
    });
    try {
      act(() => root.render(<BrandWordmark brandName="ACME" logo={LOGO} />));
      expect(container.querySelector('img')).toBeNull();
      expect(container.textContent).toBe('ACME');
    } finally {
      if (complete) Object.defineProperty(HTMLImageElement.prototype, 'complete', complete);
    }
  });

  it('게시 로고가 바뀌면(새 주소) 다시 이미지로 시도한다', () => {
    act(() => root.render(<BrandWordmark brandName="ACME" logo={LOGO} />));
    act(() => {
      container.querySelector('img')?.dispatchEvent(new Event('error'));
    });
    const next = { ...LOGO, url: LOGO.url.replace('/3/', '/4/') };
    act(() => root.render(<BrandWordmark brandName="ACME" logo={next} />));
    expect(container.querySelector('img')?.getAttribute('src')).toBe(next.url);
  });
});
