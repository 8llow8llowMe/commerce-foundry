import { ApiError, apiFetch, type PageResponse } from '@cf/api-client';
import {
  accessDeniedOf,
  FORBIDDEN_TITLE,
  SAVE_FAILED,
  SESSION_EXPIRED_ON_SAVE,
  type AccessDenied,
} from '@/lib/api-errors';

const STORE_THEME_PATH = '/api/v1/admin/store/theme';
const HISTORY_PATH = `${STORE_THEME_PATH}/history`;
const HISTORY_SIZE = 20;
const MAX_HISTORY_PAGE = Math.floor(2_147_483_647 / HISTORY_SIZE);
const COLOR_KEYS = [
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
] as const;

// BE StoreThemeTokens와 같은 글꼴 키별 프리셋 ID와 해석된 스택만 허용한다.
const ALLOWED_FONTS = {
  '--cf-font-sans': { 'system-sans': 'system-ui, sans-serif', arial: 'Arial, sans-serif' },
  '--cf-font-display': { georgia: 'Georgia, serif', 'system-sans': 'system-ui, sans-serif' },
  '--cf-font-serif': { 'system-serif': 'serif', georgia: 'Georgia, serif' },
} as const;

type ColorKey = (typeof COLOR_KEYS)[number];
export type FontKey = keyof typeof ALLOWED_FONTS;
export const FONT_KEYS = Object.keys(ALLOWED_FONTS) as FontKey[];
export type ThemePalette = Record<ColorKey, string>;
type FontPreset = { id: string; stack: string };
type ColorPreset = { id: string; colors: ThemePalette };
export type ThemeTokens = ThemePalette & Partial<Record<FontKey, string>>;

export type ThemePreviewDetail = {
  version: number | null | undefined;
  publishedRevision: number | null | undefined;
  draft: ThemeTokens | null;
  colorPresets: ColorPreset[];
  fontPresets: Record<FontKey, FontPreset[]>;
};

type LoadResult =
  | { kind: 'ready'; detail: ThemePreviewDetail }
  | { kind: 'denied'; denied: AccessDenied }
  | { kind: 'failed' }
  | { kind: 'invalid' };

const HEX_COLOR = /^#[0-9a-f]{6}$/i;
const PRESET_ID = /^[a-z][a-z0-9-]{0,39}(?![\s\S])/;
const COLOR_KEY_SET: ReadonlySet<string> = new Set(COLOR_KEYS);

function isRecord(value: unknown): value is Record<string, unknown> {
  if (typeof value !== 'object' || value === null) return false;
  const proto: unknown = Object.getPrototypeOf(value);
  return (
    (proto === Object.prototype || proto === null) &&
    Object.keys(value).every((key) => !Object.hasOwn(Object.prototype, key) && key !== 'prototype')
  );
}

function isFontKey(value: string): value is FontKey {
  return Object.hasOwn(ALLOWED_FONTS, value);
}

/** CSS에 전달하는 값은 전체 색상 팔레트와 글꼴 키별 허용 스택으로 제한한다. */
export function readThemeTokens(input: unknown, withFonts = true): ThemeTokens | null {
  if (!isRecord(input)) return null;
  const tokens: Partial<ThemeTokens> = {};
  for (const key of COLOR_KEYS) {
    const color = input[key];
    if (!Object.hasOwn(input, key) || typeof color !== 'string' || color.length !== 7) return null;
    if (!HEX_COLOR.test(color)) return null;
    tokens[key] = color.toLowerCase();
  }
  for (const [key, stack] of Object.entries(input)) {
    if (COLOR_KEY_SET.has(key)) continue;
    if (!withFonts || !isFontKey(key) || typeof stack !== 'string') return null;
    const allowedStacks: readonly string[] = Object.values(ALLOWED_FONTS[key]);
    if (!allowedStacks.includes(stack)) return null;
    tokens[key] = stack;
  }
  return tokens as ThemeTokens;
}

function readColorPresets(input: unknown): ColorPreset[] | null {
  if (!isRecord(input)) return null;
  const presets: ColorPreset[] = [];
  for (const [id, value] of Object.entries(input)) {
    if (!PRESET_ID.test(id)) return null;
    const colors = readThemeTokens(value, false);
    if (!colors) return null;
    presets.push({ id, colors });
  }
  // Map 순서에 의존하지 않고 중립을 빈 초안의 첫 샘플로 표시한다.
  return presets.sort(
    (a, b) => Number(b.id === 'neutral') - Number(a.id === 'neutral') || a.id.localeCompare(b.id),
  );
}

function readFontPresets(input: unknown): ThemePreviewDetail['fontPresets'] | null {
  if (!isRecord(input)) return null;
  const fonts: ThemePreviewDetail['fontPresets'] = {
    '--cf-font-sans': [],
    '--cf-font-display': [],
    '--cf-font-serif': [],
  };
  for (const [key, presets] of Object.entries(input)) {
    if (!isFontKey(key) || !isRecord(presets)) return null;
    const allowed: Readonly<Record<string, string>> = ALLOWED_FONTS[key];
    for (const [id, stack] of Object.entries(presets)) {
      if (!Object.hasOwn(allowed, id) || typeof stack !== 'string' || stack !== allowed[id]) {
        return null;
      }
      fonts[key].push({ id, stack });
    }
  }
  return fonts;
}

function isRevision(value: unknown): value is number | null | undefined {
  return (
    value === undefined ||
    value === null ||
    (typeof value === 'number' && Number.isSafeInteger(value) && value >= 0)
  );
}

function readDetail(input: unknown): ThemePreviewDetail | null {
  if (!isRecord(input)) return null;
  const { version, publishedRevision, draft, colorPresets, fontPresets } = input;
  if (!isRevision(version) || !isRevision(publishedRevision)) return null;
  const colors = readColorPresets(colorPresets);
  const fonts = readFontPresets(fontPresets);
  if (!colors || !fonts || !isRecord(draft)) return null;
  const tokens = readThemeTokens(draft);
  if (!tokens && Object.keys(draft).length > 0) return null;
  return { version, publishedRevision, draft: tokens, colorPresets: colors, fontPresets: fonts };
}

export async function loadThemePreview(signal: AbortSignal): Promise<LoadResult> {
  try {
    const body = await apiFetch<unknown>(STORE_THEME_PATH, {
      method: 'GET',
      cache: 'no-store',
      signal,
    });
    const detail = readDetail(body);
    return detail ? { kind: 'ready', detail } : { kind: 'invalid' };
  } catch (cause) {
    const denied = accessDeniedOf(cause);
    if (denied) return { kind: 'denied', denied };
    if (cause instanceof ApiError) {
      if (cause.status === 401) return { kind: 'denied', denied: 'unauthorized' };
      if (cause.status === 403) return { kind: 'denied', denied: 'forbidden' };
      if (cause.kind === 'invalidResponse' && cause.status !== null && cause.status < 300) {
        return { kind: 'invalid' };
      }
    }
    return { kind: 'failed' };
  }
}

export type ThemeHistoryEntry = {
  revision: number;
  tokens: ThemeTokens;
  publishedAt: string;
};

type HistoryResult =
  | { kind: 'ready'; entries: ThemeHistoryEntry[]; page: number; totalPages: number }
  | { kind: 'denied'; denied: AccessDenied }
  | { kind: 'failed' | 'invalid' };

function readPublishedAt(value: unknown): string | null {
  if (
    typeof value !== 'string' ||
    value.length > 30 ||
    !/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?Z(?![\s\S])/.test(value)
  ) {
    return null;
  }
  const seconds = `${value.slice(0, 19)}Z`;
  const date = new Date(seconds);
  return Number.isFinite(date.getTime()) && date.toISOString().slice(0, 19) === value.slice(0, 19)
    ? seconds
    : null;
}

function readHistory(
  input: unknown,
  requestedPage: number,
): PageResponse<ThemeHistoryEntry> | null {
  if (!isRecord(input)) return null;
  const { contents, page, size, totalElements, totalPages } = input;
  if (
    page !== requestedPage ||
    size !== HISTORY_SIZE ||
    typeof totalElements !== 'number' ||
    !Number.isSafeInteger(totalElements) ||
    totalElements < 0 ||
    totalPages !== Math.ceil(totalElements / HISTORY_SIZE) ||
    totalPages > MAX_HISTORY_PAGE + 1 ||
    !Array.isArray(contents) ||
    contents.length !== Math.max(0, Math.min(size, totalElements - page * size))
  ) {
    return null;
  }
  const entries: ThemeHistoryEntry[] = [];
  let previousRevision = Infinity;
  for (const entry of contents) {
    if (!isRecord(entry)) return null;
    const { revision } = entry;
    if (
      typeof revision !== 'number' ||
      !isPublishedRevision(revision) ||
      revision >= previousRevision
    ) {
      return null;
    }
    const tokens = readThemeTokens(entry.tokens);
    const publishedAt = readPublishedAt(entry.publishedAt);
    if (!tokens || !publishedAt) return null;
    entries.push({ revision, tokens, publishedAt });
    previousRevision = revision;
  }
  return { contents: entries, page, size, totalElements, totalPages };
}

export async function loadThemeHistory(page: number, signal: AbortSignal): Promise<HistoryResult> {
  if (!Number.isSafeInteger(page) || page < 0 || page > MAX_HISTORY_PAGE)
    return { kind: 'invalid' };
  try {
    const body = await apiFetch<unknown>(`${HISTORY_PATH}?page=${page}&size=${HISTORY_SIZE}`, {
      method: 'GET',
      cache: 'no-store',
      signal,
    });
    const history = readHistory(body, page);
    return history
      ? { kind: 'ready', entries: history.contents, page, totalPages: history.totalPages }
      : { kind: 'invalid' };
  } catch (cause) {
    if (cause instanceof ApiError) {
      if (cause.status === 401) return { kind: 'denied', denied: 'unauthorized' };
      if (cause.status === 403) return { kind: 'denied', denied: 'forbidden' };
      if (cause.kind === 'invalidResponse' && cause.status !== null && cause.status < 300) {
        return { kind: 'invalid' };
      }
    }
    return { kind: 'failed' };
  }
}

// BE StoreThemeTokens의 일반 텍스트 대비 조합. 4.5:1 판정은 반올림 전 값으로 한다.
const CONTRAST_PAIRS = [
  ['fg', 'bg'],
  ['muted-fg', 'bg'],
  ['fg', 'muted'],
  ['muted-fg', 'muted'],
  ['primary-fg', 'primary'],
  ['accent-fg', 'accent'],
  ['fg', 'accent'],
  ['primary', 'bg'],
  ['primary', 'muted'],
  ['danger', 'bg'],
  ['danger', 'muted'],
] as const;
export type ContrastColor = (typeof CONTRAST_PAIRS)[number][number];

function luminance(hex: string): number {
  const rgb = Number.parseInt(hex.slice(1), 16);
  const linear = (channel: number) => {
    const value = channel / 255;
    return value <= 0.04045 ? value / 12.92 : ((value + 0.055) / 1.055) ** 2.4;
  };
  return (
    0.2126 * linear(rgb >> 16) + 0.7152 * linear((rgb >> 8) & 255) + 0.0722 * linear(rgb & 255)
  );
}

export function themeContrastWarnings(palette: ThemePalette) {
  return CONTRAST_PAIRS.flatMap(([foreground, background]) => {
    const first = luminance(palette[`--cf-color-${foreground}`]);
    const second = luminance(palette[`--cf-color-${background}`]);
    const ratio = (Math.max(first, second) + 0.05) / (Math.min(first, second) + 0.05);
    return ratio < 4.5 ? [{ foreground, background, ratio }] : [];
  });
}

type ThemeDraftRequest = {
  expectedVersion: number | null;
  colors: ThemePalette;
  fontPresets?: Partial<Record<FontKey, string>>;
};

type DraftRequestResult =
  | {
      kind: 'ready';
      request: ThemeDraftRequest;
      tokens: ThemeTokens;
      savedVersion: number;
      publishedRevision: ThemePreviewDetail['publishedRevision'];
    }
  | { kind: 'version' | 'tokens' | 'contrast' | 'font' };

export function themeDraftVersion(detail: ThemePreviewDetail): number | null | undefined {
  const { version, draft } = detail;
  if (version === null) return draft === null ? null : undefined;
  return draft && isRevision(version) ? version : undefined;
}

export function sameThemeTokens(left: ThemeTokens, right: ThemeTokens): boolean {
  return (
    COLOR_KEYS.every((key) => left[key] === right[key]) &&
    FONT_KEYS.every((key) => left[key] === right[key])
  );
}

function isPublishedRevision(value: unknown): value is number | null {
  return value === null || (typeof value === 'number' && isRevision(value) && value > 0);
}

export function themePublicationStateKnown(detail: ThemePreviewDetail): boolean {
  const version = themeDraftVersion(detail);
  return version === null
    ? detail.publishedRevision === null
    : version !== undefined && isPublishedRevision(detail.publishedRevision);
}

export type ThemePublicationTarget = {
  expectedVersion: number;
  publishedRevision: number | null;
  tokens: ThemeTokens;
};

export function themePublicationTarget(
  detail: ThemePreviewDetail,
  selection: unknown,
): ThemePublicationTarget | null {
  const { draft, publishedRevision } = detail;
  const expectedVersion = themeDraftVersion(detail);
  const tokens = readThemeTokens(selection);
  if (
    typeof expectedVersion !== 'number' ||
    !isPublishedRevision(publishedRevision) ||
    !draft ||
    !tokens ||
    !sameThemeTokens(tokens, draft) ||
    themeContrastWarnings(tokens).length > 0
  ) {
    return null;
  }
  return { expectedVersion, publishedRevision, tokens };
}

export type ThemeRestorationTarget = {
  expectedVersion: number;
  publishedRevision: number;
  revision: number;
  tokens: ThemeTokens;
  matchesDraft: boolean;
};

export function themeRestorationTarget(
  detail: ThemePreviewDetail,
  { revision, tokens }: ThemeHistoryEntry,
): ThemeRestorationTarget | null {
  const { draft, publishedRevision } = detail;
  const expectedVersion = themeDraftVersion(detail);
  if (
    typeof expectedVersion !== 'number' ||
    !draft ||
    typeof publishedRevision !== 'number' ||
    !isPublishedRevision(publishedRevision) ||
    !isPublishedRevision(revision) ||
    revision > publishedRevision
  ) {
    return null;
  }
  return {
    expectedVersion,
    publishedRevision,
    revision,
    tokens,
    matchesDraft: sameThemeTokens(draft, tokens),
  };
}

export function themeDraftRequest(detail: ThemePreviewDetail, tokens: unknown): DraftRequestResult {
  const expectedVersion = themeDraftVersion(detail);
  if (expectedVersion === undefined) return { kind: 'version' };

  const safeTokens = readThemeTokens(tokens);
  if (!safeTokens) return { kind: 'tokens' };
  if (themeContrastWarnings(safeTokens).length) return { kind: 'contrast' };

  const colors = {} as ThemePalette;
  for (const key of COLOR_KEYS) colors[key] = safeTokens[key];

  const fontPresets: NonNullable<ThemeDraftRequest['fontPresets']> = {};
  for (const key of FONT_KEYS) {
    const stack = safeTokens[key];
    if (stack === undefined) continue;
    const preset = detail.fontPresets[key].find((item) => item.stack === stack);
    if (!preset || !Object.hasOwn(ALLOWED_FONTS[key], preset.id)) return { kind: 'font' };
    const allowed: Readonly<Record<string, string>> = ALLOWED_FONTS[key];
    if (allowed[preset.id] !== stack) return { kind: 'font' };
    fontPresets[key] = preset.id;
  }

  const request: ThemeDraftRequest = { expectedVersion, colors };
  if (Object.keys(fontPresets).length) request.fontPresets = fontPresets;
  // 첫 저장은 버전 0, 같은 토큰의 저장은 기존 편집 버전을 유지한다.
  const savedVersion =
    expectedVersion === null
      ? 0
      : detail.draft && sameThemeTokens(safeTokens, detail.draft)
        ? expectedVersion
        : expectedVersion + 1;
  return {
    kind: 'ready',
    request,
    tokens: safeTokens,
    savedVersion,
    publishedRevision: detail.publishedRevision,
  };
}

type SaveResult =
  | { kind: 'saved'; detail: ThemePreviewDetail }
  | { kind: 'conflict' | 'unknownOutcome' }
  | { kind: 'error'; message: string };

export async function saveThemeDraft(
  {
    request,
    tokens,
    savedVersion,
    publishedRevision,
  }: Extract<DraftRequestResult, { kind: 'ready' }>,
  signal: AbortSignal,
): Promise<SaveResult> {
  try {
    const body = await apiFetch<unknown>(STORE_THEME_PATH, {
      method: 'PUT',
      json: request,
      signal,
    });
    const detail = readDetail(body);
    return detail?.draft &&
      detail.version === savedVersion &&
      (publishedRevision === undefined || detail.publishedRevision === publishedRevision) &&
      sameThemeTokens(tokens, detail.draft)
      ? { kind: 'saved', detail }
      : { kind: 'unknownOutcome' };
  } catch (cause) {
    if (!(cause instanceof ApiError)) return { kind: 'unknownOutcome' };
    if (cause.status === 401) return { kind: 'error', message: SESSION_EXPIRED_ON_SAVE };
    if (cause.status === 403) return { kind: 'error', message: FORBIDDEN_TITLE };
    if (cause.status === 409 || cause.code === 'STORE_THEME_001') return { kind: 'conflict' };
    if (cause.status === null || cause.status < 300 || cause.status >= 500) {
      return { kind: 'unknownOutcome' };
    }
    return {
      kind: 'error',
      message:
        cause.fieldErrors.map(({ message }) => message).join(' ') || cause.message || SAVE_FAILED,
    };
  }
}

type PublicationResult =
  | { kind: 'published' | 'unchanged'; detail: ThemePreviewDetail }
  | { kind: 'conflict' | 'unknownOutcome' }
  | { kind: 'error'; message: string };

/** 두 번호가 바로 다음 값이면 그 사이에 다른 초안 쓰기가 없었다. */
export function isNextThemePublication(
  { expectedVersion, publishedRevision, tokens }: ThemePublicationTarget,
  detail: ThemePreviewDetail,
): boolean {
  return (
    detail.version === expectedVersion + 1 &&
    detail.publishedRevision === (publishedRevision ?? 0) + 1 &&
    detail.draft !== null &&
    sameThemeTokens(tokens, detail.draft)
  );
}

export async function publishThemeDraft(
  target: ThemePublicationTarget,
  signal: AbortSignal,
): Promise<PublicationResult> {
  const { expectedVersion, publishedRevision, tokens } = target;
  try {
    const body = await apiFetch<unknown>(`${STORE_THEME_PATH}/publication`, {
      method: 'POST',
      json: { expectedVersion },
      signal,
    });
    const detail = readDetail(body);
    if (!detail?.draft || !sameThemeTokens(tokens, detail.draft)) {
      return { kind: 'unknownOutcome' };
    }
    if (
      publishedRevision !== null &&
      detail.version === expectedVersion &&
      detail.publishedRevision === publishedRevision
    ) {
      return { kind: 'unchanged', detail };
    }
    if (isNextThemePublication(target, detail)) {
      return { kind: 'published', detail };
    }
    return { kind: 'unknownOutcome' };
  } catch (cause) {
    if (!(cause instanceof ApiError)) return { kind: 'unknownOutcome' };
    if (cause.status === 401) {
      return {
        kind: 'error',
        message: '로그인이 만료되어 게시하지 못했습니다. 새 탭에서 어드민에 다시 로그인해 주세요.',
      };
    }
    if (cause.status === 403) return { kind: 'error', message: FORBIDDEN_TITLE };
    if (cause.status === 409) return { kind: 'conflict' };
    if (cause.status === null || cause.status < 300 || cause.status >= 500) {
      return { kind: 'unknownOutcome' };
    }
    return {
      kind: 'error',
      message:
        cause.fieldErrors.map(({ message }) => message).join(' ') ||
        cause.message ||
        '게시하지 못했습니다. 잠시 후 다시 시도해 주세요.',
    };
  }
}

type RestorationResult =
  | { kind: 'restored'; detail: ThemePreviewDetail }
  | { kind: 'conflict' | 'unknownOutcome' }
  | { kind: 'error'; message: string };

export async function restoreThemeDraft(
  { expectedVersion, publishedRevision, revision, tokens, matchesDraft }: ThemeRestorationTarget,
  signal: AbortSignal,
): Promise<RestorationResult> {
  try {
    const body = await apiFetch<unknown>(`${HISTORY_PATH}/${revision}/restoration`, {
      method: 'POST',
      json: { expectedVersion },
      signal,
    });
    const detail = readDetail(body);
    if (
      !detail?.draft ||
      !sameThemeTokens(detail.draft, tokens) ||
      detail.publishedRevision !== publishedRevision ||
      detail.version !== expectedVersion + Number(!matchesDraft)
    ) {
      return { kind: 'unknownOutcome' };
    }
    return { kind: 'restored', detail };
  } catch (cause) {
    if (!(cause instanceof ApiError)) return { kind: 'unknownOutcome' };
    if (cause.status === 401) {
      return {
        kind: 'error',
        message: '로그인이 만료되어 복원하지 못했습니다. 새 탭에서 어드민에 다시 로그인해 주세요.',
      };
    }
    if (cause.status === 403) return { kind: 'error', message: FORBIDDEN_TITLE };
    if (cause.status === 404) {
      return {
        kind: 'error',
        message: '해당 게시 이력이 없습니다. 게시 이력을 다시 불러와 주세요.',
      };
    }
    if (cause.status === 409) return { kind: 'conflict' };
    if (cause.status === null || cause.status < 300 || cause.status >= 500) {
      return { kind: 'unknownOutcome' };
    }
    return { kind: 'error', message: '초안으로 복원하지 못했습니다. 잠시 후 다시 시도해 주세요.' };
  }
}
