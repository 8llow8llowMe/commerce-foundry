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

  it.each([
    ['ko', '합성 배송 안내', '일치하지 않는 검색어', '다른 검색어'],
    ['en', 'Synthetic delivery guide', 'Unmatched search term', 'Another search term'],
  ] as const)(
    '%s 알 수 없거나 미게시인 해시로 이동해도 검색에서 숨긴 안내의 초점을 유지한다',
    async (locale, deliveryText, query, nextQuery) => {
      const labels = getDictionary(locale).customerCare;
      const input = await renderHelp(
        { kind: 'published', deliveryPeriodText: deliveryText, exchangeReturnText: null },
        labels,
      );
      const deliverySection = 'section[aria-labelledby="delivery-period"]';
      const searchSummary = () => host.querySelector('[role="status"]')?.textContent;
      input.focus();
      await enter(input, query);
      expect(host.querySelector(deliverySection)).toBeNull();
      expect(searchSummary()).toBe(labels.guideNoMatches);

      await changeHash('#delivery-period');
      const section = host.querySelector(deliverySection)!;
      const heading = section.querySelector('h3#delivery-period');
      expect(heading?.textContent).toBe(labels.deliveryPeriodHeading);
      expect(section.querySelector('p')?.textContent).toBe(deliveryText);
      expect(document.activeElement).toBe(heading);
      expect(scrollIntoView).toHaveBeenCalledTimes(1);

      for (const hash of ['#unknown-guide', '#exchange-return']) {
        await changeHash(hash);
        expect(host.querySelector(deliverySection)).toBe(section);
        expect(section.querySelector('h3#delivery-period')).toBe(heading);
        expect(section.querySelector('p')?.textContent).toBe(deliveryText);
        expect(document.activeElement).toBe(heading);
        expect(input.value).toBe(query);
        expect(searchSummary()).toBe(labels.guideNoMatches);
        expect(host.querySelector('#exchange-return, a[href="#exchange-return"]')).toBeNull();
        expect(scrollIntoView).toHaveBeenCalledTimes(1);
      }

      input.focus();
      await changeHash('#unknown-guide');
      expect(host.querySelector(deliverySection)).toBeNull();
      expect(document.activeElement).toBe(input);
      expect(input.value).toBe(query);
      expect(searchSummary()).toBe(labels.guideNoMatches);

      await changeHash('#delivery-period');
      expect(document.activeElement).toBe(host.querySelector('#delivery-period'));
      input.focus();
      await enter(input, nextQuery);
      expect(host.querySelector(deliverySection)).toBeNull();
      expect(document.activeElement).toBe(input);
      expect(input.value).toBe(nextQuery);
      expect(searchSummary()).toBe(labels.guideNoMatches);
      expect(scrollIntoView).toHaveBeenCalledTimes(2);
      expect(fetchMock).not.toHaveBeenCalled();
    },
  );

  it('안내 링크를 누른 뒤 검색으로 옮긴 초점을 늦은 해시 이동이 빼앗지 않는다', async () => {
    const labels = getDictionary('ko').customerCare;
    const input = await renderHelp(
      { kind: 'published', deliveryPeriodText: '배송 안내', exchangeReturnText: '교환 안내' },
      labels,
    );
    // 해시는 누를 때 바뀌고 hashchange 는 나중에 온다. 그사이에 고객이 검색창으로 갈 수 있다.
    await clickGuide('delivery-period');
    window.history.replaceState(null, '', '#delivery-period');
    expect(document.activeElement).toBe(host.querySelector('#delivery-period'));

    input.focus();
    await enter(input, '교환');
    await changeHash('#delivery-period');
    expect(document.activeElement).toBe(input);
    expect(host.querySelector('#delivery-period')).toBeNull();

    // 다른 곳에 갔다가 뒤로 · 앞으로 가기로 돌아오면 다시 안내로 옮긴다.
    await changeHash('#exchange-return');
    expect(document.activeElement).toBe(host.querySelector('#exchange-return'));
    input.focus();
    await changeHash('#delivery-period');
    expect(document.activeElement).toBe(host.querySelector('#delivery-period'));
  });

  /** jsdom 이 스스로 보내는 hashchange 와 겹치지 않게 이동은 막고 누르기만 한다 */
  async function clickGuide(id: string) {
    const link = host.querySelector<HTMLAnchorElement>(`a[href="#${id}"]`)!;
    link.addEventListener('click', (event) => event.preventDefault(), { once: true });
    await act(async () => link.click());
  }

  it.each([
    ['링크로 옮긴 뒤', ''],
    ['같은 안내를 다시 누른 뒤', '#delivery-period'],
  ])('%s 해시 이벤트 없이 주소가 바뀌었다 돌아와도 안내로 옮긴다', async (_, before) => {
    window.history.replaceState(null, '', before || window.location.pathname);
    const labels = getDictionary('ko').customerCare;
    const input = await renderHelp(
      { kind: 'published', deliveryPeriodText: '배송 안내', exchangeReturnText: '교환 안내' },
      labels,
    );
    await clickGuide('delivery-period');
    if (!before) await changeHash('#delivery-period');
    // FAQ 분류 링크는 pushState 로 해시를 지워 hashchange 가 오지 않는다. 뒤로 가면 온다.
    window.history.replaceState(null, '', window.location.pathname);
    input.focus();
    await enter(input, '교환');
    expect(host.querySelector('#delivery-period')).toBeNull();
    await changeHash('#delivery-period');
    expect(document.activeElement).toBe(host.querySelector('#delivery-period'));
  });

  it('새 탭으로 여는 클릭은 지금 화면의 초점과 다음 해시 이동에 영향을 주지 않는다', async () => {
    const labels = getDictionary('ko').customerCare;
    const input = await renderHelp(
      { kind: 'published', deliveryPeriodText: '배송 안내', exchangeReturnText: '교환 안내' },
      labels,
    );
    input.focus();
    const link = host.querySelector<HTMLAnchorElement>('a[href="#delivery-period"]')!;
    link.addEventListener('click', (event) => event.preventDefault(), { once: true });
    await act(async () => {
      link.dispatchEvent(
        new MouseEvent('click', { bubbles: true, cancelable: true, ctrlKey: true }),
      );
    });
    expect(document.activeElement).toBe(input);
    await changeHash('#delivery-period');
    expect(document.activeElement).toBe(host.querySelector('#delivery-period'));
  });
});
