// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { CATEGORIES_PATH } from '@/lib/category/types';
import {
  CREATE_PRODUCT_PATH,
  emptyImageSlot,
  emptyProductForm,
  type ImageSlot,
  type ProductCreateRequest,
} from '@/lib/product/create';
import { PRODUCT_IMAGE_UPLOAD_PATH } from '@/lib/upload/image-upload';
import { ProductCreateForm } from './ProductCreateForm';

const { replace } = vi.hoisted(() => ({ replace: vi.fn() }));
vi.mock('next/navigation', () => ({ useRouter: () => ({ replace }) }));

const fetchMock = vi.fn<typeof fetch>();
const ticketKeys: string[] = [];
const pendingPuts = new Map<string, Promise<Response>>();
let host: HTMLDivElement;
let root: Root;

const image = (key: string) => new File(['synthetic image'], `${key}.jpg`, { type: 'image/jpeg' });
const uploadKey = (key: string) => `uploads/12/${key}.jpg`;
const uploadUrl = (key: string) => `https://storage.example.test/${key}`;
const completed = (key: string, altText: string): ImageSlot => ({
  id: key,
  altText,
  upload: { uploadKey: uploadKey(key), file: image(key) },
});

const envelope = (body: unknown, status = 200) =>
  new Response(JSON.stringify({ dataHeader: { success: true }, dataBody: body }), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });

beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  vi.stubGlobal(
    'URL',
    Object.assign(class extends URL {}, {
      createObjectURL: vi.fn(() => 'blob:synthetic-image'),
      revokeObjectURL: vi.fn(),
    }),
  );
  replace.mockReset();
  ticketKeys.length = 0;
  pendingPuts.clear();
  fetchMock.mockReset().mockImplementation(async (path, init) => {
    if (path === CATEGORIES_PATH) {
      return envelope({
        categories: [
          {
            categoryId: '12',
            parentId: null,
            name: '테스트 분류',
            displayOrder: 0,
            visible: true,
            children: [],
          },
        ],
      });
    }
    if (path === PRODUCT_IMAGE_UPLOAD_PATH && init?.method === 'POST') {
      const key = ticketKeys.shift();
      if (key === undefined) throw new Error('Unexpected upload ticket request');
      return envelope({ uploadKey: uploadKey(key), uploadUrl: uploadUrl(key), method: 'PUT' }, 201);
    }
    if (path === CREATE_PRODUCT_PATH && init?.method === 'POST') {
      return envelope({ product: { productId: '42' }, descriptionHtmlSanitized: false }, 201);
    }
    const put = init?.method === 'PUT' && pendingPuts.get(String(path));
    if (put) return put;
    throw new Error(`Unexpected synthetic request: ${String(path)}`);
  });
  vi.stubGlobal('fetch', fetchMock);
  host = document.createElement('div');
  document.body.append(host);
  root = createRoot(host);
});

afterEach(async () => {
  await act(async () => root.unmount());
  host.remove();
  vi.unstubAllGlobals();
});

const render = (gallery: ImageSlot[]) =>
  act(async () =>
    root.render(
      <ProductCreateForm
        initialForm={{
          ...emptyProductForm(),
          name: '합성 테스트 상품',
          categoryId: '12',
          salePrice: '59000',
          gallery,
        }}
      />,
    ),
  );

const control = (text: string) =>
  [...host.querySelectorAll('label')].find((label) => label.textContent?.startsWith(text))!
    .control as HTMLInputElement;
const button = (text: string) =>
  [...host.querySelectorAll('button')].find((item) => item.textContent === text)!;
const submit = () => host.querySelector<HTMLButtonElement>('button[type="submit"]')!;
const thumbnailLabel = '대표 이미지 (선택)';
const galleryLabel = (index: number) => `추가 이미지 ${index} (선택)`;
const requests = () =>
  fetchMock.mock.calls.filter(
    ([path, init]) => path === CREATE_PRODUCT_PATH && init?.method === 'POST',
  );

const changeText = (control: HTMLInputElement, value: string) =>
  act(async () => {
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(control, value);
    control.dispatchEvent(new Event('input', { bubbles: true }));
  });

async function choose(label: string, key: string) {
  let resolve!: (response: Response) => void;
  pendingPuts.set(
    uploadUrl(key),
    new Promise((done) => {
      resolve = done;
    }),
  );
  ticketKeys.push(key);
  await act(async () => {
    const input = control(label);
    Object.defineProperty(input, 'files', { configurable: true, value: [image(key)] });
    input.dispatchEvent(new Event('change', { bubbles: true }));
  });
  const put = fetchMock.mock.calls.find(([path]) => path === uploadUrl(key))?.[1];
  expect(put).toMatchObject({ method: 'PUT', credentials: 'omit' });
  return {
    signal: put?.signal,
    finish: () => act(async () => resolve(new Response(null, { status: 200 }))),
  };
}

async function expectRegistrationBlocked() {
  expect(submit().disabled).toBe(true);
  await act(async () => {
    submit().click();
    host
      .querySelector('form')!
      .dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
  });
  expect(requests()).toHaveLength(0);
}

const thumbnail = (key: string) => ({ uploadKey: uploadKey(key), imageType: 'THUMBNAIL' });
const galleryImage = (key: string, altText?: string) => ({
  uploadKey: uploadKey(key),
  imageType: 'GALLERY',
  ...(altText === undefined ? {} : { altText }),
});

async function register() {
  expect(submit().disabled).toBe(false);
  await act(async () => submit().click());
  expect(requests()).toHaveLength(1);
  const body = requests()[0]?.[1]?.body;
  if (typeof body !== 'string') throw new Error('Missing serialized product body');
  expect(replace).toHaveBeenCalledExactlyOnceWith('/products/42');
  return JSON.parse(body) as ProductCreateRequest;
}

it.each([
  { first: '대표', order: ['thumbnail', 'gallery'] },
  { first: '추가', order: ['gallery', 'thumbnail'] },
] as const)('$first 이미지가 먼저 완료돼도 두 업로드와 최신 입력을 등록한다', async ({ order }) => {
  await render([
    completed('existing-first', '기존 첫 이미지'),
    completed('existing-replaced', '교체 전 설명'),
    completed('existing-last', '기존 마지막 이미지'),
  ]);
  const uploads = {
    thumbnail: await choose(thumbnailLabel, 'new-thumbnail'),
    gallery: await choose(galleryLabel(2), 'new-gallery'),
  };
  const alt = [...host.querySelectorAll('input')].find((input) => input.value === '교체 전 설명')!;
  await changeText(alt, '업로드 중 수정한 설명');
  await changeText(control('상품명'), '업로드 중 수정한 상품명');
  await expectRegistrationBlocked();

  await uploads[order[0]].finish();
  await expectRegistrationBlocked();
  await uploads[order[1]].finish();

  const request = await register();
  expect(request).toMatchObject({ name: '업로드 중 수정한 상품명', visible: false });
  expect(request.images).toEqual([
    thumbnail('new-thumbnail'),
    galleryImage('existing-first', '기존 첫 이미지'),
    galleryImage('new-gallery', '업로드 중 수정한 설명'),
    galleryImage('existing-last', '기존 마지막 이미지'),
  ]);
});

it('제거한 칸의 늦은 응답과 대표 업로드가 같은 순서에 새로 만든 칸을 덮어쓰지 않는다', async () => {
  await render([completed('existing', '기존 설명'), emptyImageSlot('removed')]);
  const thumbnailUpload = await choose(thumbnailLabel, 'new-thumbnail');
  const obsolete = await choose(galleryLabel(2), 'removed-gallery');

  await act(async () => button('추가 이미지 2 칸 없애기').click());
  await act(async () => button('추가 이미지 칸 더하기').click());
  expect(obsolete.signal?.aborted).toBe(true);
  const replacement = await choose(galleryLabel(2), 'new-gallery');
  await expectRegistrationBlocked();
  await replacement.finish();
  await expectRegistrationBlocked();
  await thumbnailUpload.finish();
  expect(submit().disabled).toBe(false);

  await obsolete.finish();
  expect(host.textContent).not.toContain('removed-gallery.jpg');
  expect(host.textContent).toContain('new-gallery.jpg');
  expect((await register()).images).toEqual([
    thumbnail('new-thumbnail'),
    galleryImage('existing', '기존 설명'),
    galleryImage('new-gallery'),
  ]);
});

it('같은 칸의 교체된 업로드 결과가 나중에 도착해도 최신 파일만 등록한다', async () => {
  await render([emptyImageSlot('gallery')]);
  const obsolete = await choose(galleryLabel(1), 'obsolete-gallery');
  // 비활성화된 입력에 합성 change를 보내 이미 열린 파일 선택기의 늦은 완료를 가정한다.
  const replacement = await choose(galleryLabel(1), 'new-gallery');
  expect(obsolete.signal?.aborted).toBe(true);

  await replacement.finish();
  await obsolete.finish();

  expect(host.textContent).not.toContain('obsolete-gallery.jpg');
  expect((await register()).images).toEqual([galleryImage('new-gallery')]);
});
