// @vitest-environment jsdom
import { errorEnvelope } from '@cf/api-client';
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { RouteGate } from '@/components/RouteGate';
import { StoreThemePreview } from '@/components/store/StoreThemePreview';
import { permissionsOf, type OperatorRole } from '@/lib/auth/permissions';
import { themeDraftSaveAccess } from '@/lib/store-theme/draft-access';
import StoreThemePreviewPage from './page';

const { cookies, replace } = vi.hoisted(() => ({ cookies: vi.fn(), replace: vi.fn() }));
vi.mock('next/headers', () => ({ cookies }));
vi.mock('next/navigation', () => ({
  usePathname: () => window.location.pathname,
  useRouter: () => ({ replace }),
}));

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const ROUTE = '/store/theme/preview';
const THEME = '/api/v1/admin/store/theme';
const PUBLICATION = `${THEME}/publication`;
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
};
const NAVY = { ...NEUTRAL, '--cf-color-bg': '#f8fafc', '--cf-color-primary': '#173859' };
const FIRST_DRAFT = {
  colorPresets: { navy: NAVY, neutral: NEUTRAL },
  fontPresets: { '--cf-font-sans': { arial: 'Arial, sans-serif' } },
  draft: NEUTRAL,
  version: 0,
  publishedRevision: null as number | null,
};
const FIRST_PUBLISHED = { ...FIRST_DRAFT, version: 1, publishedRevision: 1 };

const fetchTheme = vi.fn<typeof fetch>();
const success = (dataBody: unknown) => Response.json({ dataHeader: { success: true }, dataBody });
const failure = (status: number, code: string) =>
  Response.json(errorEnvelope(code, '요청 실패'), { status });
const methods = () => fetchTheme.mock.calls.map(([, request]) => request?.method);
const text = () => container.textContent ?? '';
const frame = () => container.querySelector('iframe')?.srcdoc;
const revision = (label: string) =>
  [...container.querySelectorAll('dt')].find((term) => term.textContent === label)
    ?.nextElementSibling?.textContent;

let container: HTMLDivElement;
let root: Root;

class ResizeObserverStub {
  observe() {}
  disconnect() {}
}

beforeEach(() => {
  vi.stubGlobal('fetch', fetchTheme);
  vi.stubGlobal('ResizeObserver', ResizeObserverStub);
  fetchTheme.mockReset();
  cookies.mockReset();
  replace.mockReset();
  window.history.replaceState(null, '', ROUTE);
  container = document.createElement('div');
  document.body.append(container);
  root = createRoot(container);
});

afterEach(() => {
  act(() => root.unmount());
  container.remove();
  vi.unstubAllGlobals();
});

async function render(role: OperatorRole | null = 'ADMIN', enabled = true) {
  const token = role === null ? undefined : `header.${btoa(JSON.stringify({ role }))}.signature`;
  cookies.mockResolvedValue({ get: () => (token ? { value: token } : undefined) });
  const page = enabled ? (
    <StoreThemePreview canSaveDraft={await themeDraftSaveAccess(true)} />
  ) : (
    await StoreThemePreviewPage()
  );
  await act(async () => {
    root.render(
      <RouteGate permissions={permissionsOf(role)} role={role}>
        {page}
      </RouteGate>,
    );
  });
}

function findButton(label: string) {
  return [...container.querySelectorAll('button')].find((item) => item.textContent === label);
}

function button(label: string) {
  const item = findButton(label);
  if (!item) throw new Error(`버튼 없음: ${label}`);
  return item;
}

const click = (label: string) => act(async () => button(label).click());

async function selectFont(value: string) {
  const select = container.querySelector('select')!;
  await act(async () => {
    select.value = value;
    select.dispatchEvent(new Event('change', { bubbles: true }));
  });
}

async function publish() {
  await click('테마 게시');
  await click('게시 확인');
}

function expectPost(call: number, version: number) {
  expect(fetchTheme).toHaveBeenNthCalledWith(
    call,
    PUBLICATION,
    expect.objectContaining({
      method: 'POST',
      credentials: 'same-origin',
      body: JSON.stringify({ expectedVersion: version }),
    }),
  );
}

function expectReload() {
  expect(fetchTheme).toHaveBeenLastCalledWith(
    THEME,
    expect.objectContaining({ method: 'GET', cache: 'no-store' }),
  );
}

function deferredResponse() {
  let resolve!: (response: Response) => void;
  const promise = new Promise<Response>((done) => {
    resolve = done;
  });
  return { promise, resolve };
}

describe('스토어 테마 게시 접근과 확인', () => {
  it.each(['ADMIN', 'OWNER'] as const)(
    '기본 페이지에서는 %s도 테마를 게시할 수 없다',
    async (role) => {
      window.history.replaceState(null, '', `${ROUTE}?themeDraftSaveEnabled=true`);
      fetchTheme.mockResolvedValueOnce(success(FIRST_DRAFT));
      await render(role, false);
      expect(cookies).not.toHaveBeenCalled();
      expect(findButton('테마 게시')).toBeUndefined();
      expect(findButton('게시 이력 보기')).toBeUndefined();
      await click('네이비');
      expect(methods()).toEqual(['GET']);
    },
  );

  it.each(['MANAGER', 'STAFF'] as const)(
    '%s는 활성 페이지를 주소로 열어도 게시할 수 없다',
    async (role) => {
      await render(role);
      expect(text()).toContain('권한이 없습니다');
      expect(findButton('테마 게시')).toBeUndefined();
      expect(findButton('게시 이력 보기')).toBeUndefined();
      expect(methods()).toEqual([]);
    },
  );

  it('쿠키에 확인할 운영자 역할이 없으면 조회 성공 응답에도 게시 화면을 열지 않는다', async () => {
    fetchTheme.mockResolvedValueOnce(success(FIRST_DRAFT));
    await render(null);
    expect(frame()).toBeDefined();
    expect(findButton('테마 게시')).toBeUndefined();
    expect(findButton('게시 이력 보기')).toBeUndefined();
    expect(methods()).toEqual(['GET']);
  });

  it.each(['ADMIN', 'OWNER'] as const)(
    '%s가 저장된 버전 0을 확인하면 첫 게시를 보낸다',
    async (role) => {
      fetchTheme
        .mockResolvedValueOnce(success(FIRST_DRAFT))
        .mockResolvedValueOnce(success(FIRST_PUBLISHED));
      await render(role);
      const preview = frame();
      await click('테마 게시');
      expect(text()).toContain('초안 버전 0 게시 확인');
      expect(text()).toContain('이 버전의 저장된 색상과 글꼴을 스토어에 공개합니다.');
      expect(methods()).toEqual(['GET']);

      await click('게시 확인');
      expectPost(2, 0);
      expect(revision('초안 버전')).toBe('1');
      expect(revision('게시 번호')).toBe('1');
      expect(text()).toContain('테마를 게시했습니다.');
      expect(frame()).toBe(preview);
      expect(button('테마 게시').disabled).toBe(true);
      expect(findButton('게시 확인')).toBeUndefined();
      expect(methods()).toEqual(['GET', 'POST']);
    },
  );

  it('취소하거나 선택을 바꾸면 현재 버전에 대한 게시 확인을 다시 열어야 한다', async () => {
    fetchTheme
      .mockResolvedValueOnce(success(FIRST_DRAFT))
      .mockResolvedValueOnce(success(FIRST_PUBLISHED));
    await render();
    await click('테마 게시');
    await click('취소');
    expect(findButton('게시 확인')).toBeUndefined();
    await click('테마 게시');
    await click('네이비');
    expect(findButton('게시 확인')).toBeUndefined();
    expect(button('테마 게시').disabled).toBe(true);
    await click('저장된 초안');
    expect(findButton('게시 확인')).toBeUndefined();
    expect(methods()).toEqual(['GET']);
    await publish();
    expectPost(2, 0);
  });

  it('게시 확인을 열거나 닫을 때 다음 조작 위치에 포커스를 둔다', async () => {
    fetchTheme
      .mockResolvedValueOnce(success(FIRST_DRAFT))
      .mockResolvedValueOnce(success(FIRST_PUBLISHED));
    await render();
    const trigger = button('테마 게시');
    trigger.focus();
    await click('테마 게시');
    expect(document.activeElement).toBe(button('취소'));
    expect(button('취소').nextElementSibling).toBe(button('게시 확인'));
    await click('취소');
    expect(document.activeElement).toBe(trigger);
    expect(methods()).toEqual(['GET']);

    await click('테마 게시');
    button('게시 확인').focus();
    await click('게시 확인');
    expect(document.activeElement).toBe(trigger.closest('section'));
    expect(methods()).toEqual(['GET', 'POST']);
  });

  it('색상과 글꼴이 저장된 토큰과 일치할 때만 게시할 수 있다', async () => {
    const draft = { ...NEUTRAL, '--cf-color-bg': '#FFFFFF', '--cf-font-sans': 'Arial, sans-serif' };
    fetchTheme.mockResolvedValueOnce(success({ ...FIRST_DRAFT, draft }));
    await render();
    expect(button('테마 게시').disabled).toBe(false);
    await click('중립');
    await selectFont('arial');
    expect(button('테마 게시').disabled).toBe(false);
    await selectFont('default');
    expect(button('테마 게시').disabled).toBe(true);
    await click('테마 게시');
    await selectFont('arial');
    await click('네이비');
    expect(button('테마 게시').disabled).toBe(true);
    expect(text()).toContain('현재 미리보기를 게시하려면 먼저 초안으로 저장해 주세요.');
    await click('테마 게시');
    expect(methods()).toEqual(['GET']);
  });

  it.each([
    ['미등록 초안', { version: null, draft: {} }],
    ['미확인 편집 버전', { version: undefined }],
    ['잘못된 편집 버전', { version: '0' }],
    ['편집 버전이 비어 있는 초안', { version: null }],
    ['빈 초안과 숫자 버전', { draft: {} }],
    ['미확인 게시 번호', { publishedRevision: undefined }],
    ['잘못된 게시 번호', { publishedRevision: 0 }],
    ['유효하지 않은 토큰', { draft: { '--cf-color-bg': '#ffffff' } }],
    ['대비가 낮은 토큰', { draft: { ...NEUTRAL, '--cf-color-danger': '#77767c' } }],
  ])('%s 상태에서는 게시하지 않는다', async (_, overrides) => {
    fetchTheme.mockResolvedValueOnce(success({ ...FIRST_DRAFT, ...overrides }));
    await render();
    const publishButton = findButton('테마 게시');
    if (publishButton) {
      expect(publishButton.disabled).toBe(true);
      await click('테마 게시');
    }
    expect(methods()).toEqual(['GET']);
    expect(findButton('게시 확인')).toBeUndefined();
  });
});

describe('스토어 테마 게시 요청과 결과', () => {
  it('저장·게시 요청은 서로 막고 응답 대기 중 연속 확인을 한 번만 보낸다', async () => {
    const save = deferredResponse();
    const post = deferredResponse();
    fetchTheme
      .mockResolvedValueOnce(success(FIRST_DRAFT))
      .mockReturnValueOnce(save.promise)
      .mockReturnValueOnce(post.promise);
    await render();
    await click('테마 게시');
    await act(async () => {
      const confirm = button('게시 확인');
      button('초안 저장').click();
      confirm.click();
    });
    expect(button('테마 게시').disabled).toBe(true);
    expect(methods()).toEqual(['GET', 'PUT']);
    await act(async () => save.resolve(success(FIRST_DRAFT)));
    expect(button('테마 게시').disabled).toBe(false);
    expect(findButton('게시 확인')).toBeUndefined();
    await click('테마 게시');
    await act(async () => {
      const confirm = button('게시 확인');
      const save = button('초안 저장');
      confirm.click();
      confirm.click();
      save.click();
    });
    expect(button('초안 저장').disabled).toBe(true);
    expect(button('테마 게시').disabled).toBe(true);
    expect(methods()).toEqual(['GET', 'PUT', 'POST']);
    await act(async () => post.resolve(success(FIRST_PUBLISHED)));
    expect(button('초안 저장').disabled).toBe(false);
    expect(button('테마 게시').disabled).toBe(true);
  });

  it('서버가 기존 게시본과 같다고 응답하면 번호를 유지하고 같은 버전의 재게시를 막는다', async () => {
    const detail = { ...FIRST_DRAFT, version: 6, publishedRevision: 4 };
    fetchTheme.mockResolvedValueOnce(success(detail)).mockResolvedValueOnce(success(detail));
    await render();
    await publish();
    expectPost(2, 6);
    expect(text()).toContain('게시 상태가 유지되었습니다.');
    expect(text()).not.toContain('테마를 게시했습니다.');
    expect(revision('초안 버전')).toBe('6');
    expect(revision('게시 번호')).toBe('4');
    await click('네이비');
    await click('저장된 초안');
    expect(button('테마 게시').disabled).toBe(true);
    await click('테마 게시');
    expect(methods()).toEqual(['GET', 'POST']);
  });

  it.each([
    [401, '로그인이 만료되어 게시하지 못했습니다.'],
    [403, '이 기능을 사용할 권한이 없습니다.'],
  ])(
    '게시 응답 %s에 재로그인 또는 권한을 안내하고 미리보기 상태를 보존한다',
    async (status, notice) => {
      fetchTheme
        .mockResolvedValueOnce(success(FIRST_DRAFT))
        .mockResolvedValueOnce(failure(status, 'AUTH'));
      await render();
      const preview = frame();
      await publish();
      expect(text()).toContain(notice);
      expect(replace).not.toHaveBeenCalled();
      expect(revision('초안 버전')).toBe('0');
      expect(revision('게시 번호')).toBe('미게시');
      expect(frame()).toBe(preview);
      expect(methods()).toEqual(['GET', 'POST']);
      expect(findButton('게시 확인')).toBeUndefined();
    },
  );
});

describe('스토어 테마 게시 재확인', () => {
  it('409 뒤 현재 미리보기를 유지하고 최신 초안을 직접 열어 다시 확인할 수 있다', async () => {
    const latest = {
      ...FIRST_DRAFT,
      version: 7,
      publishedRevision: 3,
      draft: { ...NAVY, '--cf-font-sans': 'Arial, sans-serif' },
    };
    fetchTheme
      .mockResolvedValueOnce(success(FIRST_DRAFT))
      .mockResolvedValueOnce(failure(409, 'STORE_THEME_001'))
      .mockResolvedValueOnce(success(latest))
      .mockResolvedValueOnce(success({ ...latest, version: 8, publishedRevision: 4 }));
    await render();
    const preview = frame();
    await publish();
    expectReload();
    expect(methods()).toEqual(['GET', 'POST', 'GET']);
    expect(text()).toContain('현재 선택과 최신 초안이 다릅니다.');
    expect(revision('초안 버전')).toBe('7');
    expect(revision('게시 번호')).toBe('3');
    expect(frame()).toBe(preview);
    expect(button('테마 게시').disabled).toBe(true);

    button('최신 초안으로 미리보기').focus();
    await click('최신 초안으로 미리보기');
    expect(document.activeElement).toBe(button('테마 게시').closest('section'));
    expect(frame()).toContain('--cf-color-bg:#f8fafc;');
    expect(frame()).toContain('--cf-font-sans:Arial, sans-serif;');
    expect(text()).toContain('현재 선택과 최신 초안이 같습니다.');
    expect(findButton('게시 확인')).toBeUndefined();
    expect(methods()).toEqual(['GET', 'POST', 'GET']);
    await click('테마 게시');
    expect(text()).toContain('초안 버전 7 게시 확인');
    await click('게시 확인');
    expectPost(4, 7);
    expect(revision('초안 버전')).toBe('8');
    expect(revision('게시 번호')).toBe('4');
  });

  it('초안 없음 409 이후 최신 서버 상태를 표시하고 기존 미리보기와 게시를 구분한다', async () => {
    fetchTheme
      .mockResolvedValueOnce(success(FIRST_DRAFT))
      .mockResolvedValueOnce(failure(409, 'STORE_THEME_005'))
      .mockResolvedValueOnce(success({ ...FIRST_DRAFT, version: null, draft: {} }));
    await render();
    const preview = frame();
    await publish();
    expectReload();
    expect(methods()).toEqual(['GET', 'POST', 'GET']);
    expect(text()).toContain('서버에 저장된 초안이 없습니다.');
    expect(revision('초안 버전')).toBe('미등록');
    expect(revision('게시 번호')).toBe('미게시');
    expect(frame()).toBe(preview);
    expect(button('테마 게시').disabled).toBe(true);
    expect(findButton('최신 초안으로 미리보기')).toBeUndefined();
  });

  it('두 번째 충돌 뒤 원래 색상으로 돌아온 서버 초안을 현재 미리보기에 다시 적용할 수 있다', async () => {
    const changed = { ...FIRST_DRAFT, version: 1, draft: NAVY };
    const restored = { ...FIRST_DRAFT, version: 2 };
    fetchTheme
      .mockResolvedValueOnce(success(FIRST_DRAFT))
      .mockResolvedValueOnce(failure(409, 'STORE_THEME_001'))
      .mockResolvedValueOnce(success(changed))
      .mockResolvedValueOnce(failure(409, 'STORE_THEME_001'))
      .mockResolvedValueOnce(success(restored));
    await render();
    await publish();
    await click('네이비');
    await publish();
    expect(frame()).toContain('--cf-color-bg:#f8fafc;');
    expect(text()).toContain('현재 선택과 최신 초안이 다릅니다.');
    expect(button('테마 게시').disabled).toBe(true);
    await click('최신 초안으로 미리보기');
    expect(frame()).toContain('--cf-color-bg:#ffffff;');
    expect(text()).toContain('현재 선택과 최신 초안이 같습니다.');
    expect(findButton('최신 초안으로 미리보기')).toBeUndefined();
    expect(button('테마 게시').disabled).toBe(false);
    expect(methods()).toEqual(['GET', 'POST', 'GET', 'POST', 'GET']);
  });

  it.each([
    ['연결 유실', () => Promise.reject(new TypeError('offline'))],
    ['게이트웨이 오류', () => Promise.resolve(failure(502, 'GATEWAY'))],
    ['잘못된 봉투', () => Promise.resolve(Response.json({}))],
    ['잘못된 상세', () => Promise.resolve(success({ draft: {} }))],
    ['회신 초안이 다른 응답', () => Promise.resolve(success({ ...FIRST_PUBLISHED, draft: NAVY }))],
    ['편집 버전이 유지된 응답', () => Promise.resolve(success({ ...FIRST_PUBLISHED, version: 0 }))],
    [
      '게시 번호가 유지된 응답',
      () => Promise.resolve(success({ ...FIRST_PUBLISHED, publishedRevision: null })),
    ],
    [
      '게시 번호가 건너뛴 응답',
      () => Promise.resolve(success({ ...FIRST_PUBLISHED, publishedRevision: 2 })),
    ],
    ['첫 게시에서 두 값이 유지된 응답', () => Promise.resolve(success(FIRST_DRAFT))],
  ] as const)('%s 뒤 명시적으로 최신 상태를 읽고 다시 게시를 확인한다', async (_, uncertain) => {
    fetchTheme
      .mockResolvedValueOnce(success(FIRST_DRAFT))
      .mockImplementationOnce(uncertain)
      .mockResolvedValueOnce(success(FIRST_DRAFT))
      .mockResolvedValueOnce(success(FIRST_PUBLISHED));
    await render();
    const preview = frame();
    await publish();
    expect(text()).toContain('테마 게시 결과를 확인하지 못했습니다.');
    expect(text()).toContain('마지막으로 확인한 상태');
    expect(text()).not.toContain('테마를 게시했습니다.');
    expect(revision('초안 버전')).toBe('0');
    expect(revision('게시 번호')).toBe('미게시');
    expect(button('테마 게시').disabled).toBe(true);
    expect(button('초안 저장').disabled).toBe(true);
    expect(frame()).toBe(preview);

    button('최신 초안 다시 불러오기').focus();
    await click('최신 초안 다시 불러오기');
    expect(document.activeElement).toBe(button('테마 게시').closest('section'));
    expectReload();
    expect(text()).toContain('최신 상태를 불러왔습니다.');
    expect(text()).not.toContain('테마를 게시했습니다.');
    expect(methods()).toEqual(['GET', 'POST', 'GET']);
    expect(findButton('게시 확인')).toBeUndefined();
    await publish();
    expectPost(4, 0);
  });

  it.each([
    ['바로 다음 스냅숏', FIRST_PUBLISHED, true],
    [
      '글꼴이 다른 바로 다음 스냅숏',
      { ...FIRST_PUBLISHED, draft: { ...NEUTRAL, '--cf-font-sans': 'Arial, sans-serif' } },
      false,
    ],
    ['후속 쓰기가 있었던 스냅숏', { ...FIRST_PUBLISHED, version: 2 }, false],
  ] as const)('게시 응답 유실 뒤 %s의 동작을 구분한다', async (_, latest, confirmed) => {
    fetchTheme
      .mockResolvedValueOnce(success(FIRST_DRAFT))
      .mockResolvedValueOnce(failure(504, 'GATEWAY'))
      .mockRejectedValueOnce(new TypeError('offline'))
      .mockResolvedValueOnce(success(latest));
    await render();
    const preview = frame();
    await publish();
    await click('최신 초안 다시 불러오기');
    expect(button('테마 게시').disabled).toBe(true);
    await click('최신 초안 다시 불러오기');

    expect(text().includes('저장된 초안이 현재 게시본과 같습니다.')).toBe(confirmed);
    expect(text()).not.toContain('테마를 게시했습니다.');
    expect(button('테마 게시').disabled).toBe(confirmed || latest.draft !== FIRST_DRAFT.draft);
    expect(frame()).toBe(preview);
    if (latest.draft !== FIRST_DRAFT.draft) {
      await click('최신 초안으로 미리보기');
      expect(button('테마 게시').disabled).toBe(false);
    }
    expect(methods()).toEqual(['GET', 'POST', 'GET', 'GET']);
  });

  it('409 뒤 실패하거나 일부 상태가 불명확한 GET은 이전 상태를 유지하며 두 쓰기를 막는다', async () => {
    fetchTheme
      .mockResolvedValueOnce(success(FIRST_PUBLISHED))
      .mockResolvedValueOnce(failure(409, 'STORE_THEME_001'))
      .mockRejectedValueOnce(new TypeError('offline'))
      .mockResolvedValueOnce(success({ ...FIRST_PUBLISHED, version: undefined }))
      .mockResolvedValueOnce(
        success({ ...FIRST_PUBLISHED, version: 4, publishedRevision: undefined }),
      )
      .mockResolvedValueOnce(success({ ...FIRST_PUBLISHED, version: 4 }));
    await render();
    await publish();
    for (let invalidReads = 0; invalidReads < 3; invalidReads++) {
      expect(text()).toContain('마지막으로 확인한 상태');
      expect(text()).toContain('최신 초안을 불러오지 못했습니다.');
      expect(revision('초안 버전')).toBe('1');
      expect(revision('게시 번호')).toBe('1');
      expect(button('테마 게시').disabled).toBe(true);
      expect(button('초안 저장').disabled).toBe(true);
      await click('테마 게시');
      await click('초안 저장');
      expectReload();
      await click('최신 초안 다시 불러오기');
    }
    expect(methods()).toEqual(['GET', 'POST', 'GET', 'GET', 'GET', 'GET']);
    expect(revision('초안 버전')).toBe('4');
    expect(revision('게시 번호')).toBe('1');
    expect(button('테마 게시').disabled).toBe(false);
    expect(findButton('게시 확인')).toBeUndefined();
  });

  it('초안 저장 결과가 불명확할 때도 재조회와 별도 확인 전에는 게시하지 않는다', async () => {
    fetchTheme
      .mockResolvedValueOnce(success(FIRST_DRAFT))
      .mockRejectedValueOnce(new TypeError('offline'))
      .mockResolvedValueOnce(success(FIRST_DRAFT));
    await render();
    await click('초안 저장');
    expect(text()).toContain('초안 저장 결과를 확인하지 못했습니다.');
    expect(button('테마 게시').disabled).toBe(true);
    await click('테마 게시');
    expect(methods()).toEqual(['GET', 'PUT']);
    await click('최신 초안 다시 불러오기');
    expectReload();
    expect(button('테마 게시').disabled).toBe(false);
    expect(findButton('게시 확인')).toBeUndefined();
    expect(methods()).toEqual(['GET', 'PUT', 'GET']);
  });
});
