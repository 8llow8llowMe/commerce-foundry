import { describe, expect, it } from 'vitest';
import {
  addDays,
  analyticsHref,
  defaultPeriod,
  earliestDay,
  formatDay,
  formatPeriod,
  formatShortDay,
  isDateOnly,
  matchQuickRanges,
  parsePeriodQuery,
  periodDays,
  periodLength,
  quickRange,
  seoulToday,
  validatePeriod,
} from './period';

describe('seoulToday', () => {
  it('브라우저 시간대가 아니라 한국 날짜다 — UTC 15시는 한국 다음 날 0시', () => {
    expect(seoulToday(new Date('2026-11-29T14:59:59Z'))).toBe('2026-11-29');
    expect(seoulToday(new Date('2026-11-29T15:00:00Z'))).toBe('2026-11-30');
    expect(seoulToday(new Date('2026-12-31T15:00:00Z'))).toBe('2027-01-01');
  });
});

describe('isDateOnly · addDays · periodDays', () => {
  it('달력에 있는 YYYY-MM-DD 만 받는다', () => {
    expect(isDateOnly('2026-02-28')).toBe(true);
    expect(isDateOnly('2028-02-29')).toBe(true);
    expect(isDateOnly('2026-02-29')).toBe(false);
    expect(isDateOnly('2026-2-1')).toBe(false);
    expect(isDateOnly('2026-11-31')).toBe(false);
    expect(isDateOnly(undefined)).toBe(false);
  });

  it('월 · 해 경계를 넘어 날짜를 더한다', () => {
    expect(addDays('2026-11-30', 1)).toBe('2026-12-01');
    expect(addDays('2027-01-01', -1)).toBe('2026-12-31');
    expect(addDays('2028-03-01', -1)).toBe('2028-02-29');
  });

  it('기간의 모든 날짜는 양 끝을 포함한다', () => {
    expect(periodDays({ from: '2026-11-29', to: '2026-12-02' })).toEqual([
      '2026-11-29',
      '2026-11-30',
      '2026-12-01',
      '2026-12-02',
    ]);
    expect(periodLength({ from: '2026-11-01', to: '2026-11-30' })).toBe(30);
    expect(periodDays({ from: '2026-11-02', to: '2026-11-01' })).toEqual([]);
  });
});

describe('quickRange', () => {
  const today = '2026-11-29';

  it('최근 7일 · 30일은 오늘을 포함해 센다', () => {
    expect(quickRange('last7', today)).toEqual({ from: '2026-11-23', to: today });
    expect(quickRange('last30', today)).toEqual({ from: '2026-10-31', to: today });
    expect(periodLength(quickRange('last30', today))).toBe(30);
  });

  it('이번 달은 1일 ~ 오늘, 기본 기간이다', () => {
    expect(quickRange('thisMonth', today)).toEqual({ from: '2026-11-01', to: today });
    expect(defaultPeriod(today)).toEqual(quickRange('thisMonth', today));
    expect(quickRange('thisMonth', '2026-11-01')).toEqual({ from: '2026-11-01', to: '2026-11-01' });
  });

  it('지난 달은 그 달 1일 ~ 말일이고 31일을 넘지 않는다', () => {
    expect(quickRange('lastMonth', today)).toEqual({ from: '2026-10-01', to: '2026-10-31' });
    expect(quickRange('lastMonth', '2027-01-15')).toEqual({
      from: '2026-12-01',
      to: '2026-12-31',
    });
    expect(quickRange('lastMonth', '2028-03-31')).toEqual({
      from: '2028-02-01',
      to: '2028-02-29',
    });
  });

  it('모든 빠른 선택은 검사를 지난다(월말 · 연초 포함)', () => {
    for (const day of ['2026-11-29', '2026-03-31', '2027-01-01', '2028-02-29']) {
      for (const kind of ['last7', 'last30', 'thisMonth', 'lastMonth'] as const) {
        const range = quickRange(kind, day);
        expect(validatePeriod(range.from, range.to, day), `${kind} @ ${day}`).toBeNull();
      }
    }
  });

  it('지금 기간과 같은 빠른 선택을 찾고, 직접 고른 기간이면 빈 배열', () => {
    expect(matchQuickRanges({ from: '2026-11-01', to: today }, today)).toEqual(['thisMonth']);
    expect(matchQuickRanges({ from: '2026-11-23', to: today }, today)).toEqual(['last7']);
    expect(matchQuickRanges({ from: '2026-11-02', to: today }, today)).toEqual([]);
  });

  it('겹치는 날에는 같은 기간의 빠른 선택을 모두 찾는다 — 7일의 이번 달 · 30일의 이번 달', () => {
    expect(matchQuickRanges({ from: '2026-11-01', to: '2026-11-07' }, '2026-11-07')).toEqual([
      'last7',
      'thisMonth',
    ]);
    expect(matchQuickRanges({ from: '2026-11-01', to: '2026-11-30' }, '2026-11-30')).toEqual([
      'last30',
      'thisMonth',
    ]);
    // 31일까지 있는 달의 30일은 최근 30일(1일 ~ 30일)과 이번 달이 같다, 31일은 겹치지 않는다
    expect(matchQuickRanges({ from: '2026-12-01', to: '2026-12-30' }, '2026-12-30')).toEqual([
      'last30',
      'thisMonth',
    ]);
    expect(matchQuickRanges({ from: '2026-12-01', to: '2026-12-31' }, '2026-12-31')).toEqual([
      'thisMonth',
    ]);
    expect(matchQuickRanges({ from: '2026-11-01', to: '2026-11-08' }, '2026-11-08')).toEqual([
      'thisMonth',
    ]);
  });
});

describe('validatePeriod', () => {
  const today = '2026-11-29';

  it('통과하면 null', () => {
    expect(validatePeriod('2026-11-01', '2026-11-29', today)).toBeNull();
    expect(validatePeriod('2026-10-30', '2026-11-29', today)).toBeNull(); // 31일
  });

  it('빈 값 · 틀린 날짜 · 시작이 뒤 · 미래 · 31일 초과 · 보관 기간 밖을 가른다', () => {
    expect(validatePeriod('', '2026-11-29', today)).toBe('missing');
    expect(validatePeriod('2026-11-31', '2026-11-29', today)).toBe('missing');
    expect(validatePeriod('2026-11-20', '2026-11-10', today)).toBe('inverted');
    expect(validatePeriod('2026-11-20', '2026-11-30', today)).toBe('future');
    expect(validatePeriod('2026-10-29', '2026-11-28', today)).toBeNull(); // 31일
    expect(validatePeriod('2026-10-28', '2026-11-28', today)).toBe('tooLong'); // 32일
    expect(validatePeriod('2026-10-29', '2026-11-29', today)).toBe('tooLong'); // 32일
    expect(earliestDay(today)).toBe('2025-10-26');
    expect(validatePeriod('2025-10-26', '2025-10-30', today)).toBeNull();
    expect(validatePeriod('2025-10-25', '2025-10-30', today)).toBe('tooOld');
  });
});

describe('parsePeriodQuery · analyticsHref', () => {
  const today = '2026-11-29';

  it('기간이 없으면 이번 달이다', () => {
    expect(parsePeriodQuery({}, today)).toEqual({
      period: { from: '2026-11-01', to: today },
      adjusted: false,
    });
  });

  it('맞는 기간은 그대로, 틀린 기간은 이번 달로 돌리고 알린다', () => {
    expect(parsePeriodQuery({ from: '2026-11-10', to: '2026-11-20' }, today)).toEqual({
      period: { from: '2026-11-10', to: '2026-11-20' },
      adjusted: false,
    });
    for (const params of [
      { from: '2026-11-10' },
      { to: '2026-11-20' },
      { from: '', to: '' },
      { from: '2026-09-01', to: '2026-11-20' },
      { from: '2026-11-10', to: '2026-12-01' },
      { from: ['2026-11-20', 'x'], to: '2026-11-10' },
    ]) {
      expect(parsePeriodQuery(params, today)).toEqual({
        period: { from: '2026-11-01', to: today },
        adjusted: true,
      });
    }
  });

  it('주소는 늘 기간을 싣는다', () => {
    expect(analyticsHref({ from: '2026-11-01', to: '2026-11-29' })).toBe(
      '/analytics?from=2026-11-01&to=2026-11-29',
    );
  });
});

describe('표시', () => {
  it('날짜 · 기간을 업무 문구로', () => {
    expect(formatDay('2026-11-27')).toBe('11월 27일');
    expect(formatShortDay('2026-01-05')).toBe('1.5');
    expect(formatPeriod({ from: '2026-11-01', to: '2026-11-29' })).toBe(
      '2026년 11월 1일 ~ 11월 29일 · 29일간',
    );
    expect(formatPeriod({ from: '2026-12-15', to: '2027-01-10' })).toBe(
      '2026년 12월 15일 ~ 2027년 1월 10일 · 27일간',
    );
  });
});
