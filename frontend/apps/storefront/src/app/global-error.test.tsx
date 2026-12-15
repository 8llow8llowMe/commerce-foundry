// @vitest-environment jsdom
// 루트 오류 경계 — 언어를 알 수 없어 국문 · 영문을 함께 그리고, 다시 시도를 부르고, 오류 메시지는 보이지 않는지 본다.
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { getDictionary } from '@/lib/i18n/dictionaries';
import { globalErrorCopy } from '@/lib/i18n/global-error-copy';
import GlobalError from './global-error';

vi.mock('./globals.css', () => ({}));

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const SERVER_MESSAGE = '상품 서비스 응답 시간 초과 (내부 오류)';
const { ko, en } = globalErrorCopy;

function serverError(): Error {
  return Object.assign(new Error(SERVER_MESSAGE), { digest: 'digest-1234' });
}

/** <html> 을 그리는 문서 전체라 문자열로 렌더링한 뒤 별도 문서로 읽는다 */
function renderDocument(): Document {
  const html = renderToStaticMarkup(<GlobalError error={serverError()} retry={vi.fn()} />);
  return new DOMParser().parseFromString(html, 'text/html');
}

let root: Root | undefined;

afterEach(() => {
  if (root) act(() => root?.unmount());
  root = undefined;
});

describe('global-error', () => {
  it('사전의 routeError 와 같은 정본 문구를 쓴다', () => {
    expect(ko).toEqual(getDictionary('ko').routeError);
    expect(en).toEqual(getDictionary('en').routeError);
  });

  it('국문 · 영문 문구를 함께 그리고 영문 블록은 lang="en" 이다', () => {
    const doc = renderDocument();
    expect(doc.documentElement.getAttribute('lang')).toBe('ko');
    expect(doc.querySelector('h1')?.textContent).toBe(ko.title);
    const english = doc.querySelector('main [lang="en"]');
    expect(english?.textContent).toContain(en.title);
    expect(english?.textContent).toContain(en.body);
    const text = doc.body.textContent ?? '';
    expect(text).toContain(ko.body);
    expect(doc.title).toBe('페이지를 불러오지 못했습니다 / We couldn’t load this page');
  });

  it('다시 시도는 버튼 하나, 메인 링크는 전체 새로 고침하는 href="/" 다', () => {
    const doc = renderDocument();
    const buttons = doc.querySelectorAll('button');
    expect(buttons).toHaveLength(1);
    expect(buttons[0]?.getAttribute('type')).toBe('button');
    expect(buttons[0]?.textContent).toBe(`${ko.retry} / ${en.retry}`);
    expect(buttons[0]?.querySelector('[lang="en"]')?.textContent).toBe(en.retry);
    const link = doc.querySelector('a');
    expect(link?.getAttribute('href')).toBe('/');
    expect(link?.textContent).toBe(`${ko.home} / ${en.home}`);
    expect(link?.querySelector('[lang="en"]')?.textContent).toBe(en.home);
  });

  it('다시 시도를 누르면 retry 를 한 번 부른다', () => {
    const retry = vi.fn();
    root = createRoot(document);
    act(() => root?.render(<GlobalError error={serverError()} retry={retry} />));
    act(() => document.querySelector('button')?.click());
    expect(retry).toHaveBeenCalledTimes(1);
  });

  it('오류 메시지 · digest 는 화면에 보이지 않는다', () => {
    const html = renderToStaticMarkup(<GlobalError error={serverError()} retry={vi.fn()} />);
    expect(html).not.toContain(SERVER_MESSAGE);
    expect(html).not.toContain('digest-1234');
  });
});
