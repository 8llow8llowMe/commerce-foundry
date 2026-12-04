// @vitest-environment jsdom

import { sanitizeProductHtml } from '@cf/sanitize';
import { act, useState } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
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

function Form({ raw }: { raw: string }) {
  const [value, setValue] = useState(raw);
  return (
    <>
      <ProductDescriptionEditor
        initialHtml={sanitizeProductHtml(raw)}
        value={value}
        onChange={setValue}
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
