// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { LOAD_FAILED, SAVE_FAILED } from '@/lib/api-errors';
import {
  FIRST_PUBLICATION_CONFIRM,
  PUBLICATION_CHECK_FAILED,
  PUBLICATION_TARGET_CHANGED,
} from '@/lib/display/publication';
import { section } from '@/lib/display/test-fixtures';
import { DISPLAY_SECTIONS_PATH, type DisplaySectionAdmin } from '@/lib/display/types';
import { DisplayManager } from './DisplayManager';

const { apiFetch } = vi.hoisted(() => ({ apiFetch: vi.fn() }));
vi.mock('@cf/api-client', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@cf/api-client')>()),
  apiFetch,
}));
vi.mock('next/navigation', () => ({ useRouter: () => ({ replace: vi.fn() }) }));

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

let container: HTMLDivElement;
let root: Root;

const defaultMessage = '저장된 전시 기준으로 기본 메인 화면을 표시합니다.';
const customMessage = '저장된 전시 기준으로 운영자 구성의 메인 화면을 표시합니다.';
const hidden = () => section('STORY', { visible: false }, 'HIDDEN');
const live = (overrides: Partial<DisplaySectionAdmin> = {}) =>
  section('STORY', { visible: true, ...overrides });
const list = (...items: DisplaySectionAdmin[]) => ({ sections: items });
const writes = () =>
  apiFetch.mock.calls.filter(([, init]) => init?.method === 'POST' || init?.method === 'PUT');
const button = (label: string) =>
  [...container.querySelectorAll('button')].find((item) => item.textContent === label)!;
const rowButton = (label: string) =>
  container.querySelector<HTMLElement>(`[aria-label="${label}"]`)!;
const click = (target: HTMLElement) => act(async () => target.click());
const form = () => container.querySelector('form')!;
const submit = () =>
  act(async () => {
    form().dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
  });
const show = () => click(form().querySelector<HTMLInputElement>('input[type="checkbox"]')!);
const typeTitle = (value: string) =>
  act(async () => {
    const input = form().querySelector<HTMLInputElement>('input:not([type])')!;
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(input, value);
    input.dispatchEvent(new Event('input', { bubbles: true }));
  });
const render = async (...items: DisplaySectionAdmin[]) => {
  apiFetch.mockResolvedValueOnce(list(...items));
  await act(async () => root.render(<DisplayManager previewOrigin={null} />));
};

beforeEach(() => {
  container = document.createElement('div');
  document.body.append(container);
  root = createRoot(container);
  apiFetch.mockReset();
  vi.spyOn(window, 'confirm').mockReturnValue(false);
  vi.stubGlobal('CSS', { ...globalThis.CSS, escape: (value: string) => value });
});

afterEach(async () => {
  await act(async () => root.unmount());
  container.remove();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

describe('메인 전시 첫 노출 저장', () => {
  it('새 스토리의 첫 노출을 취소하면 저장하지 않고 편집 상태를 유지한다', async () => {
    await render();
    await click(button('스토리 추가'));
    await typeTitle('첫 전시');
    await show();
    apiFetch.mockResolvedValueOnce(list());

    await submit();

    expect(window.confirm).toHaveBeenCalledExactlyOnceWith(FIRST_PUBLICATION_CONFIRM);
    expect(writes()).toEqual([]);
    expect(form().querySelector<HTMLInputElement>('input:not([type])')?.value).toBe('첫 전시');
    expect(container.textContent).toContain(defaultMessage);
  });

  it('확인하면 기존 POST로 만들고 서버 응답과 재조회에 맞춰 상태를 바꾼다', async () => {
    await render();
    await click(button('스토리 추가'));
    await typeTitle('첫 전시');
    await show();
    vi.mocked(window.confirm).mockReturnValue(true);
    const saved = live({ title: '첫 전시' });
    apiFetch
      .mockResolvedValueOnce(list())
      .mockResolvedValueOnce(saved)
      .mockResolvedValueOnce(list(saved));

    await submit();

    expect(window.confirm).toHaveBeenCalledExactlyOnceWith(FIRST_PUBLICATION_CONFIRM);
    expect(writes()).toEqual([
      [
        DISPLAY_SECTIONS_PATH,
        expect.objectContaining({
          method: 'POST',
          json: expect.objectContaining({ title: '첫 전시', visible: true }),
        }),
      ],
    ]);
    expect(apiFetch).toHaveBeenLastCalledWith(DISPLAY_SECTIONS_PATH, { cache: 'no-store' });
    expect(container.textContent).toContain(customMessage);
  });

  it('빈 스토리는 만들 때 확인하지 않고, 내용을 채워 노출할 때 확인한다', async () => {
    await render();
    await click(button('스토리 추가'));
    await show();
    const blank = live({ title: null, body: null, items: [] });
    apiFetch.mockResolvedValueOnce(blank).mockResolvedValueOnce(list(blank));
    await submit();
    expect(window.confirm).not.toHaveBeenCalled();
    expect(writes()).toHaveLength(1);
    expect(container.textContent).toContain(defaultMessage);

    await click(rowButton('스토리 (제목 없음) 수정'));
    await typeTitle('첫 전시');
    apiFetch.mockResolvedValueOnce(list(blank));
    await submit();

    expect(window.confirm).toHaveBeenCalledExactlyOnceWith(FIRST_PUBLICATION_CONFIRM);
    expect(writes()).toHaveLength(1);
  });

  it('동시에 다른 섹션이 노출된 조회를 받으면 확인 없이 기존 PUT을 쓴다', async () => {
    const target = hidden();
    await render(target);
    const concurrent = live({ sectionId: '410', title: '새 전시' });
    apiFetch.mockResolvedValueOnce(list(target, concurrent)).mockResolvedValueOnce(live());

    await click(rowButton('샘플 제목 메인에 노출'));

    expect(window.confirm).not.toHaveBeenCalled();
    expect(writes()).toEqual([
      [`${DISPLAY_SECTIONS_PATH}/${target.sectionId}`, expect.objectContaining({ method: 'PUT' })],
    ]);
    expect(container.textContent).toContain(customMessage);
  });

  it('노출 스위치의 첫 노출도 확인하고 취소하면 PUT을 보내지 않는다', async () => {
    const target = hidden();
    await render(target);
    apiFetch.mockResolvedValueOnce(list(target));

    await click(rowButton('샘플 제목 메인에 노출'));

    expect(window.confirm).toHaveBeenCalledExactlyOnceWith(FIRST_PUBLICATION_CONFIRM);
    expect(writes()).toEqual([]);
    expect(container.textContent).toContain(defaultMessage);
  });

  it('예약 섹션은 지금 노출하지 않아 확인 없이 기존 PUT으로 저장한다', async () => {
    const target = { ...hidden(), startAt: '2099-01-01T00:00:00Z' };
    await render(target);
    apiFetch.mockResolvedValueOnce(section('STORY', { ...target, visible: true }, 'SCHEDULED'));

    await click(rowButton('샘플 제목 메인에 노출'));

    expect(window.confirm).not.toHaveBeenCalled();
    expect(apiFetch).toHaveBeenCalledTimes(2);
    expect(writes()).toHaveLength(1);
    expect(container.textContent).toContain(defaultMessage);
  });

  it('필수 미디어가 없는 히어로 입력은 조회나 확인을 시작하지 않는다', async () => {
    await render();
    await click(button('히어로 추가'));
    await show();
    await submit();

    expect(window.confirm).not.toHaveBeenCalled();
    expect(apiFetch).toHaveBeenCalledTimes(1);
    expect(writes()).toEqual([]);
  });

  it('첫 조회가 잘못된 목록을 받으면 기본 화면으로 단정하지 않고 조회 오류를 표시한다', async () => {
    apiFetch.mockResolvedValueOnce({ sections: [null] });
    await act(async () => root.render(<DisplayManager previewOrigin={null} />));
    expect(container.textContent).toContain(LOAD_FAILED);
    expect(container.textContent).not.toContain(defaultMessage);
  });

  it('최신 조회의 일부 행이 잘못되면 저장하지 않고 현재 편집을 유지한다', async () => {
    await render(hidden());
    await click(rowButton('샘플 제목 수정'));
    await typeTitle('편집 중');
    await show();
    apiFetch.mockResolvedValueOnce({ sections: [live({ sectionId: '999' }), null] });

    await submit();

    expect(window.confirm).not.toHaveBeenCalled();
    expect(writes()).toEqual([]);
    expect(form().textContent).toContain(PUBLICATION_CHECK_FAILED);
    expect(form().querySelector<HTMLInputElement>('input:not([type])')?.value).toBe('편집 중');
  });

  it('최신 조회가 실패하면 저장하지 않고 폼에 안내한다', async () => {
    await render(hidden());
    await click(rowButton('샘플 제목 수정'));
    await show();
    apiFetch.mockRejectedValueOnce(new Error('read failure'));

    await submit();

    expect(window.confirm).not.toHaveBeenCalled();
    expect(writes()).toEqual([]);
    expect(form().textContent).toContain(PUBLICATION_CHECK_FAILED);
  });

  it('동시 편집한 대상의 새 값은 덮어쓰지 않고 입력을 유지한다', async () => {
    const target = hidden();
    await render(target);
    await click(rowButton('샘플 제목 수정'));
    await typeTitle('편집 중');
    await show();
    apiFetch.mockResolvedValueOnce(list({ ...target, title: '동시 변경' }));

    await submit();

    expect(window.confirm).not.toHaveBeenCalled();
    expect(writes()).toEqual([]);
    expect(form().textContent).toContain(PUBLICATION_TARGET_CHANGED);
    expect(form().querySelector<HTMLInputElement>('input:not([type])')?.value).toBe('편집 중');
  });

  it('확인한 수정의 저장이 실패하면 오류와 저장 전 메인 상태를 유지한다', async () => {
    const target = hidden();
    await render(target);
    await click(rowButton('샘플 제목 수정'));
    await show();
    vi.mocked(window.confirm).mockReturnValue(true);
    apiFetch.mockResolvedValueOnce(list(target)).mockRejectedValueOnce(new Error('write failure'));

    await submit();

    expect(window.confirm).toHaveBeenCalledExactlyOnceWith(FIRST_PUBLICATION_CONFIRM);
    expect(writes()).toEqual([
      [`${DISPLAY_SECTIONS_PATH}/${target.sectionId}`, expect.objectContaining({ method: 'PUT' })],
    ]);
    expect(form().textContent).toContain(SAVE_FAILED);
    expect(container.textContent).toContain(defaultMessage);
    expect(container.textContent).not.toContain(customMessage);
  });
});
