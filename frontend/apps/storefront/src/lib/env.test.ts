import { afterEach, describe, expect, it, vi } from 'vitest';
import { isFlagOn, migratedMemberNoticeEnabled, supportGuestEnabled } from './env';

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

describe('supportGuestEnabled', () => {
  afterEach(() => vi.unstubAllEnvs());

  it.each([
    ['true', 'true', true],
    ['true', 'TRUE', false],
    ['true', '1', false],
    ['true', ' true', false],
    ['true', '', false],
    ['true', undefined, false],
    ['false', 'true', false],
    [undefined, 'true', false],
    [undefined, undefined, false],
  ])('위젯 %j · 비회원 %j → %s (요청마다 읽는다)', (widget, guest, expected) => {
    vi.stubEnv('STOREFRONT_SUPPORT_WIDGET_ENABLED', widget);
    vi.stubEnv('STOREFRONT_SUPPORT_GUEST_ENABLED', guest);
    expect(supportGuestEnabled()).toBe(expected);
  });
});

describe('migratedMemberNoticeEnabled', () => {
  afterEach(() => vi.unstubAllEnvs());

  it.each([
    ['true', true],
    ['TRUE', false],
    ['1', false],
    ['', false],
    [undefined, false],
  ])('MIGRATED_MEMBER_NOTICE_ENABLED=%j → %s (기본 꺼짐, 요청마다 읽는다)', (value, expected) => {
    vi.stubEnv('MIGRATED_MEMBER_NOTICE_ENABLED', value);
    expect(migratedMemberNoticeEnabled()).toBe(expected);
  });
});
