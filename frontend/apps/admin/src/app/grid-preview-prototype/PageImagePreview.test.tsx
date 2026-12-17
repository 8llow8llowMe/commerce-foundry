// @vitest-environment jsdom
import { errorEnvelope } from '@cf/api-client';
import { act, StrictMode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import type { ImageBlock } from '@/app/grid-preview-prototype/grid-preview-model';
import {
  createPageImagePreviewStore,
  PAGE_IMAGE_NOT_FOUND,
  PAGE_IMAGE_UNAVAILABLE,
  type PageImagePreviewStore,
} from '@/app/grid-preview-prototype/page-image-preview';
import {
  PageImagePreview,
  PageImagePreviewContext,
  previewAltOf,
} from '@/app/grid-preview-prototype/PageImagePreview';

const PAGE_ID = '9007199254740993';
const decorative: ImageBlock = {
  type: 'image',
  desktopSpan: 6,
  mobileSpan: 12,
  assetId: '0f8fad5b-d9cb-469f-a165-70867728950e',
  decorative: true,
};
const meaningful: ImageBlock = {
  type: 'image',
  desktopSpan: 6,
  mobileSpan: 12,
  assetId: '7c9e6679-7425-40de-944b-e07fc1f90ae7',
  decorative: false,
  alt: { ko: '봄 기획전 대표 사진', en: 'Spring collection hero photo' },
};

let host: HTMLDivElement;
let root: Root;

beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  host = document.createElement('div');
  document.body.append(host);
  root = createRoot(host);
});

afterEach(async () => {
  await act(async () => root.unmount());
  host.remove();
  vi.unstubAllGlobals();
});

function image(): Response {
  return new Response(new Uint8Array([0x52, 0x49, 0x46, 0x46]), {
    headers: { 'content-type': 'image/webp' },
  });
}

function preview(store: PageImagePreviewStore, ...blocks: ImageBlock[]) {
  return (
    <StrictMode>
      <PageImagePreviewContext value={{ store, pageId: PAGE_ID }}>
        {blocks.map((block) => (
          <PageImagePreview key={block.assetId} block={block} />
        ))}
      </PageImagePreviewContext>
    </StrictMode>
  );
}

function urls() {
  let next = 0;
  return {
    createObjectURL: vi.fn(() => `blob:image-${++next}`),
    revokeObjectURL: vi.fn<(url: string) => void>(),
  };
}

it('합성 프로토타입에서는 이미지를 부르지 않고 자리와 대체 텍스트만 보인다', () => {
  const markup = renderToStaticMarkup(
    <>
      <PageImagePreview block={decorative} />
      <PageImagePreview block={meaningful} />
    </>,
  );
  expect(markup).not.toContain('<img');
  expect(markup).toContain('장식 이미지');
  expect(markup).toContain('대체 텍스트: 봄 기획전 대표 사진');
  expect(markup).toContain('합성 초안에서는 이미지를 불러오지 않습니다.');
});

it('국문 대체 텍스트가 아직 빈 새 이미지는 빈 이름 대신 미입력으로 보인다', () => {
  const unnamed: ImageBlock = { ...meaningful, alt: { ko: '', en: '' } };
  expect(previewAltOf(unnamed)).toBe('대체 텍스트 미입력 이미지');
  expect(previewAltOf(decorative)).toBe('');
  expect(previewAltOf(meaningful)).toBe('봄 기획전 대표 사진');
  const markup = renderToStaticMarkup(<PageImagePreview block={unnamed} />);
  expect(markup).toContain('대체 텍스트: (미입력)');
  expect(markup).not.toContain('대체 텍스트: <');
});

it('서버 렌더링 첫 화면은 불러오는 중이며 요청하지 않는다', () => {
  const fetchImpl = vi.fn<typeof fetch>();
  const store = createPageImagePreviewStore({ fetchImpl, ...urls() });
  const markup = renderToStaticMarkup(preview(store, meaningful));
  expect(markup).toContain('이미지 불러오는 중…');
  expect(fetchImpl).not.toHaveBeenCalled();
});

it('장식 이미지는 빈 alt, 의미 있는 이미지는 국문 alt로 그리고 StrictMode에서도 한 번만 요청한다', async () => {
  const fetchImpl = vi.fn<typeof fetch>(async () => image());
  const objectUrls = urls();
  const store = createPageImagePreviewStore({ fetchImpl, ...objectUrls });
  await act(async () => root.render(preview(store, decorative, meaningful)));

  expect(fetchImpl).toHaveBeenCalledTimes(2);
  const images = [...host.querySelectorAll('img')];
  expect(
    images.map((element) => [element.getAttribute('src'), element.getAttribute('alt')]),
  ).toEqual([
    ['blob:image-1', ''],
    ['blob:image-2', '봄 기획전 대표 사진'],
  ]);

  await act(async () => root.render(preview(store, meaningful)));
  expect(objectUrls.revokeObjectURL).toHaveBeenCalledExactlyOnceWith('blob:image-1');
  await act(async () => root.render(<></>));
  expect(objectUrls.revokeObjectURL).toHaveBeenCalledTimes(2);
  expect(objectUrls.createObjectURL).toHaveBeenCalledTimes(2);
});

it('503·404는 칸 안 문구와 다시 불러오기를 보이고 누를 때만 다시 요청한다', async () => {
  const fetchImpl = vi
    .fn<typeof fetch>()
    .mockResolvedValueOnce(
      Response.json(errorEnvelope('PAGE_DOCUMENT_030', '서버 원문'), {
        status: 503,
        headers: { 'retry-after': '1' },
      }),
    )
    .mockResolvedValueOnce(
      Response.json(errorEnvelope('PAGE_DOCUMENT_003', '서버 원문'), { status: 404 }),
    )
    .mockResolvedValueOnce(image());
  const store = createPageImagePreviewStore({ fetchImpl, ...urls() });
  await act(async () => root.render(preview(store, meaningful)));

  expect(host.textContent).toContain(PAGE_IMAGE_UNAVAILABLE);
  expect(host.textContent).toContain('대체 텍스트: 봄 기획전 대표 사진');
  expect(host.querySelector('img')).toBeNull();
  const retry = host.querySelector<HTMLButtonElement>('button');
  expect(retry?.textContent).toBe('다시 불러오기');
  expect(retry?.getAttribute('aria-label')).toBe('봄 기획전 대표 사진 다시 불러오기');
  expect(fetchImpl).toHaveBeenCalledTimes(1);

  await act(async () => retry!.click());
  expect(host.textContent).toContain(PAGE_IMAGE_NOT_FOUND);
  expect(fetchImpl).toHaveBeenCalledTimes(2);

  await act(async () => host.querySelector('button')!.click());
  expect(host.querySelector('img')?.getAttribute('alt')).toBe('봄 기획전 대표 사진');
  expect(fetchImpl).toHaveBeenCalledTimes(3);
});
