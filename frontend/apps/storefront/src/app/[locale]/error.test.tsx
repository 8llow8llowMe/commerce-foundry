// @vitest-environment jsdom
// [locale] 오류 경계 — 언어 사전 문구로 그리고, 다시 시도를 부르고, 오류 메시지는 보이지 않는지 본다.
import { act, type ReactNode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { LocaleProvider } from '@/components/i18n/LocaleProvider';
import { en } from '@/lib/i18n/dictionaries/en';
import { ko } from '@/lib/i18n/dictionaries/ko';
import RouteError from './error';

vi.mock('next/link', () => ({
  default: ({
    href,
    children,
    className,
  }: {
    href: string;
    children: ReactNode;
    className?: string;
  }) => (
    <a href={href} className={className}>
      {children}
    </a>
  ),
}));

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const SERVER_MESSAGE = '상품 서비스 응답 시간 초과 (내부 오류)';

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

function serverError(): Error {
  return Object.assign(new Error(SERVER_MESSAGE), { digest: 'digest-1234' });
}

describe('[locale]/error', () => {
  it('영문 스토어는 영문 문구로 그리고 홈 링크에 언어 접두어를 붙인다', () => {
    act(() =>
      root.render(
        <LocaleProvider locale="en" prefix="/en" dict={en}>
          <RouteError error={serverError()} retry={vi.fn()} />
        </LocaleProvider>,
      ),
    );
    expect(container.querySelector('h1')?.textContent).toBe(en.routeError.title);
    expect(container.textContent).toContain(en.routeError.body);
    const button = container.querySelector('button');
    expect(button?.getAttribute('type')).toBe('button');
    expect(button?.textContent).toBe(en.routeError.retry);
    const link = container.querySelector('a');
    expect(link?.getAttribute('href')).toBe('/en');
    expect(link?.textContent).toBe(en.routeError.home);
    expect(container.textContent).not.toMatch(/[가-힣]/);
  });

  it('기본(국문)은 국문 문구로 그린다', () => {
    act(() => root.render(<RouteError error={serverError()} retry={vi.fn()} />));
    expect(container.querySelector('h1')?.textContent).toBe(ko.routeError.title);
    expect(container.textContent).toContain(ko.routeError.body);
    expect(container.querySelector('button')?.textContent).toBe(ko.routeError.retry);
    expect(container.querySelector('a')?.getAttribute('href')).toBe('/');
    expect(container.querySelector('a')?.textContent).toBe(ko.routeError.home);
  });

  it('다시 시도를 누르면 retry 를 한 번 부른다', () => {
    const retry = vi.fn();
    act(() => root.render(<RouteError error={serverError()} retry={retry} />));
    act(() => container.querySelector('button')?.click());
    expect(retry).toHaveBeenCalledTimes(1);
  });

  it('오류 메시지 · digest 는 화면에 보이지 않는다', () => {
    act(() => root.render(<RouteError error={serverError()} retry={vi.fn()} />));
    expect(container.innerHTML).not.toContain(SERVER_MESSAGE);
    expect(container.innerHTML).not.toContain('digest-1234');
  });
});
