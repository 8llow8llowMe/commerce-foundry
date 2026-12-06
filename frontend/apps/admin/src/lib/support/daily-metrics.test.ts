import { describe, expect, it } from 'vitest';
import { defaultMetricsPeriod, metricsPeriodError, parseMetricsDays } from './daily-metrics';

describe('서울 달력 기간', () => {
  it('UTC 날짜 대신 서울 자정에서 기본 최근 7일의 종료일을 바꾼다', () => {
    expect(defaultMetricsPeriod(new Date('2026-12-05T14:59:59Z'))).toEqual({
      from: '2026-11-28',
      to: '2026-12-05',
    });
    expect(defaultMetricsPeriod(new Date('2026-12-05T15:00:00Z'))).toEqual({
      from: '2026-11-29',
      to: '2026-12-06',
    });
  });

  it.each([
    ['0001-01-01', '0001-01-02', null],
    ['2024-02-29', '2024-03-01', null],
    ['2026-11-01', '2026-12-02', null],
    ['9999-12-30', '9999-12-31', null],
    ['2026-11-01', '2026-12-03', 'SUPPORT_124'],
    ['2026-11-01', '2026-11-01', 'SUPPORT_124'],
    ['2026-11-02', '2026-11-01', 'SUPPORT_124'],
    ['0000-01-01', '0000-01-02', 'SUPPORT_124'],
    ['2026-02-29', '2026-03-01', 'SUPPORT_198'],
    ['2026-11-01T00:00:00Z', '2026-12-01', 'SUPPORT_198'],
    ['', '2026-12-01', 'SUPPORT_199'],
  ])('[%s, %s)는 %s', (from, to, error) => {
    expect(metricsPeriodError({ from, to })).toBe(error);
  });
});

it('날짜 행이나 서울 시간대가 없으면 미집계나 0건으로 채우지 않는다', () => {
  const period = { from: '2026-11-01', to: '2026-11-02' };
  expect(parseMetricsDays({ ...period, zone: 'Asia/Seoul', days: [] }, period)).toBeNull();
  expect(parseMetricsDays({ ...period, zone: 'UTC', days: [{}] }, period)).toBeNull();
  expect(
    parseMetricsDays(
      {
        ...period,
        zone: 'Asia/Seoul',
        days: [{ metricDate: period.from, asOf: null }],
      },
      period,
    ),
  ).toBeNull();
});
