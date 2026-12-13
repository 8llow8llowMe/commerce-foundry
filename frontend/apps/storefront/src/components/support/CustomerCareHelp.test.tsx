// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { CustomerCareGuideLoad } from '@/lib/customer-care-guide';
import { getDictionary, type Dictionary } from '@/lib/i18n/dictionaries';
import { CustomerCareHelp } from './CustomerCareHelp';

let host: HTMLDivElement;
let root: Root;
const fetchMock = vi.fn();
const scrollIntoView = vi.fn();
const originalScrollIntoView = Element.prototype.scrollIntoView;

beforeEach(() => {
  host = document.createElement('div');
  document.body.append(host);
  root = createRoot(host);
  fetchMock.mockReset();
  scrollIntoView.mockReset();
  Element.prototype.scrollIntoView = scrollIntoView;
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  vi.stubGlobal('fetch', fetchMock);
});

afterEach(async () => {
  await act(async () => root.unmount());
  host.remove();
  if (originalScrollIntoView) Element.prototype.scrollIntoView = originalScrollIntoView;
  else Reflect.deleteProperty(Element.prototype, 'scrollIntoView');
  window.history.replaceState(null, '', window.location.pathname);
  vi.unstubAllGlobals();
});

async function renderHelp(guide: CustomerCareGuideLoad, labels: Dictionary['customerCare']) {
  await act(async () => {
    root.render(
      <CustomerCareHelp guide={guide} labels={labels}>
        <a href="#contact">{labels.viewContact}</a>
      </CustomerCareHelp>,
    );
  });
  return host.querySelector('input')!;
}

function enter(input: HTMLInputElement, value: string) {
  return act(async () => {
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(input, value);
    input.dispatchEvent(new Event('input', { bubbles: true }));
  });
}

function changeHash(hash: string) {
  return act(async () => {
    window.history.replaceState(null, '', window.location.pathname + hash);
    window.dispatchEvent(new HashChangeEvent('hashchange'));
  });
}

describe('공개 고객 안내 검색', () => {
  it.each([
    ['ko', '가벼운 안내', '일반 안내'],
    ['en', 'Synthetic Parcel', 'Synthetic Exchange'],
  ] as const)(
    '%s 게시 본문과 제목을 검색하고 일치 없음에도 문의를 남긴다',
    async (locale, first, second) => {
      const labels = getDictionary(locale).customerCare;
      const input = await renderHelp(
        {
          kind: 'published',
          deliveryPeriodText: first + ' <b>Plain text</b>',
          exchangeReturnText: second,
        },
        labels,
      );
      expect(host.querySelector('label')?.control).toBe(input);
      expect(host.querySelector('label')?.textContent).toBe(labels.guideSearch);
      expect(host.querySelector('b')).toBeNull();

      input.focus();
      await enter(input, ` ${first.toUpperCase().normalize('NFD')} `);
      expect(host.querySelector('#delivery-period')).not.toBeNull();
      expect(host.querySelector('#exchange-return')).toBeNull();
      expect(host.querySelector('[role="status"]')?.textContent).toBe(
        labels.guideMatches.replace('{count}', '1'),
      );
      expect(document.activeElement).toBe(input);
      await enter(input, labels.exchangeReturnHeading);
      expect(host.querySelector('#exchange-return')).not.toBeNull();
      expect(host.querySelector('#delivery-period')).toBeNull();
      await enter(input, `${labels.deliveryPeriodHeading} ${first}`);
      expect(host.querySelector('#delivery-period')).toBeNull();
      expect(host.querySelector('[role="status"]')?.textContent).toBe(labels.guideNoMatches);
      await enter(input, 'no match for this text');
      expect(host.querySelector('[role="status"]')?.textContent).toBe(labels.guideNoMatches);
      expect(host.querySelector('a')?.getAttribute('href')).toBe('#contact');

      await enter(input, '');
      expect(host.querySelectorAll('h3')).toHaveLength(2);
      expect(fetchMock).not.toHaveBeenCalled();
    },
  );

  it('첫 해시의 초점을 유지하고 해시 이동으로만 검색에서 숨긴 게시 안내를 표시한다', async () => {
    const labels = getDictionary('en').customerCare;
    const query = 'Synthetic Parcel';
    window.history.replaceState(null, '', '#%65xchange-return');
    const input = await renderHelp(
      {
        kind: 'published',
        deliveryPeriodText: query,
        exchangeReturnText: 'Synthetic Exchange',
      },
      labels,
    );
    expect(document.activeElement).toBe(host.querySelector('#exchange-return'));
    expect(scrollIntoView).not.toHaveBeenCalled();

    input.focus();
    await enter(input, query);
    expect(document.activeElement).toBe(input);
    expect(host.querySelector('#exchange-return')).toBeNull();

    await changeHash('#delivery-period');
    expect(document.activeElement).toBe(host.querySelector('#delivery-period'));
    await changeHash('#exchange-return');
    const target = host.querySelector('#exchange-return');
    expect(target).not.toBeNull();
    expect(document.activeElement).toBe(target);
    expect(scrollIntoView.mock.contexts.at(-1)).toBe(target);
    expect(input.value).toBe(query);
    expect(host.querySelector('[role="status"]')?.textContent).toBe(
      labels.guideMatches.replace('{count}', '1'),
    );
    expect(host.querySelector('a[href="#delivery-period"]')).not.toBeNull();
    expect(host.querySelector('a[href="#exchange-return"]')).toBeNull();

    input.focus();
    await changeHash('#%65xchange-return');
    expect(document.activeElement).toBe(target);
    expect(scrollIntoView).toHaveBeenCalledTimes(3);
    await changeHash('#%invalid');
    expect(document.activeElement).toBe(target);
    expect(scrollIntoView).toHaveBeenCalledTimes(3);

    input.focus();
    await enter(input, 'no matches');
    expect(host.querySelector('#exchange-return')).toBeNull();
    expect(document.activeElement).toBe(input);

    await changeHash('#delivery-period');
    expect(host.querySelector('#delivery-period')).not.toBeNull();
    expect(host.querySelector('[role="status"]')?.textContent).toBe(labels.guideNoMatches);
    expect(host.querySelector('a[href="#delivery-period"]')).toBeNull();
    input.focus();
    await changeHash('');
    expect(host.querySelector('#delivery-period')).toBeNull();
    expect(document.activeElement).toBe(input);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it('알 수 없거나 미게시인 해시는 임시 표시를 닫고 검색 초점을 유지한다', async () => {
    const labels = getDictionary('ko').customerCare;
    window.history.replaceState(null, '', '#exchange-return');
    const input = await renderHelp(
      { kind: 'published', deliveryPeriodText: '합성 배송 안내', exchangeReturnText: null },
      labels,
    );
    expect(host.querySelector('#exchange-return')).toBeNull();
    expect(document.activeElement).toBe(document.body);
    input.focus();
    await enter(input, '검색 결과 없음');

    await changeHash('#delivery-period');
    expect(host.querySelector('#delivery-period')).not.toBeNull();
    input.focus();
    await changeHash('#unknown-guide');
    expect(host.querySelector('#delivery-period')).toBeNull();
    expect(document.activeElement).toBe(input);

    await changeHash('#exchange-return');
    expect(host.querySelector('#exchange-return')).toBeNull();
    expect(document.activeElement).toBe(input);
    expect(scrollIntoView).toHaveBeenCalledTimes(1);
  });
});
