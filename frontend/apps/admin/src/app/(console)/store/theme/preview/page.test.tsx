// @vitest-environment jsdom
import { errorEnvelope } from '@cf/api-client';
import { act, type ReactNode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { RouteGate } from '@/components/RouteGate';
import { StoreThemeSample } from '@/components/store/StoreThemeSample';
import { permissionsOf, type OperatorRole } from '@/lib/auth/permissions';
import { themeContrastWarnings, type ThemeTokens } from '@/lib/store-theme/preview';
import StoreThemePreviewPage from './page';

const { replace } = vi.hoisted(() => ({ replace: vi.fn() }));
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

const render = (role: OperatorRole | null) =>
  act(async () => {
    root.render(
      <RouteGate permissions={permissionsOf(role)} role={role}>
        <StoreThemePreviewPage />
      </RouteGate>,
    );
  });

const text = () => container.textContent ?? '';
const frame = () => container.querySelector('iframe');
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
