// @vitest-environment jsdom
import { errorEnvelope } from '@cf/api-client';
import { act, type ReactNode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { RouteGate } from '@/components/RouteGate';
import { StoreThemePreview } from '@/components/store/StoreThemePreview';
import { StoreThemeSample } from '@/components/store/StoreThemeSample';
import { permissionsOf, type OperatorRole } from '@/lib/auth/permissions';
import { themeDraftSaveAccess } from '@/lib/store-theme/draft-access';
import {
  themeContrastWarnings,
  themeDraftRequest,
  type ThemeTokens,
} from '@/lib/store-theme/preview';
import StoreThemePreviewPage from './page';

const { cookies, replace } = vi.hoisted(() => ({ cookies: vi.fn(), replace: vi.fn() }));
vi.mock('next/headers', () => ({ cookies }));
vi.mock('next/navigation', () => ({
  usePathname: () => window.location.pathname,
  useRouter: () => ({ replace }),
}));
vi.mock('next/link', () => ({
  default: ({ href, children }: { href: string; children: ReactNode }) => (
    <a href={href}>{children}</a>
  ),
}));

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const ROUTE = '/store/theme/preview';
const API = '/api/v1/admin/store/theme';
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
const NAVY = {
  '--cf-color-bg': '#f8fafc',
  '--cf-color-fg': '#182438',
  '--cf-color-muted': '#eaf0f6',
  '--cf-color-muted-fg': '#405168',
  '--cf-color-border': '#65778e',
  '--cf-color-primary': '#173859',
  '--cf-color-primary-fg': '#ffffff',
  '--cf-color-danger': '#9c2339',
  '--cf-color-accent': '#dce9ff',
  '--cf-color-accent-fg': '#182438',
};
const PRESETS = {
  colorPresets: { navy: NAVY, neutral: NEUTRAL },
  fontPresets: {
    '--cf-font-sans': { 'system-sans': 'system-ui, sans-serif', arial: 'Arial, sans-serif' },
    '--cf-font-display': { georgia: 'Georgia, serif', 'system-sans': 'system-ui, sans-serif' },
    '--cf-font-serif': { 'system-serif': 'serif', georgia: 'Georgia, serif' },
  },
};
const EMPTY = { ...PRESETS, version: null, draft: {}, publishedRevision: null };
const fetchTheme = vi.fn<typeof fetch>();
const success = (dataBody: unknown) =>
  Response.json({
    dataHeader: { success: true, resultCode: null, resultMessage: null, fieldErrors: null },
    dataBody,
  });

let container: HTMLDivElement;
let root: Root;

class ResizeObserverStub {
  constructor(private readonly resize: (entries: { contentRect: { width: number } }[]) => void) {}
  observe() {
    this.resize([{ contentRect: { width: 720 } }]);
  }
  disconnect() {}
}

beforeEach(() => {
  vi.stubGlobal('fetch', fetchTheme);
  vi.stubGlobal('ResizeObserver', ResizeObserverStub);
  fetchTheme.mockReset();
  replace.mockReset();
  cookies.mockReset();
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

function setCookieRole(role: unknown) {
  const token = role === null ? undefined : `header.${btoa(JSON.stringify({ role }))}.signature`;
  const get = vi.fn(() => (token === undefined ? undefined : { value: token }));
  cookies.mockResolvedValue({ get });
  return get;
}

async function render(role: OperatorRole | null, draftSaveEnabled = false) {
  setCookieRole(role);
  const page = draftSaveEnabled ? (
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

const text = () => container.textContent ?? '';
const frame = () => container.querySelector('iframe');
const methods = () => fetchTheme.mock.calls.map(([, request]) => request?.method);
const failure = (status: number, code: string, message: string) =>
  Response.json(errorEnvelope(code, message), { status });
const revision = (label: string) =>
  [...container.querySelectorAll('dt')].find((term) => term.textContent === label)
    ?.nextElementSibling?.textContent;

function button(label: string) {
  const element = [...container.querySelectorAll('button')].find(
    (button) => button.textContent === label,
  );
  if (!element) throw new Error(`선택 버튼 없음: ${label}`);
  return element;
}

describe('스토어 테마 미리보기 주소', () => {
  it.each(['MANAGER', 'STAFF'] as const)(
    '%s 권한은 주소로 열어도 미리보기를 요청하지 않는다',
    async (role) => {
      await render(role);
      expect(text()).toContain('권한이 없습니다');
      expect(fetchTheme).not.toHaveBeenCalled();
      expect(frame()).toBeNull();
    },
  );

  it('초안이 없으면 중립 색상으로 샘플을 열고 null 버전과 게시 번호를 표시한다', async () => {
    fetchTheme.mockResolvedValueOnce(success(EMPTY));
    await render('ADMIN');

    expect(fetchTheme).toHaveBeenCalledExactlyOnceWith(
      API,
      expect.objectContaining({
        method: 'GET',
        credentials: 'same-origin',
        cache: 'no-store',
        body: undefined,
      }),
    );
    expect(text()).toContain('스토어 테마 미리보기');
    expect(text()).toContain('저장된 초안이 없습니다.');
    expect(revision('초안 버전')).toBe('미등록');
    expect(revision('게시 번호')).toBe('미게시');
    expect(button('중립').getAttribute('aria-pressed')).toBe('true');
    expect(frame()?.width).toBe('390');
  });

  it('버전 0과 저장된 글꼴을 보존하고 프리셋과 화면 폭은 조회 없이 바꾼다', async () => {
    fetchTheme.mockResolvedValueOnce(
      success({
        ...PRESETS,
        version: 0,
        publishedRevision: 2,
        draft: {
          ...NEUTRAL,
          '--cf-color-danger': '#77767C',
          '--cf-font-display': 'Georgia, serif',
        },
      }),
    );
    await render('OWNER');

    expect(revision('초안 버전')).toBe('0');
    expect(revision('게시 번호')).toBe('2');
    expect(button('저장된 초안').getAttribute('aria-pressed')).toBe('true');
    expect(text()).toContain('경고 글자 / 기본 배경 4.49:1');
    expect(frame()?.srcdoc).toContain('--cf-color-danger:#77767c;');
    expect(frame()?.srcdoc).toContain('--cf-font-display:Georgia, serif;');

    await act(async () => button('네이비').click());
    expect(text()).toContain('기준을 충족합니다.');
    expect(frame()?.srcdoc).toContain('--cf-color-bg:#f8fafc;');
    const sans = container.querySelector<HTMLSelectElement>('select');
    expect(sans).not.toBeNull();
    await act(async () => {
      if (!sans) throw new Error('본문 글꼴 선택 없음');
      sans.value = 'arial';
      sans.dispatchEvent(new Event('change', { bubbles: true }));
      button('PC 1440px').click();
    });
    expect(frame()?.title).toBe('테마 샘플 · PC 1440px');
    expect(frame()?.width).toBe('1440');
    expect(frame()?.style.transform).toBe('scale(0.5)');
    expect(frame()?.srcdoc).toContain('--cf-font-sans:Arial, sans-serif;');
    expect(frame()?.getAttribute('sandbox')).toBe('');
    expect(frame()?.hasAttribute('src')).toBe(false);
    expect(frame()?.srcdoc).toContain("default-src 'none'");
    expect(frame()?.srcdoc).not.toMatch(/<script|<link|<img|https?:/);

    const originalSize = button('원본 크기');
    const document = frame()?.srcdoc;
    expect(originalSize.getAttribute('aria-pressed')).toBe('false');
    await act(async () => originalSize.click());
    expect(originalSize.getAttribute('aria-pressed')).toBe('true');
    const viewport = container.querySelector('[aria-label="원본 크기 미리보기 스크롤 영역"]');
    expect(viewport?.id).toBe(originalSize.getAttribute('aria-controls'));
    expect(viewport?.getAttribute('tabindex')).toBe('0');
    expect(frame()?.width).toBe('1440');
    expect(frame()?.style.transform).toBe('');
    expect(frame()?.srcdoc).toBe(document);
    await act(async () => originalSize.click());
    expect(originalSize.getAttribute('aria-pressed')).toBe('false');
    expect(viewport?.hasAttribute('tabindex')).toBe(false);
    expect(frame()?.style.transform).toBe('scale(0.5)');
    expect(fetchTheme).toHaveBeenCalledTimes(1);
  });

  it('버전과 게시 번호가 응답에서 생략되면 상태를 꾸며내지 않는다', async () => {
    fetchTheme.mockResolvedValueOnce(success({ ...PRESETS, draft: {} }));
    await render('ADMIN');
    expect(revision('초안 버전')).toBe('정보 없음');
    expect(revision('게시 번호')).toBe('정보 없음');
  });

  it.each([
    [401, '로그인이 만료되었습니다.'],
    [403, '이 기능을 사용할 권한이 없습니다.'],
  ] as const)('조회 API가 %s를 돌려주면 공통 권한 안내를 표시한다', async (status, message) => {
    fetchTheme.mockResolvedValueOnce(Response.json(errorEnvelope('TEST', '거부됨'), { status }));
    await render(null);
    expect(text()).toContain(message);
    expect(frame()).toBeNull();
    if (status === 401)
      expect(replace).toHaveBeenCalledWith(`/login?next=${encodeURIComponent(ROUTE)}`);
    else expect(replace).not.toHaveBeenCalled();
  });

  it('조회 실패를 표시하고 다시 시도할 수 있다', async () => {
    fetchTheme
      .mockRejectedValueOnce(new TypeError('offline'))
      .mockResolvedValueOnce(success(EMPTY));
    await render('ADMIN');
    expect(container.querySelector('[role="alert"]')?.textContent).toContain(
      '불러오지 못했습니다.',
    );
    expect(frame()).toBeNull();
    await act(async () => button('다시 시도').click());
    expect(frame()).not.toBeNull();
    expect(fetchTheme).toHaveBeenCalledTimes(2);
  });

  it.each([
    { ...EMPTY, version: '0' },
    { ...EMPTY, draft: { '--cf-color-bg': '#123456' } },
    { ...EMPTY, draft: { ...NEUTRAL, '--cf-color-bg': '#ffffff\n' } },
    { ...EMPTY, draft: { ...NEUTRAL, '--cf-font-serif': 'Arial, sans-serif' } },
    {
      ...EMPTY,
      draft: { ...NEUTRAL, '--cf-font-sans': 'system-ui, sans-serif;</style><script></script>' },
    },
    { ...EMPTY, colorPresets: { ['__proto__']: NEUTRAL } },
    { ...EMPTY, fontPresets: { '--cf-font-serif': { georgia: 'serif' } } },
  ])('색상·글꼴 또는 메타데이터 형식이 어긋나면 샘플을 그리지 않는다 (%#)', async (payload) => {
    fetchTheme.mockResolvedValueOnce(success(payload));
    await render('ADMIN');
    expect(container.querySelector('[role="alert"]')?.textContent).toContain('응답 형식');
    expect(frame()).toBeNull();
  });

  it('샘플도 CSS에 삽입하기 직전에 토큰을 다시 검증한다', async () => {
    const unsafe: ThemeTokens = {
      ...NEUTRAL,
      '--cf-color-bg': '#ffffff;}</style><script></script>',
    };
    await act(async () =>
      root.render(<StoreThemeSample tokens={unsafe} device="mobile" label="모바일" />),
    );
    expect(frame()).toBeNull();
  });
});

async function selectFont(key: number, id: string) {
  const select = container.querySelectorAll('select')[key];
  if (!select) throw new Error('글꼴 선택 목록이 없습니다.');
  await act(async () => {
    select.value = id;
    select.dispatchEvent(new Event('change', { bubbles: true }));
  });
}

describe('테마 초안 저장 게이트와 권한', () => {
  it('기본 페이지는 ADMIN과 쿼리 파라미터가 있어도 조회만 한다', async () => {
    window.history.replaceState(null, '', `${ROUTE}?themeDraftSaveEnabled=true`);
    fetchTheme.mockResolvedValueOnce(success(EMPTY));
    await render('ADMIN');

    expect(cookies).not.toHaveBeenCalled();
    expect(text()).toContain('선택은 이 화면에서만 적용됩니다.');
    expect(text()).not.toContain('초안 저장');
    await act(async () => button('네이비').click());
    await selectFont(0, 'arial');
    expect(methods()).toEqual(['GET']);
  });

  it.each([
    ['ADMIN', true],
    ['OWNER', true],
    ['MANAGER', false],
    ['STAFF', false],
    ['CUSTOMER', false],
    [['OWNER'], false],
    [null, false],
  ])(
    '활성화 시 서버 인증 쿠키의 %j 역할만으로 저장 버튼 권한을 판정한다',
    async (role, allowed) => {
      const get = setCookieRole(role);
      await expect(themeDraftSaveAccess(true)).resolves.toBe(allowed);
      expect(get).toHaveBeenCalledExactlyOnceWith('cf_admin_at');
    },
  );

  it.each(['MANAGER', 'STAFF'] as const)('활성화 시 %s의 주소 직접 접근도 막힌다', async (role) => {
    await render(role, true);
    expect(text()).toContain('권한이 없습니다');
    expect(text()).not.toContain('초안 저장');
    expect(methods()).toEqual([]);
  });

  it('역할을 읽을 수 없고 조회 응답이 성공해도 저장 버튼을 숨긴다', async () => {
    fetchTheme.mockResolvedValueOnce(success(EMPTY));
    await render(null, true);
    expect(frame()).not.toBeNull();
    expect(text()).not.toContain('초안 저장');
    expect(methods()).toEqual(['GET']);
  });
});

describe('테마 초안 저장', () => {
  it('초안이 처음이면 null과 검증된 색상·선택한 글꼴 ID를 보내며 새 버전을 적용한다', async () => {
    fetchTheme
      .mockResolvedValueOnce(success(EMPTY))
      .mockResolvedValueOnce(
        success({
          ...EMPTY,
          version: 0,
          draft: { ...NAVY, '--cf-font-sans': 'Arial, sans-serif' },
        }),
      )
      .mockResolvedValueOnce(success({ ...EMPTY, version: 1, draft: NAVY }));
    await render('OWNER', true);
    await act(async () => button('네이비').click());
    await selectFont(0, 'arial');
    await act(async () => button('초안 저장').click());

    expect(fetchTheme).toHaveBeenNthCalledWith(
      2,
      API,
      expect.objectContaining({
        method: 'PUT',
        credentials: 'same-origin',
        body: JSON.stringify({
          expectedVersion: null,
          colors: NAVY,
          fontPresets: { '--cf-font-sans': 'arial' },
        }),
      }),
    );
    expect(text()).toContain('초안을 저장했습니다.');
    expect(revision('초안 버전')).toBe('0');
    expect(frame()?.srcdoc).toContain('--cf-font-sans:Arial, sans-serif;');
    expect(button('저장된 초안').getAttribute('aria-pressed')).toBe('true');

    await selectFont(0, 'default');
    await act(async () => button('초안 저장').click());
    expect(fetchTheme).toHaveBeenNthCalledWith(
      3,
      API,
      expect.objectContaining({
        method: 'PUT',
        body: JSON.stringify({ expectedVersion: 0, colors: NAVY }),
      }),
    );
    expect(revision('초안 버전')).toBe('1');
    expect(frame()?.srcdoc).not.toContain('--cf-font-sans:Arial, sans-serif;');
    expect(methods()).toEqual(['GET', 'PUT', 'PUT']);
  });

  it('응답 대기에 연속으로 저장을 눌러도 PUT은 한 번만 보낸다', async () => {
    let resolveSave: (response: Response) => void = () => {};
    fetchTheme.mockResolvedValueOnce(success(EMPTY)).mockImplementationOnce(
      () =>
        new Promise<Response>((resolve) => {
          resolveSave = resolve;
        }),
    );
    await render('ADMIN', true);
    await act(async () => {
      const save = button('초안 저장');
      save.click();
      save.click();
    });
    expect(button('초안 저장').disabled).toBe(true);
    expect(methods()).toEqual(['GET', 'PUT']);
    await act(async () => resolveSave(success({ ...EMPTY, version: 0, draft: NEUTRAL })));
    expect(button('초안 저장').disabled).toBe(false);
  });

  it.each([
    { ...EMPTY, version: undefined },
    { ...EMPTY, draft: NEUTRAL },
    { ...EMPTY, version: 0 },
  ])('서버의 초안 버전을 확인할 수 없으면 저장을 막는다 (%#)', async (payload) => {
    fetchTheme.mockResolvedValueOnce(success(payload));
    await render('ADMIN', true);
    expect(text()).toContain('초안 버전을 확인할 수 없습니다.');
    expect(button('초안 저장').disabled).toBe(true);
    await act(async () => button('초안 저장').click());
    expect(methods()).toEqual(['GET']);
  });

  it('4.50으로 반올림되는 미달 조합도 저장을 막는다', async () => {
    fetchTheme.mockResolvedValueOnce(
      success({
        ...EMPTY,
        version: 0,
        draft: { ...NEUTRAL, '--cf-color-danger': '#77767C' },
      }),
    );
    await render('ADMIN', true);
    expect(text()).toContain('경고 글자 / 기본 배경 4.49:1');
    expect(button('초안 저장').disabled).toBe(true);
    await act(async () => button('초안 저장').click());
    expect(methods()).toEqual(['GET']);
    await act(async () => button('중립').click());
    expect(button('초안 저장').disabled).toBe(false);
  });

  it('현재 카탈로그에 없는 저장 글꼴은 삭제하지 않고 명시적으로 선택할 때까지 막는다', async () => {
    fetchTheme.mockResolvedValueOnce(
      success({
        ...EMPTY,
        version: 0,
        draft: { ...NEUTRAL, '--cf-font-sans': 'Arial, sans-serif' },
        fontPresets: { ...PRESETS.fontPresets, '--cf-font-sans': {} },
      }),
    );
    await render('ADMIN', true);
    expect(text()).toContain('저장할 수 있는 색상과 글꼴을 다시 선택해 주세요.');
    expect(button('초안 저장').disabled).toBe(true);
    expect(frame()?.srcdoc).toContain('--cf-font-sans:Arial, sans-serif;');
    expect(methods()).toEqual(['GET']);
    await selectFont(0, 'default');
    expect(button('초안 저장').disabled).toBe(false);
  });

  it('409 뒤에는 최신 버전을 표시하고 기존 팔레트와 물려받은 글꼴을 그대로 보존한다', async () => {
    const previousDraft = {
      ...NEUTRAL,
      '--cf-color-border': '#dddddd',
      '--cf-font-display': 'Georgia, serif',
    };
    const latest = {
      ...EMPTY,
      version: 3,
      publishedRevision: 2,
      draft: { ...NAVY, '--cf-font-display': 'system-ui, sans-serif' },
    };
    fetchTheme
      .mockResolvedValueOnce(success({ ...EMPTY, version: 0, draft: previousDraft }))
      .mockResolvedValueOnce(failure(409, 'OTHER_CONFLICT', '충돌'))
      .mockResolvedValueOnce(success(latest))
      .mockResolvedValueOnce(
        success({
          ...latest,
          version: 4,
          draft: { ...previousDraft, '--cf-font-sans': 'Arial, sans-serif' },
        }),
      );
    await render('ADMIN', true);
    await selectFont(0, 'arial');
    const selection = frame()?.srcdoc;
    await act(async () => button('초안 저장').click());

    expect(text()).toContain('초안 버전이 달라졌습니다.');
    expect(text()).toContain('현재 선택과 최신 초안이 다릅니다.');
    expect(revision('초안 버전')).toBe('3');
    expect(revision('게시 번호')).toBe('2');
    expect(button('이전 초안').getAttribute('aria-pressed')).toBe('true');
    expect(frame()?.srcdoc).toBe(selection);
    expect(methods()).toEqual(['GET', 'PUT', 'GET']);

    await act(async () => button('초안 저장').click());
    expect(methods()).toEqual(['GET', 'PUT', 'GET', 'PUT']);
    const [, request] = fetchTheme.mock.calls[3] ?? [];
    expect(JSON.parse(String(request?.body))).toEqual({
      expectedVersion: 3,
      colors: { ...NEUTRAL, '--cf-color-border': '#dddddd' },
      fontPresets: { '--cf-font-sans': 'arial', '--cf-font-display': 'georgia' },
    });
    expect(revision('초안 버전')).toBe('4');
  });

  it('충돌 뒤 조회 실패와 불명확한 버전은 저장을 막고 정상 재조회 뒤에만 풀린다', async () => {
    fetchTheme
      .mockResolvedValueOnce(success(EMPTY))
      .mockResolvedValueOnce(failure(400, 'STORE_THEME_001', '버전 충돌'))
      .mockRejectedValueOnce(new TypeError('offline'))
      .mockResolvedValueOnce(success({ ...EMPTY, version: undefined }))
      .mockResolvedValueOnce(success({ ...EMPTY, version: 0 }))
      .mockResolvedValueOnce(success({ ...EMPTY, version: 0, draft: NEUTRAL }));
    await render('OWNER', true);
    await act(async () => button('네이비').click());
    const selection = frame()?.srcdoc;
    await act(async () => button('초안 저장').click());

    expect(text()).toContain('최신 초안을 불러오지 못했습니다.');
    expect(button('초안 저장').disabled).toBe(true);
    expect(revision('초안 버전')).toBe('미등록');
    expect(frame()?.srcdoc).toBe(selection);
    await act(async () => button('초안 저장').click());
    expect(methods()).toEqual(['GET', 'PUT', 'GET']);

    await act(async () => button('최신 초안 다시 불러오기').click());
    expect(button('초안 저장').disabled).toBe(true);
    await act(async () => button('최신 초안 다시 불러오기').click());
    expect(button('초안 저장').disabled).toBe(true);
    await act(async () => button('최신 초안 다시 불러오기').click());
    expect(button('초안 저장').disabled).toBe(false);
    expect(revision('초안 버전')).toBe('0');
    expect(frame()?.srcdoc).toBe(selection);
    expect(methods()).toEqual(['GET', 'PUT', 'GET', 'GET', 'GET', 'GET']);
  });

  it.each([
    [400, 'STORE_THEME_002', '기준을 충족하는 색상을 선택해 주세요.'],
    [401, 'AUTH', '로그인이 만료되어 저장하지 못했습니다.'],
    [403, 'AUTH', '이 기능을 사용할 권한이 없습니다.'],
  ] as const)(
    '%s 저장 오류 뒤 선택을 지키고 서버에 다시 요청하지 않는다',
    async (status, code, notice) => {
      fetchTheme
        .mockResolvedValueOnce(success(EMPTY))
        .mockResolvedValueOnce(failure(status, code, notice));
      await render('ADMIN', true);
      await act(async () => button('네이비').click());
      const selection = frame()?.srcdoc;
      await act(async () => button('초안 저장').click());
      expect(text()).toContain(notice);
      expect(text()).not.toContain('초안을 저장했습니다.');
      expect(frame()?.srcdoc).toBe(selection);
      expect(methods()).toEqual(['GET', 'PUT']);
      expect(replace).not.toHaveBeenCalled();
    },
  );

  it.each([
    ['게이트웨이 오류', () => Promise.resolve(failure(502, 'GATEWAY', '응답 없음'))],
    ['유실된 응답', () => Promise.reject(new TypeError('offline'))],
    ['버전이 없는 성공 응답', () => Promise.resolve(success({ ...EMPTY, draft: NEUTRAL }))],
  ] as const)('%s 뒤 저장 결과를 확인할 때까지 PUT을 막는다', async (_, lostResponse) => {
    fetchTheme
      .mockResolvedValueOnce(success(EMPTY))
      .mockImplementationOnce(lostResponse)
      .mockResolvedValueOnce(success({ ...EMPTY, version: 0, draft: NEUTRAL }));
    await render('ADMIN', true);
    await act(async () => button('네이비').click());
    const selection = frame()?.srcdoc;
    await act(async () => button('초안 저장').click());

    expect(text()).toContain('초안 저장 결과를 확인하지 못했습니다.');
    expect(button('초안 저장').disabled).toBe(true);
    expect(frame()?.srcdoc).toBe(selection);
    expect(methods()).toEqual(['GET', 'PUT']);
    await act(async () => button('최신 초안 다시 불러오기').click());
    expect(revision('초안 버전')).toBe('0');
    expect(frame()?.srcdoc).toBe(selection);
    expect(methods()).toEqual(['GET', 'PUT', 'GET']);
  });

  it.each(['다른 허용 스택', '생략한 스택'])(
    '%s이 포함된 저장 응답으로 미리보기를 덮지 않는다',
    async (kind) => {
      const initial = {
        ...EMPTY,
        version: 0,
        draft: { ...NEUTRAL, '--cf-font-sans': 'Arial, sans-serif' },
      };
      fetchTheme
        .mockResolvedValueOnce(success(initial))
        .mockResolvedValueOnce(success({ ...initial, version: 1 }));
      await render('ADMIN', true);
      await selectFont(0, kind === '다른 허용 스택' ? 'system-sans' : 'default');
      const selection = frame()?.srcdoc;

      await act(async () => button('초안 저장').click());
      expect(text()).toContain('초안 저장 결과를 확인하지 못했습니다.');
      expect(text()).not.toContain('초안을 저장했습니다.');
      expect(frame()?.srcdoc).toBe(selection);
      expect(revision('초안 버전')).toBe('0');
      expect(button('테마 게시').disabled).toBe(true);
      expect(button('초안 저장').disabled).toBe(true);
      expect(methods()).toEqual(['GET', 'PUT']);
    },
  );

  it.each([
    { version: 3, publishedRevision: 2 },
    { version: 4, publishedRevision: 3 },
  ])(
    '토큰이 같아도 저장 결과의 편집 버전이나 게시 번호가 다르면 재조회한다 (%#)',
    async (receipt) => {
      fetchTheme
        .mockResolvedValueOnce(
          success({ ...EMPTY, version: 3, publishedRevision: 2, draft: NEUTRAL }),
        )
        .mockResolvedValueOnce(success({ ...EMPTY, ...receipt, draft: NAVY }));
      await render('ADMIN', true);
      await act(async () => button('네이비').click());
      const selection = frame()?.srcdoc;
      await act(async () => button('초안 저장').click());

      expect(text()).toContain('초안 저장 결과를 확인하지 못했습니다.');
      expect(revision('초안 버전')).toBe('3');
      expect(revision('게시 번호')).toBe('2');
      expect(frame()?.srcdoc).toBe(selection);
      expect(methods()).toEqual(['GET', 'PUT']);
    },
  );

  it('응답 유실 뒤 최신 초안과 선택의 일치를 보여 주되 저장 성공으로 단정하지 않는다', async () => {
    fetchTheme
      .mockResolvedValueOnce(success(EMPTY))
      .mockRejectedValueOnce(new TypeError('offline'))
      .mockResolvedValueOnce(success({ ...EMPTY, version: 0, draft: NAVY }));
    await render('ADMIN', true);
    await act(async () => button('네이비').click());
    const selection = frame()?.srcdoc;
    await act(async () => button('초안 저장').click());
    await act(async () => button('최신 초안 다시 불러오기').click());

    expect(text()).toContain('현재 선택과 최신 초안이 같습니다.');
    expect(text()).not.toContain('초안을 저장했습니다.');
    expect(frame()?.srcdoc).toBe(selection);
    expect(methods()).toEqual(['GET', 'PUT', 'GET']);
  });
});

describe('테마 초안 요청 검증', () => {
  const detail = {
    version: null,
    publishedRevision: null,
    draft: null,
    colorPresets: [],
    fontPresets: {
      '--cf-font-sans': [{ id: 'arial', stack: 'Arial, sans-serif' }],
      '--cf-font-display': [],
      '--cf-font-serif': [],
    },
  };

  it.each([
    { ...NEUTRAL, '--cf-color-bg': undefined },
    { ...NEUTRAL, '--cf-color-bg': '#ffffff\n' },
    { ...NEUTRAL, '--cf-color-unknown': '#ffffff' },
    { ...NEUTRAL, '--cf-font-serif': 'Arial, sans-serif' },
  ])('소스 값이 허용된 전체 팔레트·스택이 아니면 거절한다 (%#)', (tokens) => {
    expect(themeDraftRequest(detail, tokens)).toEqual({ kind: 'tokens' });
  });

  it.each([-1, 0.5, Number.MAX_SAFE_INTEGER + 1, undefined])(
    '버전 %s은 요청에 포함하지 않는다',
    (version) => {
      expect(themeDraftRequest({ ...detail, version }, NEUTRAL)).toEqual({ kind: 'version' });
    },
  );

  it('정확한 안전 정수 버전과 소문자 색상을 보존한다', () => {
    expect(
      themeDraftRequest(
        { ...detail, version: Number.MAX_SAFE_INTEGER, draft: NEUTRAL },
        { ...NEUTRAL, '--cf-color-bg': '#FFFFFF' },
      ),
    ).toEqual({
      kind: 'ready',
      request: { expectedVersion: Number.MAX_SAFE_INTEGER, colors: NEUTRAL },
      tokens: NEUTRAL,
      savedVersion: Number.MAX_SAFE_INTEGER,
      publishedRevision: null,
    });
  });
});

describe('테마 대비 계산', () => {
  it('백엔드의 11개 대비 조합을 사용한다', () => {
    const identical = Object.fromEntries(
      Object.keys(NEUTRAL).map((key) => [key, '#ffffff']),
    ) as ThemeTokens;
    expect(
      themeContrastWarnings(identical).map(
        ({ foreground, background }) => `${foreground}/${background}`,
      ),
    ).toEqual([
      'fg/bg',
      'muted-fg/bg',
      'fg/muted',
      'muted-fg/muted',
      'primary-fg/primary',
      'accent-fg/accent',
      'fg/accent',
      'primary/bg',
      'primary/muted',
      'danger/bg',
      'danger/muted',
    ]);
  });

  it('반올림하면 4.50이 되는 대비에도 경고한다', () => {
    const warnings = themeContrastWarnings({ ...NEUTRAL, '--cf-color-danger': '#77767c' });
    const ratio = warnings.find(
      ({ foreground, background }) => foreground === 'danger' && background === 'bg',
    )?.ratio;
    expect(ratio?.toFixed(2)).toBe('4.50');
    expect(ratio).toBeLessThan(4.5);
  });
});
