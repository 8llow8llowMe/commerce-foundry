import { notFound } from 'next/navigation';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { loadStoreThemeStyle } from './store-theme';

const serverFetch = vi.hoisted(() => vi.fn<() => Promise<unknown>>());
vi.mock('@/lib/server-api', () => ({ serverFetch }));

const colors = {
  '--cf-color-bg': '#f3f6fb',
  '--cf-color-fg': '#1a1e25',
  '--cf-color-muted': '#e5eaf0',
  '--cf-color-muted-fg': '#454c55',
  '--cf-color-border': '#76818a',
  '--cf-color-primary': '#2b3c51',
  '--cf-color-primary-fg': '#fefefe',
  '--cf-color-danger': '#932c36',
  '--cf-color-accent': '#dce5ee',
  '--cf-color-accent-fg': '#252b33',
};

beforeEach(() => {
  serverFetch.mockReset();
});
afterEach(() => {
  vi.restoreAllMocks();
});

describe('loadStoreThemeStyle', () => {
  it('기본값과 출시 전에는 API 를 부르지 않는다', async () => {
    expect(await loadStoreThemeStyle()).toBeUndefined();
    expect(await loadStoreThemeStyle(false)).toBeUndefined();
    expect(serverFetch).not.toHaveBeenCalled();
  });

  it('켜면 익명으로 요청마다 읽고 3초 뒤 중단한다', async () => {
    const timeout = vi.spyOn(AbortSignal, 'timeout');
    serverFetch.mockResolvedValue({ tokens: {} });

    await loadStoreThemeStyle(true);
    await loadStoreThemeStyle(true);

    expect(timeout.mock.calls).toEqual([[3000], [3000]]);
    expect(serverFetch).toHaveBeenCalledTimes(2);
    expect(serverFetch).toHaveBeenCalledWith(
      '/api/v1/store/theme',
      { cache: 'no-store', signal: timeout.mock.results[0]?.value },
      { anonymous: true },
    );
  });

  it.each([
    {},
    {
      '--cf-font-sans': 'Arial, sans-serif',
      '--cf-font-display': 'Georgia, serif',
      '--cf-font-serif': 'serif',
    },
    {
      '--cf-font-sans': 'system-ui, sans-serif',
      '--cf-font-display': 'system-ui, sans-serif',
      '--cf-font-serif': 'Georgia, serif',
    },
  ])('완전한 팔레트와 선택한 글꼴만 반환한다: %j', async (fonts) => {
    const tokens = { ...colors, ...fonts };
    serverFetch.mockResolvedValue({ tokens });

    expect(await loadStoreThemeStyle(true)).toEqual(tokens);
  });

  it.each([
    null,
    {},
    { tokens: {} },
    { tokens: [] },
    { tokens: null },
    { tokens: { '--cf-color-bg': '#f3f6fb' } },
  ])('미게시와 잘못된 응답은 CSS 기본값을 쓴다: %j', async (body) => {
    serverFetch.mockResolvedValue(body);

    expect(await loadStoreThemeStyle(true)).toBeUndefined();
  });

  it.each([
    { '--cf-color-bg': '#fff' },
    { '--cf-color-bg': '#ffffff\n' },
    { '--cf-color-bg': '#ffffff;display:none' },
    { '--cf-color-bg': 0 },
    { '--cf-color-unknown': '#ffffff' },
    { '--cf-font-sans': 'Georgia, serif' },
    { '--cf-font-sans': 'arial' },
    { '--cf-font-sans': 'pretendard' },
    { '--cf-font-sans': 'Pretendard Variable' },
    { '--cf-font-sans': 'url(/fonts/unapproved.woff2), sans-serif' },
    { '--cf-font-sans': 'url(https://example.test/evil.woff2), sans-serif' },
    { '--cf-font-display': 'Georgia, serif; color: red' },
    { '--cf-font-mono': 'monospace' },
    { display: 'none' },
  ])('허용되지 않은 토큰이 하나라도 있으면 전체를 적용하지 않는다: %j', async (invalid) => {
    serverFetch.mockResolvedValue({ tokens: { ...colors, ...invalid } });

    expect(await loadStoreThemeStyle(true)).toBeUndefined();
  });

  it.each([new Error('gateway unavailable'), new DOMException('timed out', 'TimeoutError')])(
    '요청 실패 시 CSS 기본값을 쓴다: %s',
    async (cause) => {
      serverFetch.mockRejectedValue(cause);

      expect(await loadStoreThemeStyle(true)).toBeUndefined();
    },
  );

  it('Next.js 내부 렌더 신호는 다시 던진다', async () => {
    serverFetch.mockImplementation(async () => notFound());

    await expect(loadStoreThemeStyle(true)).rejects.toThrow();
  });
});
