// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { getDictionary } from '@/lib/i18n/dictionaries';
import { CustomerCareHelp } from './CustomerCareHelp';

let host: HTMLDivElement;
let root: Root;
const fetchMock = vi.fn();

beforeEach(() => {
  host = document.createElement('div');
  document.body.append(host);
  root = createRoot(host);
  fetchMock.mockReset();
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  vi.stubGlobal('fetch', fetchMock);
});

afterEach(async () => {
  await act(async () => root.unmount());
  host.remove();
  vi.unstubAllGlobals();
});

describe('공개 고객 안내 검색', () => {
  it.each([
    ['ko', '가벼운 안내', '일반 안내'],
    ['en', 'Synthetic Parcel', 'Synthetic Exchange'],
  ] as const)(
    '%s 게시 본문과 제목을 검색하고 일치 없음에도 문의를 남긴다',
    async (locale, first, second) => {
      const labels = getDictionary(locale).customerCare;
      await act(async () => {
        root.render(
          <CustomerCareHelp
            guide={{
              kind: 'published',
              deliveryPeriodText: first + ' <b>Plain text</b>',
              exchangeReturnText: second,
            }}
            labels={labels}
          >
            <a href="#contact">{labels.viewContact}</a>
          </CustomerCareHelp>,
        );
      });
      const input = host.querySelector('input')!;
      expect(host.querySelector('label')?.control).toBe(input);
      expect(host.querySelector('label')?.textContent).toBe(labels.guideSearch);
      expect(host.querySelector('b')).toBeNull();
      const enter = (value: string) =>
        act(async () => {
          Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(
            input,
            value,
          );
          input.dispatchEvent(new Event('input', { bubbles: true }));
        });

      input.focus();
      await enter(` ${first.toUpperCase().normalize('NFD')} `);
      expect(host.querySelector('#delivery-period')).not.toBeNull();
      expect(host.querySelector('#exchange-return')).toBeNull();
      expect(host.querySelector('[role="status"]')?.textContent).toBe(
        labels.guideMatches.replace('{count}', '1'),
      );
      expect(document.activeElement).toBe(input);
      await enter(labels.exchangeReturnHeading);
      expect(host.querySelector('#exchange-return')).not.toBeNull();
      expect(host.querySelector('#delivery-period')).toBeNull();
      await enter(`${labels.deliveryPeriodHeading} ${first}`);
      expect(host.querySelector('#delivery-period')).toBeNull();
      expect(host.querySelector('[role="status"]')?.textContent).toBe(labels.guideNoMatches);
      await enter('no match for this text');
      expect(host.querySelector('[role="status"]')?.textContent).toBe(labels.guideNoMatches);
      expect(host.querySelector('a')?.getAttribute('href')).toBe('#contact');

      await enter('');
      expect(host.querySelectorAll('h3')).toHaveLength(2);
      expect(fetchMock).not.toHaveBeenCalled();
    },
  );
});
