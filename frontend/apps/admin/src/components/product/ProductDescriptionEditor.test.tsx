// @vitest-environment jsdom

import { sanitizeProductHtml } from '@cf/sanitize';
import { act, useState } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { DISPLAY_IMAGE_UPLOAD_PATH } from '@/lib/upload/image-upload';
import { ProductDescriptionEditor } from './ProductDescriptionEditor';

let host: HTMLDivElement;
let root: Root;

beforeEach(() => {
  host = document.createElement('div');
  root = createRoot(host);
  document.body.append(host);
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
});

afterEach(async () => {
  await act(async () => root.unmount());
  host.remove();
  Reflect.deleteProperty(document, 'execCommand');
  vi.unstubAllGlobals();
});

function Form({
  raw,
  onImageUploadingChange,
}: {
  raw: string;
  onImageUploadingChange?: (uploading: boolean) => void;
}) {
  const [value, setValue] = useState(raw);
  return (
    <>
      <ProductDescriptionEditor
        initialHtml={sanitizeProductHtml(raw)}
        value={value}
        onChange={setValue}
        onImageUploadingChange={onImageUploadingChange}
        errors={[]}
      />
      <output>{value}</output>
      <button disabled={value === raw}>저장</button>
    </>
  );
}

const button = (label: string) =>
  [...host.querySelectorAll('button')].find((item) => item.textContent === label)!;
const value = () => host.querySelector('output')?.textContent;
const editor = () => host.querySelector<HTMLDivElement>('[role="textbox"]')!;

const edit = (html: string, inputType: string) =>
  act(async () => {
    // jsdom에는 브라우저 편집 기록이 없어 편집 뒤 DOM과 input을 재현한다.
    editor().innerHTML = html;
    editor().dispatchEvent(new InputEvent('input', { bubbles: true, inputType }));
  });

it('공개 이미지 삽입을 실행 취소하면 편집 전 폼 값을 복원한다', async () => {
  const raw = '<p><a href="https://example.test/care">관리 방법</a></p>';
  const url = 'https://example.test/photo.jpg';
  const execCommand = vi.fn((_command: string, _showUi: boolean, html: string) => {
    editor().insertAdjacentHTML('beforeend', html);
    return true;
  });
  Object.defineProperty(document, 'execCommand', { configurable: true, value: execCommand });

  await act(async () => root.render(<Form raw={raw} />));
  const baseline = editor().innerHTML;
  expect(baseline).not.toBe(raw);
  expect(value()).toBe(raw);
  expect(button('저장').disabled).toBe(true);

  await act(async () => button('이미지').click());
  const address = host.querySelector<HTMLInputElement>('input[inputmode="url"]')!;
  const changeAddress = (next: string) =>
    act(async () => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(
        address,
        next,
      );
      address.dispatchEvent(new Event('input', { bubbles: true }));
    });
  await changeAddress('data:image/png;base64,AA');
  await act(async () => button('삽입').click());
  expect(execCommand).not.toHaveBeenCalled();
  expect(editor().innerHTML).toBe(baseline);
  expect(value()).toBe(raw);

  await changeAddress(url);
  execCommand.mockReturnValueOnce(false);
  await act(async () => button('삽입').click());
  expect(document.activeElement).toBe(address);
  expect(address.value).toBe(url);
  expect(editor().innerHTML).toBe(baseline);
  expect(value()).toBe(raw);

  await act(async () => button('삽입').click());
  expect(execCommand).toHaveBeenLastCalledWith('insertHTML', false, `<img src="${url}" alt="">`);
  expect(editor().querySelector('img')?.getAttribute('src')).toBe(url);
  const editedHtml = editor().innerHTML;
  expect(value()).toBe(editedHtml);
  expect(button('저장').disabled).toBe(false);

  await edit(baseline, 'historyUndo');
  expect(value()).toBe(raw);
  expect(button('저장').disabled).toBe(true);

  await edit(editedHtml, 'historyRedo');
  expect(value()).toBe(editedHtml);
  expect(button('저장').disabled).toBe(false);
});

it('기존 빈 문단을 지우면 빈 값으로 저장할 수 있다', async () => {
  const raw = '<p><br></p>';
  await act(async () => root.render(<Form raw={raw} />));
  expect(value()).toBe(raw);

  await edit('<br>', 'deleteContentBackward');
  expect(value()).toBe('');
  expect(button('저장').disabled).toBe(false);
});

const uploadId = '3f2a1c4e-8b7d-4e2a-9c1f-5a6b7c8d9e0f';
const uploadKey = `${uploadId}.jpg`;
const signedUrl =
  'https://storage.example.test/bucket/uploads/fixture.jpg?X-Amz-Signature=synthetic';
const publicUrl = `https://cdn.example.test/assets/products/media/7/${uploadId}/${'a'.repeat(64)}.jpg`;
const confirmPath = `${DISPLAY_IMAGE_UPLOAD_PATH}/${uploadKey}/confirm`;
const original = '<p>기존 설명</p>';
const typed = '<p>아직 저장하지 않은 설명</p>';

const envelope = (status: number, body: unknown, code: string | null = null) =>
  new Response(
    JSON.stringify({
      dataHeader: {
        success: status < 400,
        resultCode: code,
        resultMessage: null,
        fieldErrors: null,
      },
      dataBody: body,
    }),
    { status, headers: { 'Content-Type': 'application/json' } },
  );

function deferredResponse() {
  let resolve!: (response: Response) => void;
  const promise = new Promise<Response>((done) => {
    resolve = done;
  });
  return { promise, resolve };
}

const ticket = () =>
  envelope(201, {
    uploadKey,
    uploadUrl: signedUrl,
    method: 'PUT',
    headers: { 'Content-Type': 'image/jpeg' },
    expiresAt: '2026-12-07T00:05:00Z',
  });

const confirmed = (url = publicUrl) =>
  envelope(200, { publicUrl: url, contentType: 'image/jpeg', contentLength: 4 });

const addressOf = () => host.querySelector<HTMLInputElement>('input[inputmode="url"]')!;
const altOf = () =>
  [...host.querySelectorAll('label')].find((label) =>
    label.textContent?.startsWith('이미지 대체 텍스트'),
  )?.control as HTMLInputElement;

const changeText = (input: HTMLInputElement, text: string) =>
  act(async () => {
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(input, text);
    input.dispatchEvent(new Event('input', { bubbles: true }));
  });

const chooseImage = (
  file: File = new File([new Uint8Array([255, 216, 255, 224])], 'sample.jpg', {
    type: 'image/jpeg',
  }),
) =>
  act(async () => {
    const input = host.querySelector<HTMLInputElement>('input[type="file"]')!;
    Object.defineProperty(input, 'files', { configurable: true, value: [file] });
    input.dispatchEvent(new Event('change', { bubbles: true }));
  });

async function beginImage(onImageUploadingChange?: (uploading: boolean) => void) {
  await act(async () =>
    root.render(<Form raw={original} onImageUploadingChange={onImageUploadingChange} />),
  );
  await edit(typed, 'insertText');
  await act(async () => button('이미지').click());
  await changeText(altOf(), '합성 사진');
}

it('확정된 공개 주소를 채운 뒤 삽입 버튼에서만 본문을 바꾼다', async () => {
  const final = deferredResponse();
  const fetchImpl = vi
    .fn<typeof fetch>()
    .mockResolvedValueOnce(ticket())
    .mockResolvedValueOnce(new Response(null, { status: 200 }))
    .mockImplementationOnce(() => final.promise);
  vi.stubGlobal('fetch', fetchImpl);
  const busy = vi.fn();
  await beginImage(busy);
  await chooseImage();

  expect(fetchImpl.mock.calls.map(([path, init]) => [path, init?.method])).toEqual([
    [DISPLAY_IMAGE_UPLOAD_PATH, 'POST'],
    [signedUrl, 'PUT'],
    [confirmPath, 'POST'],
  ]);
  expect(fetchImpl.mock.calls[1]?.[1]).toMatchObject({ credentials: 'omit', redirect: 'error' });
  expect(busy).toHaveBeenLastCalledWith(true);
  expect(button('삽입').disabled).toBe(true);
  expect(addressOf().value).toBe('');
  expect(value()).toBe(typed);

  await changeText(altOf(), '업로드 중에 바꾼 설명');
  await act(async () => final.resolve(confirmed()));
  expect(busy).toHaveBeenLastCalledWith(false);
  expect(addressOf().value).toBe(publicUrl);
  expect(altOf().value).toBe('업로드 중에 바꾼 설명');
  expect(value()).toBe(typed);
  expect(editor().querySelector('img')).toBeNull();

  const execCommand = vi.fn((_command: string, _showUi: boolean, html: string) => {
    editor().insertAdjacentHTML('beforeend', html);
    return true;
  });
  Object.defineProperty(document, 'execCommand', { configurable: true, value: execCommand });
  await act(async () => button('삽입').click());
  expect(execCommand).toHaveBeenCalledExactlyOnceWith(
    'insertHTML',
    false,
    `<img src="${publicUrl}" alt="업로드 중에 바꾼 설명">`,
  );
  expect(sanitizeProductHtml(value() ?? '')).toContain(publicUrl);
  expect(value()).not.toContain(signedUrl);
});

it('확정 권한 거절과 지원하지 않는 파일은 설명과 입력한 주소를 보존한다', async () => {
  const fetchImpl = vi
    .fn<typeof fetch>()
    .mockResolvedValueOnce(ticket())
    .mockResolvedValueOnce(new Response(null, { status: 200 }))
    .mockResolvedValueOnce(envelope(403, null, 'SECURITY_005'));
  vi.stubGlobal('fetch', fetchImpl);
  await beginImage();
  await changeText(addressOf(), 'https://cdn.example.test/existing.jpg');

  await chooseImage(new File(['<svg/>'], 'test.svg', { type: 'image/svg+xml' }));
  expect(fetchImpl).not.toHaveBeenCalled();
  expect(host.textContent).toContain('JPG · PNG · WebP 이미지만 올릴 수 있습니다.');
  await chooseImage();

  expect(host.textContent).toContain('권한이 없어 처리하지 못했습니다.');
  expect(addressOf().value).toBe('https://cdn.example.test/existing.jpg');
  expect(altOf().value).toBe('합성 사진');
  expect(value()).toBe(typed);
  expect(editor().innerHTML).toBe(typed);
});

it('확정 실패 후 같은 키로 다시 확인하고 임시 주소 응답은 사용하지 않는다', async () => {
  const fetchImpl = vi
    .fn<typeof fetch>()
    .mockResolvedValueOnce(ticket())
    .mockResolvedValueOnce(new Response(null, { status: 200 }))
    .mockResolvedValueOnce(envelope(503, null, 'MEDIA_UPLOAD_007'))
    .mockResolvedValueOnce(confirmed(signedUrl));
  vi.stubGlobal('fetch', fetchImpl);
  await beginImage();
  await chooseImage();
  expect(value()).toBe(typed);
  expect(addressOf().value).toBe('');

  await act(async () => button('다시 확인').click());
  expect(fetchImpl.mock.calls.map(([path]) => path)).toEqual([
    DISPLAY_IMAGE_UPLOAD_PATH,
    signedUrl,
    confirmPath,
    confirmPath,
  ]);
  expect(host.textContent).toContain('확정된 이미지 주소를 확인하지 못했습니다.');
  expect(addressOf().value).toBe('');
  expect(value()).toBe(typed);
});

it('업로드 패널을 취소하면 지연된 확정 응답을 다음 패널에 반영하지 않는다', async () => {
  const final = deferredResponse();
  const fetchImpl = vi
    .fn<typeof fetch>()
    .mockResolvedValueOnce(ticket())
    .mockResolvedValueOnce(new Response(null, { status: 200 }))
    .mockImplementationOnce(() => final.promise);
  vi.stubGlobal('fetch', fetchImpl);
  const busy = vi.fn();
  await beginImage(busy);
  await chooseImage();
  await act(async () => button('취소').click());
  expect(fetchImpl.mock.calls[2]?.[1]?.signal?.aborted).toBe(true);
  expect(busy).toHaveBeenLastCalledWith(false);
  await act(async () => button('이미지').click());
  await act(async () => final.resolve(confirmed()));

  expect(addressOf().value).toBe('');
  expect(editor().innerHTML).toBe(typed);
  expect(value()).toBe(typed);
});

it('파일 입력의 Enter는 브라우저 파일 선택 동작을 그대로 두고 이미지 주소를 삽입하지 않는다', async () => {
  await beginImage();
  await changeText(addressOf(), 'https://cdn.example.test/existing.jpg');
  const command = vi.fn();
  Object.defineProperty(document, 'execCommand', { configurable: true, value: command });
  const bubbled = vi.fn();
  const enter = new KeyboardEvent('keydown', { key: 'Enter', bubbles: true, cancelable: true });
  const file = host.querySelector<HTMLInputElement>('input[type="file"]')!;
  document.body.addEventListener('keydown', bubbled);
  try {
    await act(async () => {
      file.focus();
      file.dispatchEvent(enter);
    });
  } finally {
    document.body.removeEventListener('keydown', bubbled);
  }

  expect(enter.defaultPrevented).toBe(false);
  expect(bubbled).not.toHaveBeenCalled();
  expect(command).not.toHaveBeenCalled();
  expect(value()).toBe(typed);
});

it('발급 401은 로그인 안내를 표시하고 설명과 대체 텍스트를 보존한다', async () => {
  const fetchImpl = vi.fn<typeof fetch>().mockResolvedValueOnce(envelope(401, null, 'AUTH_001'));
  vi.stubGlobal('fetch', fetchImpl);
  await beginImage();
  await chooseImage();

  expect(fetchImpl).toHaveBeenCalledTimes(1);
  expect(host.textContent).toContain('로그인이 만료되어 이미지를 올리지 못했습니다.');
  expect(host.textContent).not.toContain('권한이 없어 처리하지 못했습니다.');
  expect(altOf().value).toBe('합성 사진');
  expect(value()).toBe(typed);
});
