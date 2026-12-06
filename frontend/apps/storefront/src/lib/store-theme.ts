import { unstable_rethrow } from 'next/navigation';
import type { CSSProperties } from 'react';
import { serverFetch } from '@/lib/server-api';

const STORE_THEME_PATH = '/api/v1/store/theme';
const TIMEOUT_MS = 3000;

// 허용 키와 글꼴 스택은 BE StoreThemeTokens 와 같다.
const COLOR_KEYS = new Set([
  '--cf-color-bg',
  '--cf-color-fg',
  '--cf-color-muted',
  '--cf-color-muted-fg',
  '--cf-color-border',
  '--cf-color-primary',
  '--cf-color-primary-fg',
  '--cf-color-danger',
  '--cf-color-accent',
  '--cf-color-accent-fg',
]);
const FONT_STACKS = new Map([
  ['--cf-font-sans', new Set(['system-ui, sans-serif', 'Arial, sans-serif'])],
  ['--cf-font-display', new Set(['Georgia, serif', 'system-ui, sans-serif'])],
  ['--cf-font-serif', new Set(['serif', 'Georgia, serif'])],
]);
const HEX_COLOR = /^#[\da-f]{6}$/i;

type StoreThemeStyle = CSSProperties & Record<string, string>;

/** 유효한 팔레트 전체만 적용한다. 미게시({ tokens: {} })나 계약 불일치면 기존 CSS 를 쓴다. */
function readStoreThemeStyle(body: unknown): StoreThemeStyle | undefined {
  if (typeof body !== 'object' || body === null || !Object.hasOwn(body, 'tokens')) return;
  const { tokens } = body as { tokens: unknown };
  if (typeof tokens !== 'object' || tokens === null || Array.isArray(tokens)) return;

  const style: StoreThemeStyle = {};
  let colorCount = 0;
  for (const [key, value] of Object.entries(tokens)) {
    if (typeof value !== 'string') return;
    if (COLOR_KEYS.has(key)) {
      if (value.length !== 7 || !HEX_COLOR.test(value)) return;
      colorCount++;
    } else if (!FONT_STACKS.get(key)?.has(value)) {
      return;
    }
    style[key] = value;
  }
  return colorCount === COLOR_KEYS.size ? style : undefined;
}

/** 게시 테마를 서버에서 읽는다. 출시 전에는 조회하지 않는다. */
export async function loadStoreThemeStyle(enabled = false): Promise<StoreThemeStyle | undefined> {
  if (!enabled) return;

  try {
    const body = await serverFetch<unknown>(
      STORE_THEME_PATH,
      { cache: 'no-store', signal: AbortSignal.timeout(TIMEOUT_MS) },
      { anonymous: true },
    );
    return readStoreThemeStyle(body);
  } catch (cause) {
    unstable_rethrow(cause);
    return undefined;
  }
}
