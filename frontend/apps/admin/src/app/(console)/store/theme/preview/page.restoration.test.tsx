// @vitest-environment jsdom
import { errorEnvelope } from '@cf/api-client';
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { StoreThemePreview } from '@/components/store/StoreThemePreview';
import { restoreThemeDraft } from '@/lib/store-theme/preview';

const THEME = '/api/v1/admin/store/theme';
const HISTORY = `${THEME}/history`;
const RESTORATION = `${HISTORY}/1/restoration`;
const OPEN_HISTORY = '게시 이력 보기';
const RESTORE = '게시 번호 1 초안으로 복원';
const CONFIRM = '복원 확인';
const RELOAD = '최신 초안 다시 불러오기';

const NEUTRAL = {
  '--cf-color-bg': '#ffffff',
  '--cf-color-fg': '#1b1b1b',
  '--cf-color-muted': '#f0f0f0',
  '--cf-color-muted-fg': '#505050',
  '--cf-color-border': '#767676',
  '--cf-color-primary': '#252525',
  '--cf-color-primary-fg': '#ffffff',
  '--cf-color-danger': '#a02020',
  '--cf-color-accent': '#e3e3e3',
  '--cf-color-accent-fg': '#1b1b1b',
} as const;
const NAVY = { ...NEUTRAL, '--cf-color-bg': '#f8fafc', '--cf-color-primary': '#173859' };
const SNAPSHOT = { ...NEUTRAL, '--cf-font-sans': 'Arial, sans-serif' };
const INITIAL = {
  version: 4,
  publishedRevision: 2,
  draft: NAVY,
  colorPresets: { neutral: NEUTRAL, navy: NAVY },
  fontPresets: { '--cf-font-sans': { arial: 'Arial, sans-serif' } },
};
const RESTORED = { ...INITIAL, version: 5, draft: SNAPSHOT };

const entry = (revision: number, tokens = SNAPSHOT) => ({
  revision,
  tokens,
  publishedBy: '1234567890123456789',
  publishedAt: '2026-12-06T08:00:00.123456Z',
});
const snapshot = entry(1);
const history = (contents = [snapshot], page = 0, totalElements = contents.length) => ({
  contents,
  page,
  size: 20,
  totalElements,
  totalPages: Math.ceil(totalElements / 20),
});
const success = (dataBody: unknown) => Response.json({ dataHeader: { success: true }, dataBody });
const failure = (status: number, code: string) =>
  Response.json(errorEnvelope(code, '요청 실패'), { status });

const fetchTheme = vi.fn<typeof fetch>();
let container: HTMLDivElement;
let root: Root;

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

class ResizeObserverStub {
  observe() {}
  disconnect() {}
}

beforeEach(() => {
  vi.stubGlobal('fetch', fetchTheme);
  vi.stubGlobal('ResizeObserver', ResizeObserverStub);
  fetchTheme.mockReset();
  container = document.createElement('div');
  document.body.append(container);
  root = createRoot(container);
});

afterEach(() => {
  act(() => root.unmount());
  container.remove();
  vi.unstubAllGlobals();
});

const text = () => container.textContent ?? '';
const frame = () => container.querySelector('iframe')?.srcdoc;
const revision = (label: string) =>
  [...container.querySelectorAll('dt')].find((term) => term.textContent === label)
    ?.nextElementSibling?.textContent;
const findButton = (label: string) =>
  [...container.querySelectorAll('button')].find((item) => item.textContent === label);

function button(label: string) {
  const match = findButton(label);
  if (!match) throw new Error(`버튼 없음: ${label}`);
  return match;
}

const click = (label: string) => act(async () => button(label).click());
const render = () => act(async () => root.render(<StoreThemePreview canSaveDraft />));
const requests = () => fetchTheme.mock.calls.map(([url, options]) => [options?.method, url]);

function expectPost(call: number, version: number) {
  expect(fetchTheme).toHaveBeenNthCalledWith(
    call,
    RESTORATION,
    expect.objectContaining({
      method: 'POST',
      credentials: 'same-origin',
      body: JSON.stringify({ expectedVersion: version }),
    }),
  );
}

function expectGet(url: string) {
  expect(fetchTheme).toHaveBeenLastCalledWith(
    url,
    expect.objectContaining({ method: 'GET', cache: 'no-store', credentials: 'same-origin' }),
  );
}

async function openRestorableHistory(detail = INITIAL) {
  fetchTheme.mockResolvedValueOnce(success(detail)).mockResolvedValueOnce(success(history()));
  await render();
  await click(OPEN_HISTORY);
  await click(RESTORE);
}

describe('스토어 테마 게시 이력', () => {
  it('요청한 20개 단위의 이력만 읽고 이전·다음 페이지로 이동한다', async () => {
    const pageZero = history(
      Array.from({ length: 20 }, (_, index) => entry(21 - index)),
      0,
      21,
    );
    fetchTheme
      .mockResolvedValueOnce(success({ ...INITIAL, publishedRevision: 21 }))
      .mockResolvedValueOnce(success(pageZero))
      .mockResolvedValueOnce(success(history([snapshot], 1, 21)))
      .mockResolvedValueOnce(success(pageZero));
    await render();
    expect(requests()).toEqual([['GET', THEME]]);
    await click(OPEN_HISTORY);
    expectGet(`${HISTORY}?page=0&size=20`);
    expect(button('이전 페이지').disabled).toBe(true);
    expect(findButton(RESTORE)).toBeUndefined();
    expect(text()).toContain('현재 게시 중');
    expect(text()).not.toContain(snapshot.publishedBy);

    await click('다음 페이지');
    expectGet(`${HISTORY}?page=1&size=20`);
    expect(button('다음 페이지').disabled).toBe(true);
    expect(button(RESTORE).disabled).toBe(false);
    expect(document.activeElement).toBe(button(RESTORE).closest('section'));
    expect(
      button('이전 페이지').compareDocumentPosition(button(RESTORE)) &
        Node.DOCUMENT_POSITION_FOLLOWING,
    ).toBeTruthy();
    expect(container.querySelector('time')?.dateTime).toBe('2026-12-06T08:00:00Z');
    await click('이전 페이지');
    expectGet(`${HISTORY}?page=0&size=20`);
  });

  it('열어 둔 이력에서 새 게시를 안내하고 명시적으로 새 목록을 읽는다', async () => {
    const entries = [entry(2), snapshot];
    fetchTheme
      .mockResolvedValueOnce(success(INITIAL))
      .mockResolvedValueOnce(success(history(entries)))
      .mockResolvedValueOnce(success({ ...INITIAL, version: 5, publishedRevision: 3 }))
      .mockResolvedValueOnce(success(history([entry(3), ...entries])));
    await render();
    await click(OPEN_HISTORY);
    expect(button('게시 번호 2 초안으로 복원').closest('li')?.textContent).toContain(
      '현재 게시 중',
    );

    await click('테마 게시');
    await click('게시 확인');
    expect(text()).toContain('게시 번호가 변경되었습니다. 마지막으로 불러온 이력입니다.');
    expect(findButton('게시 번호 3 초안으로 복원')).toBeUndefined();
    expect(fetchTheme).toHaveBeenCalledTimes(3);
    await click('게시 이력 다시 불러오기');
    expectGet(`${HISTORY}?page=0&size=20`);
    expect(text()).not.toContain('마지막으로 불러온 이력입니다.');
    expect(button('게시 번호 3 초안으로 복원').closest('li')?.textContent).toContain(
      '현재 게시 중',
    );
  });

  it('게시 이력이 없으면 빈 상태를 보여 준다', async () => {
    fetchTheme
      .mockResolvedValueOnce(
        success({ ...INITIAL, version: null, draft: {}, publishedRevision: null }),
      )
      .mockResolvedValueOnce(success(history([])));
    await render();
    await click(OPEN_HISTORY);
    expect(text()).toContain('게시 이력이 없습니다.');
    expect(findButton(RESTORE)).toBeUndefined();
  });

  it.each([
    ['잘못된 페이지', { ...history(), page: 1 }],
    ['잘못된 페이지 크기', { ...history(), size: 50 }],
    ['중복 게시 번호', history([snapshot, snapshot])],
    ['잘못된 게시 번호', history([entry(0)])],
    ['허용되지 않은 토큰', history([entry(1, { ...SNAPSHOT, '--cf-font-sans': 'url(invalid)' })])],
    ['잘못된 일시', history([{ ...snapshot, publishedAt: '2026-02-30T08:00:00Z' }])],
  ])('%s를 받은 이력은 복원을 열지 않는다', async (_label, body) => {
    fetchTheme.mockResolvedValueOnce(success(INITIAL)).mockResolvedValueOnce(success(body));
    await render();
    await click(OPEN_HISTORY);
    expect(text()).toContain('게시 이력 응답 형식이 올바르지 않습니다.');
    expect(findButton(RESTORE)).toBeUndefined();
  });

  it.each([
    [401, 'SECURITY_001', '로그인이 만료되었습니다.'],
    [403, 'SECURITY_005', '이 기능을 사용할 권한이 없습니다.'],
  ])('이력 조회 %s를 안내하고 미리보기를 보존한다', async (status, code, notice) => {
    fetchTheme.mockResolvedValueOnce(success(INITIAL)).mockResolvedValueOnce(failure(status, code));
    await render();
    const before = frame();
    await click(OPEN_HISTORY);
    expect(frame()).toBe(before);
    expect(text()).toContain(notice);
    expect(findButton(RESTORE)).toBeUndefined();
  });
});

describe('스토어 테마를 초안으로 복원', () => {
  it('게시 번호와 버전을 확인하고 초안만 한 번 복원하며 중복 복원을 차단한다', async () => {
    const detail = { ...INITIAL, version: 0 };
    await openRestorableHistory(detail);
    const panel = button(RESTORE).closest('section');
    expect(text()).toContain('게시 번호 1 → 초안 버전 0 복원 확인');
    expect(document.activeElement).toBe(button('취소'));
    expect(fetchTheme).toHaveBeenCalledTimes(2);
    await click('취소');
    expect(document.activeElement).toBe(button(RESTORE));
    await click(RESTORE);
    await click('중립');
    expect(findButton(CONFIRM)).toBeUndefined();
    await click(RESTORE);
    expect(text()).toContain('저장하지 않은 미리보기 선택도 교체됩니다.');
    const before = frame();

    let finish: (response: Response) => void = () => {};
    fetchTheme.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finish = resolve;
        }),
    );
    const confirm = button(CONFIRM);
    await act(async () => {
      confirm.click();
      confirm.click();
    });
    expectPost(3, 0);
    expect(document.activeElement).toBe(panel);
    for (const label of [RESTORE, '초안 저장', '테마 게시']) {
      expect(button(label).disabled).toBe(true);
    }
    await act(async () => finish(success({ ...RESTORED, version: 1 })));
    expect(text()).toContain('게시 번호 1의 테마를 초안으로 복원했습니다.');
    expect(revision('초안 버전')).toBe('1');
    expect(revision('게시 번호')).toBe('2');
    expect(frame()).not.toBe(before);
    expect(frame()).toContain('Arial, sans-serif');
    expect(button(RESTORE).disabled).toBe(true);
    await click(RESTORE);
    expect(requests()).toEqual([
      ['GET', THEME],
      ['GET', `${HISTORY}?page=0&size=20`],
      ['POST', RESTORATION],
    ]);
  });

  it('충돌 시 미리보기를 유지하고 갱신된 버전으로 복원을 다시 확인한다', async () => {
    await openRestorableHistory();
    const before = frame();
    fetchTheme
      .mockResolvedValueOnce(failure(409, 'STORE_THEME_001'))
      .mockResolvedValueOnce(
        success({ ...INITIAL, version: 8, publishedRevision: 3, draft: NEUTRAL }),
      );
    await click(CONFIRM);
    expectPost(3, 4);
    expectGet(THEME);
    expect(text()).toContain('복원할 초안 상태가 변경되었습니다. 최신 상태를 불러왔습니다.');
    expect(frame()).toBe(before);
    expect(findButton(CONFIRM)).toBeUndefined();
    expect(fetchTheme).toHaveBeenCalledTimes(4);
    await click('최신 초안으로 미리보기');
    expect(document.activeElement).toBe(button(RESTORE).closest('section'));
    expect(frame()).not.toBe(before);

    await click(RESTORE);
    expect(text()).toContain('게시 번호 1 → 초안 버전 8 복원 확인');
    fetchTheme.mockResolvedValueOnce(success({ ...RESTORED, version: 9, publishedRevision: 3 }));
    await click(CONFIRM);
    expectPost(5, 8);
    expect(revision('게시 번호')).toBe('3');
  });

  it('충돌 뒤 게시 번호가 불명확하면 최신 상세를 확인할 때까지 쓰기를 막는다', async () => {
    await openRestorableHistory();
    const before = frame();
    fetchTheme
      .mockResolvedValueOnce(failure(409, 'STORE_THEME_001'))
      .mockResolvedValueOnce(success({ ...RESTORED, publishedRevision: undefined }));
    await click(CONFIRM);
    expectGet(THEME);
    expect(button(RELOAD)).toBeDefined();
    for (const label of [RESTORE, '초안 저장', '테마 게시']) {
      expect(button(label).disabled).toBe(true);
    }
    expect(frame()).toBe(before);
  });

  it.each([
    ['게시 번호가 바뀐 응답', { ...RESTORED, publishedRevision: 3 }],
    ['선택과 다른 초안 응답', { ...RESTORED, draft: NAVY }],
    ['다른 초안에 버전 증가가 없는 응답', { ...RESTORED, version: INITIAL.version }],
  ])('%s를 받고 명시적인 최신 상세 조회를 기다린다', async (_label, response) => {
    await openRestorableHistory();
    const before = frame();
    fetchTheme.mockResolvedValueOnce(success(response));
    await click(CONFIRM);
    expect(text()).toContain('초안 복원 결과를 확인하지 못했습니다.');
    expect(fetchTheme).toHaveBeenCalledTimes(3);
    expect(frame()).toBe(before);
    expect(revision('게시 번호')).toBe('2');
    expect(button(RESTORE).disabled).toBe(true);
    fetchTheme.mockResolvedValueOnce(success(RESTORED));
    await click(RELOAD);
    expectGet(THEME);
    expect(document.activeElement).toBe(button(RESTORE).closest('section'));
    expect(button(RESTORE).disabled).toBe(true);
    expect(frame()).toBe(before);
    await click('최신 초안으로 미리보기');
    expect(frame()).toContain('Arial, sans-serif');
  });

  it.each([
    [401, 'SECURITY_001', '로그인이 만료되어 복원하지 못했습니다.'],
    [403, 'SECURITY_005', '이 기능을 사용할 권한이 없습니다.'],
    [404, 'STORE_THEME_004', '해당 게시 이력이 없습니다.'],
  ])('복원 %s를 안내하고 미리보기를 보존한다', async (status, code, notice) => {
    await openRestorableHistory();
    const before = frame();
    fetchTheme.mockResolvedValueOnce(failure(status, code));
    await click(CONFIRM);
    expect(text()).toContain(notice);
    expect(frame()).toBe(before);
    expect(fetchTheme).toHaveBeenCalledTimes(3);
  });

  it('같은 토큰을 복원한 서버 응답이 버전을 유지하는 계약을 읽는다', async () => {
    fetchTheme.mockResolvedValueOnce(success(RESTORED));
    const result = await restoreThemeDraft(
      {
        revision: 1,
        expectedVersion: RESTORED.version,
        publishedRevision: RESTORED.publishedRevision,
        tokens: SNAPSHOT,
        matchesDraft: true,
      },
      new AbortController().signal,
    );
    expect(result).toMatchObject({ kind: 'restored', detail: { version: RESTORED.version } });
  });
});
