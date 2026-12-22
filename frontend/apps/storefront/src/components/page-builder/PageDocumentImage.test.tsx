// @vitest-environment jsdom
// 게시 페이지 이미지 실패 폴백(#75) — error 이벤트와 수화 전에 이미 깨진 이미지가 대체 표시로 바뀌는지 본다.
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { LocaleProvider } from '@/components/i18n/LocaleProvider';
import { en } from '@/lib/i18n/dictionaries/en';
import { ko } from '@/lib/i18n/dictionaries/ko';
import { PageDocumentGrid } from './PageDocumentGrid';
import { PageDocumentImage } from './PageDocumentImage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const SRC = '/api/v1/pages/sample-page/assets/0f8fad5b-d9cb-469f-a165-70867728950e';
const NEXT_SRC = '/api/v1/pages/sample-page/assets/7c9e6679-7425-40de-944b-e07fc1f90ae7';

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

function render(src: string, alt: string | null, eager = false, locale: 'ko' | 'en' = 'en') {
  act(() =>
    root.render(
      <LocaleProvider locale={locale} prefix={`/${locale}`} dict={locale === 'ko' ? ko : en}>
        <PageDocumentImage src={src} alt={alt} eager={eager} />
      </LocaleProvider>,
    ),
  );
}

function fail() {
  act(() => {
    container.querySelector('img')?.dispatchEvent(new Event('error'));
  });
}

describe('PageDocumentImage', () => {
  it('의미 있는 이미지를 읽지 못하면 대체 텍스트와 실패 안내를 칸 안에 남긴다', () => {
    render(SRC, 'Synthetic linen jacket');
    const image = container.querySelector('img');
    expect(image?.getAttribute('src')).toBe(SRC);
    expect(image?.getAttribute('alt')).toBe('Synthetic linen jacket');
    expect(image?.getAttribute('loading')).toBe('lazy');
    expect(container.querySelector('[role="status"]')?.textContent).toBe('');

    fail();

    expect(container.querySelector('img')).toBeNull();
    const status = container.querySelector('[role="status"]');
    expect(status?.textContent).toBe(`Synthetic linen jacket${en.pageDocument.imageUnavailable}`);
    expect(status?.getAttribute('tabindex')).toBe('0');
    expect(container.firstElementChild?.getAttribute('data-page-image')).toBe('unavailable');
  });

  it('국문 화면에서는 국문 실패 안내를 쓴다', () => {
    render(SRC, '합성 린넨 재킷', false, 'ko');
    fail();
    expect(container.querySelector('[role="status"]')?.textContent).toBe(
      `합성 린넨 재킷${ko.pageDocument.imageUnavailable}`,
    );
  });

  it('장식 이미지를 읽지 못하면 문구 없이 빈 칸을 남긴다', () => {
    render(SRC, null, true);
    expect(container.querySelector('img')?.getAttribute('alt')).toBe('');
    expect(container.querySelector('img')?.getAttribute('loading')).toBe('eager');

    fail();

    expect(container.querySelector('img')).toBeNull();
    expect(container.querySelector('[role="status"]')).toBeNull();
    expect(container.textContent).toBe('');
    expect(container.firstElementChild?.getAttribute('data-page-image')).toBe('unavailable');
  });

  it('붙기 전에 이미 깨진 이미지(complete · 크기 0)도 대체 표시로 바꾼다', () => {
    const complete = Object.getOwnPropertyDescriptor(HTMLImageElement.prototype, 'complete');
    Object.defineProperty(HTMLImageElement.prototype, 'complete', {
      configurable: true,
      get: () => true,
    });
    try {
      render(SRC, 'Synthetic linen jacket');
      expect(container.querySelector('img')).toBeNull();
      expect(container.textContent).toContain(en.pageDocument.imageUnavailable);
    } finally {
      if (complete) Object.defineProperty(HTMLImageElement.prototype, 'complete', complete);
    }
  });

  it('주소가 바뀌면 다시 이미지로 시도한다', () => {
    render(SRC, 'Synthetic linen jacket');
    fail();
    render(NEXT_SRC, 'Synthetic linen jacket');
    expect(container.querySelector('img')?.getAttribute('src')).toBe(NEXT_SRC);
    expect(container.textContent).not.toContain(en.pageDocument.imageUnavailable);
  });

  it('히어로 사진의 응답이 실패해도 제목과 현지화된 대체 설명을 남긴다', () => {
    const documentJson = JSON.stringify({
      schemaVersion: 2,
      blocks: [
        {
          type: 'hero',
          desktopSpan: 12,
          mobileSpan: 12,
          title: { ko: '국문 히어로', en: 'English hero' },
          image: {
            assetId: '0f8fad5b-d9cb-469f-a165-70867728950e',
            decorative: false,
            alt: { ko: '국문 사진', en: 'English photograph' },
          },
        },
      ],
    });
    act(() =>
      root.render(
        <LocaleProvider locale="en" prefix="/en" dict={en}>
          <PageDocumentGrid documentJson={documentJson} slug="sample-page" locale="en" />
        </LocaleProvider>,
      ),
    );
    expect(container.querySelector('img')?.getAttribute('src')).toBe(SRC);
    fail();

    expect(container.querySelector('img')).toBeNull();
    expect(container.querySelector('h2')?.textContent).toBe('English hero');
    expect(container.querySelector('[role="status"]')?.textContent).toBe(
      `English photograph${en.pageDocument.imageUnavailable}`,
    );
  });

  it.each(['story', 'detail'])('%s 사진의 응답이 실패해도 제목과 본문이 남는다', (type) => {
    const documentJson = JSON.stringify({
      schemaVersion: 2,
      blocks: [
        {
          type,
          desktopSpan: 12,
          mobileSpan: 12,
          title: { ko: '국문 이야기', en: 'English story' },
          body: { ko: '첫 문단.\n\n둘째 문단.' },
          image: {
            assetId: '0f8fad5b-d9cb-469f-a165-70867728950e',
            decorative: false,
            alt: { ko: '국문 사진', en: 'English photograph' },
          },
        },
      ],
    });
    act(() =>
      root.render(
        <LocaleProvider locale="en" prefix="/en" dict={en}>
          <PageDocumentGrid documentJson={documentJson} slug="sample-page" locale="en" />
        </LocaleProvider>,
      ),
    );
    const image = container.querySelector('img');
    expect(image?.getAttribute('src')).toBe(SRC);
    const detailMedia = image?.closest('[data-page-document-detail-media]');
    fail();

    expect(container.querySelector('img')).toBeNull();
    expect(container.querySelector('h2')?.textContent).toBe('English story');
    const copy = container.querySelector('p[lang="ko"]');
    expect(copy?.textContent).toBe('첫 문단.\n\n둘째 문단.');
    const status = container.querySelector('[role="status"]');
    expect(status?.textContent).toBe(`English photograph${en.pageDocument.imageUnavailable}`);
    if (type === 'detail') {
      expect(detailMedia?.classList.contains('aspect-[3/4]')).toBe(true);
      expect(detailMedia?.contains(status)).toBe(true);
      expect(copy?.closest('figcaption')).not.toBeNull();
    }
  });
});
