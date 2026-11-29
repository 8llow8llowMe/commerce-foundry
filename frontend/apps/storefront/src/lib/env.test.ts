import { afterEach, describe, expect, it, vi } from 'vitest';
import { isFlagOn } from './env';

describe('isFlagOn', () => {
  it.each([
    ['true', true],
    ['TRUE', false],
    ['True', false],
    ['1', false],
    ['yes', false],
    [' true', false],
    ['', false],
    [undefined, false],
  ])('%j → %s', (value, expected) => {
    expect(isFlagOn(value)).toBe(expected);
  });
});

describe('visitAnalyticsEnabled', () => {
  afterEach(() => {
    vi.unstubAllEnvs();
    vi.resetModules();
  });

  const load = async (value: string | undefined) => {
    vi.stubEnv('VISIT_ANALYTICS_ENABLED', value);
    vi.resetModules();
    return (await import('./env')).visitAnalyticsEnabled;
  };

  it('VISIT_ANALYTICS_ENABLED=true 일 때만 켜고, 그 밖(TRUE · 1 · 빈 값 · 없음)은 꺼짐이다', async () => {
    expect(await load('true')).toBe(true);
    expect(await load('TRUE')).toBe(false);
    expect(await load('1')).toBe(false);
    expect(await load('')).toBe(false);
    expect(await load(undefined)).toBe(false);
  });
});
