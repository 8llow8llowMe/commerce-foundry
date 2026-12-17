// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import type { ImageAlt, ImageBlock } from '@/app/grid-preview-prototype/grid-preview-model';
import {
  PageImageBlockFields,
  type PageImageUploadTarget,
} from '@/app/grid-preview-prototype/PageImageBlockFields';

const PAGE_ID = '9007199254740993';
const ASSET_ID = '0f8fad5b-d9cb-469f-a165-70867728950e';
const NEXT_ASSET_ID = '3c2b1a09-8f7e-4d6c-9b5a-0123456789ab';
const UPLOAD_KEY = '0e7b3a9c-5d21-4f6a-8b3e-2c1d9f0a7b64.png';
const DECORATIVE = '이미지 장식 이미지(대체 텍스트 없음)';
const SIGNED_URL =
  'https://storage.example.invalid/uploads/page-media/x.png?X-Amz-Signature=secret';

const meaningful = (alt: ImageAlt): ImageBlock => ({
  type: 'image',
  desktopSpan: 12,
  mobileSpan: 12,
  assetId: ASSET_ID,
  decorative: false,
  alt,
});
const decorative: ImageBlock = {
  type: 'image',
  desktopSpan: 12,
  mobileSpan: 12,
  assetId: ASSET_ID,
  decorative: true,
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

function ok(dataBody: unknown, status = 200) {
  return Response.json(
    {
      dataHeader: { success: true, resultCode: null, resultMessage: null, fieldErrors: null },
      dataBody,
    },
    { status },
  );
}

function setup(block: ImageBlock, fetchImpl: typeof fetch = vi.fn<typeof fetch>()) {
  const onAssetChange = vi.fn<(assetId: string) => void>();
  const onDecorativeChange = vi.fn<(decorative: boolean, alt?: ImageAlt) => void>();
  const onAltChange = vi.fn<(locale: 'ko' | 'en', text: string) => void>();
  const onUploadingChange = vi.fn<(uploading: boolean) => void>();
  const target: PageImageUploadTarget = { pageId: PAGE_ID, fetchImpl, onUploadingChange };
  const render = (next: ImageBlock, disabled = false) =>
    act(async () =>
      root.render(
        <PageImageBlockFields
          label="이미지"
          block={next}
          target={target}
          disabled={disabled}
          onAssetChange={onAssetChange}
          onDecorativeChange={onDecorativeChange}
          onAltChange={onAltChange}
        />,
      ),
    );
  return { render, onAssetChange, onDecorativeChange, onAltChange, onUploadingChange };
}

function inputByLabel(label: string) {
  const input = [...host.querySelectorAll('input')].find(
    (field) =>
      field.getAttribute('aria-label') === label ||
      field.labels?.[0]?.textContent?.trim() === label,
  );
  if (!input) throw new Error(`${label} 입력이 없습니다.`);
  return input;
}

function describedText(input: HTMLElement) {
  return (input.getAttribute('aria-describedby') ?? '')
    .split(' ')
    .map((id) => document.getElementById(id)?.textContent ?? '')
    .join(' ');
}

async function type(input: HTMLInputElement, value: string) {
  await act(async () => {
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(input, value);
    input.dispatchEvent(new Event('input', { bubbles: true }));
  });
}

it('의미 있는 이미지는 국문·영문 대체 텍스트 칸을 이름과 오류로 연결한다', async () => {
  const { render } = setup(meaningful({ ko: '', en: 'a<b' }));
  await render(meaningful({ ko: '', en: 'a<b' }));

  const ko = inputByLabel('이미지 국문 대체 텍스트');
  const en = inputByLabel('이미지 영문 대체 텍스트');
  expect(ko.lang).toBe('ko');
  expect(en.lang).toBe('en');
  // 빈 칸은 한 번 떠나기 전에는 경고하지 않는다(입력하는 동안 경고가 거듭 읽히지 않게)
  expect(ko.getAttribute('aria-invalid')).toBeNull();
  expect(describedText(en)).toContain('꺾쇠');
  await act(async () => {
    ko.focus();
    ko.blur();
  });
  expect(ko.getAttribute('aria-invalid')).toBe('true');
  expect(describedText(ko)).toContain('대체 텍스트를 입력해 주세요.');
  const checkbox = inputByLabel(DECORATIVE);
  expect(checkbox.checked).toBe(false);
  // 접근 이름은 보이는 레이블 전체를 담는다
  expect(checkbox.getAttribute('aria-label')).toContain(checkbox.labels?.[0]?.textContent?.trim());
  expect(describedText(checkbox)).toContain('국문·영문 대체 텍스트를 모두');
  const file = inputByLabel('이미지 이미지 교체');
  expect(file.type).toBe('file');
  expect(file.accept).toBe('image/jpeg,image/png,image/webp');
  expect(describedText(file)).toContain('JPG · PNG · WebP, 10MB 이하');
  // 서버 저장 규칙에 맞으면 오류가 없다
  await render(meaningful({ ko: '봄 기획전 대표 사진', en: 'Spring hero' }));
  expect(ko.getAttribute('aria-invalid')).toBeNull();
  expect(en.getAttribute('aria-invalid')).toBeNull();
});

it.each([
  ['\u3164', '보이는 글자를 하나 이상 입력해 주세요.'],
  ['가'.repeat(161), 'UTF-16 단위 160개 이하'],
  ['사\u200b진', '제어·서식 문자'],
])('대체 텍스트 %j는 판독과 같은 규칙으로 막는다', async (ko, message) => {
  const block = meaningful({ ko, en: 'Photo' });
  const { render } = setup(block);
  await render(block);
  expect(describedText(inputByLabel('이미지 국문 대체 텍스트'))).toContain(message);
});

it('입력 중 앞뒤 공백은 경고하지 않는다(칸을 떠나면 다듬는다)', async () => {
  const block = meaningful({ ko: ' 사진 ', en: 'Photo' });
  const { render } = setup(block);
  await render(block);
  const ko = inputByLabel('이미지 국문 대체 텍스트');
  expect(ko.getAttribute('aria-invalid')).toBeNull();
  expect(describedText(ko)).not.toContain('앞뒤 공백');
  // 공백뿐이면 칸을 떠난 뒤 빈 값으로 경고한다
  await render(meaningful({ ko: '   ', en: 'Photo' }));
  expect(ko.getAttribute('aria-invalid')).toBeNull();
  await act(async () => {
    ko.focus();
    ko.blur();
  });
  expect(describedText(ko)).toContain('대체 텍스트를 입력해 주세요.');
});

it('입력은 그대로 넘기고 칸을 떠날 때 앞뒤 공백만 다듬는다', async () => {
  const block = meaningful({ ko: '사진', en: 'Photo' });
  const { render, onAltChange } = setup(block);
  await render(block);
  const ko = inputByLabel('이미지 국문 대체 텍스트');
  await type(ko, '봄 사진 ');
  expect(onAltChange).toHaveBeenLastCalledWith('ko', '봄 사진 ');

  await render(meaningful({ ko: '봄 사진 ', en: 'Photo' }));
  await act(async () => {
    ko.focus();
    ko.blur();
  });
  expect(onAltChange).toHaveBeenLastCalledWith('ko', '봄 사진');
});

it('장식 이미지로 바꾸면 대체 텍스트 칸을 숨기고, 되돌리면 직전 값을 되살린다', async () => {
  const alt = { ko: '봄 기획전 대표 사진', en: 'Spring hero' };
  const { render, onDecorativeChange } = setup(meaningful(alt));
  await render(meaningful(alt));

  await act(async () => inputByLabel(DECORATIVE).click());
  expect(onDecorativeChange).toHaveBeenLastCalledWith(true);

  await render(decorative);
  expect(host.querySelectorAll('input[type="text"], input:not([type])')).toHaveLength(0);
  expect(host.textContent).not.toContain('국문 대체 텍스트');
  expect(inputByLabel(DECORATIVE).checked).toBe(true);

  await act(async () => inputByLabel(DECORATIVE).click());
  expect(onDecorativeChange).toHaveBeenLastCalledWith(false, alt);
});

it('처음부터 장식 이미지면 의미 있는 이미지로 돌릴 때 빈 값으로 시작한다', async () => {
  const { render, onDecorativeChange } = setup(decorative);
  await render(decorative);
  await act(async () => inputByLabel(DECORATIVE).click());
  expect(onDecorativeChange).toHaveBeenLastCalledWith(false, undefined);
});

it('잠긴 동안에는 고르기와 장식 여부를 막고 대체 텍스트를 읽기 전용으로 둔다', async () => {
  const block = meaningful({ ko: '사진', en: 'Photo' });
  const { render } = setup(block);
  await render(block, true);
  expect(inputByLabel('이미지 이미지 교체').disabled).toBe(true);
  expect(inputByLabel(DECORATIVE).disabled).toBe(true);
  expect(inputByLabel('이미지 국문 대체 텍스트').readOnly).toBe(true);
});

it('파일을 고르면 페이지 이미지로 올려 새 자산으로 교체한다', async () => {
  const fetchImpl = vi.fn<typeof fetch>(async (input) => {
    const path = String(input);
    if (path.endsWith('/image-uploads')) {
      return ok(
        {
          uploadKey: UPLOAD_KEY,
          uploadUrl: SIGNED_URL,
          method: 'PUT',
          headers: { 'Content-Type': 'image/png' },
          expiresAt: '2026-12-17T03:05:00Z',
        },
        201,
      );
    }
    if (path === SIGNED_URL) return new Response(null, { status: 200 });
    return ok({ assetId: NEXT_ASSET_ID, contentType: 'image/png', contentLength: 4 });
  });
  const block = meaningful({ ko: '사진', en: 'Photo' });
  const { render, onAssetChange, onUploadingChange } = setup(block, fetchImpl);
  await render(block);

  const file = inputByLabel('이미지 이미지 교체');
  const picked = new File([new Uint8Array(4)], 'a.png', { type: 'image/png' });
  Object.defineProperty(file, 'files', { configurable: true, value: [picked] });
  await act(async () => {
    file.dispatchEvent(new Event('change', { bubbles: true }));
  });

  expect(onAssetChange).toHaveBeenCalledWith(NEXT_ASSET_ID);
  expect(onUploadingChange.mock.calls).toEqual([[true], [false]]);
  expect(describedText(file)).toContain('이미지를 교체했습니다.');
  expect(fetchImpl.mock.calls.map(([path]) => String(path))).toEqual([
    `/api/v1/admin/pages/${PAGE_ID}/image-uploads`,
    SIGNED_URL,
    `/api/v1/admin/pages/${PAGE_ID}/image-uploads/${UPLOAD_KEY}/confirm`,
  ]);
  // 업로드 키·서명 주소는 화면에 없다
  expect(host.innerHTML).not.toContain(UPLOAD_KEY);
  expect(host.innerHTML).not.toContain('X-Amz-Signature');
});

it('확정을 잃으면 다시 확인 버튼을 보이고 한 번 더 확정한다', async () => {
  const confirms = [
    () => Response.json({ message: 'gateway timeout' }, { status: 504 }),
    () => ok({ assetId: NEXT_ASSET_ID, contentType: 'image/png', contentLength: 4 }),
  ];
  const fetchImpl = vi.fn<typeof fetch>(async (input) => {
    const path = String(input);
    if (path.endsWith('/image-uploads')) {
      return ok(
        { uploadKey: UPLOAD_KEY, uploadUrl: SIGNED_URL, method: 'PUT', headers: {}, expiresAt: '' },
        201,
      );
    }
    if (path === SIGNED_URL) return new Response(null, { status: 200 });
    return confirms.shift()!();
  });
  const block = decorative;
  const { render, onAssetChange } = setup(block, fetchImpl);
  await render(block);
  const file = inputByLabel('이미지 이미지 교체');
  Object.defineProperty(file, 'files', {
    configurable: true,
    value: [new File([new Uint8Array(4)], 'a.png', { type: 'image/png' })],
  });
  await act(async () => {
    file.dispatchEvent(new Event('change', { bubbles: true }));
  });
  expect(onAssetChange).not.toHaveBeenCalled();
  expect(host.querySelector('[role="alert"]')?.textContent).toContain('다시 확인');
  const retry = [...host.querySelectorAll('button')].find(
    (button) => button.textContent === '다시 확인',
  );
  expect(retry).toBeDefined();
  // 어느 칸의 다시 확인인지 이름에 담고, 오류 문구를 설명으로 잇는다
  expect(retry!.getAttribute('aria-label')).toBe('이미지 이미지 교체 다시 확인');
  expect(describedText(retry!)).toContain('다시 확인');
  await act(async () => retry!.click());
  expect(onAssetChange).toHaveBeenCalledWith(NEXT_ASSET_ID);
  expect([...host.querySelectorAll('button')].some((b) => b.textContent === '다시 확인')).toBe(
    false,
  );
});
