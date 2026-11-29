import { describe, expect, it } from 'vitest';
import {
  axisLeftMargin,
  barPercent,
  dayLabelAnchor,
  estimateTextWidth,
  fillDailyViews,
  formatAverage,
  formatCount,
  labelStride,
  niceTicks,
  rankingRows,
  summarizeDaily,
  topRoundedBarPath,
} from './series';

describe('축 라벨 자리', () => {
  it('날짜 라벨은 첫날 왼쪽 · 마지막 날 오른쪽 맞춤, 나머지는 가운데', () => {
    expect(dayLabelAnchor(0, 31)).toBe('start');
    expect(dayLabelAnchor(12, 31)).toBe('middle');
    expect(dayLabelAnchor(30, 31)).toBe('end');
    expect(dayLabelAnchor(0, 1)).toBe('start');
  });

  it('왼쪽 여백은 가장 긴 눈금 라벨에 맞춘다', () => {
    expect(estimateTextWidth('15,000', 11)).toBe(41);
    expect(axisLeftMargin([0, 2, 4], 11, 6)).toBe(estimateTextWidth('4', 11) + 8);
    expect(axisLeftMargin([0, 5000, 10000, 15000], 11, 6)).toBe(41 + 8);
    expect(axisLeftMargin([0, 500_000, 1_000_000], 11, 6)).toBe(
      estimateTextWidth('1,000,000', 11) + 8,
    );
  });
});

describe('rankingRows', () => {
  it('서버 순서를 두고, 같은 조회수는 같은 순위다 · 막대는 1위 대비 비율', () => {
    expect(
      rankingRows([
        { productId: '1', views: 40 },
        { productId: '2', views: 20 },
        { productId: '3', views: 20 },
        { productId: '4', views: 10 },
      ]),
    ).toEqual([
      { productId: '1', views: 40, rank: 1, ratio: 1 },
      { productId: '2', views: 20, rank: 2, ratio: 0.5 },
      { productId: '3', views: 20, rank: 2, ratio: 0.5 },
      { productId: '4', views: 10, rank: 4, ratio: 0.25 },
    ]);
  });

  it('빈 순위 · 1위가 0 이어도 깨지지 않는다', () => {
    expect(rankingRows([])).toEqual([]);
    expect(rankingRows([{ productId: '1', views: 0 }])).toEqual([
      { productId: '1', views: 0, rank: 1, ratio: 0 },
    ]);
  });

  it('막대 길이는 퍼센트, 조회가 있으면 최소 1%', () => {
    expect(barPercent({ ratio: 1, views: 40 })).toBe(100);
    expect(barPercent({ ratio: 0.333333, views: 1 })).toBe(33.3);
    expect(barPercent({ ratio: 0.001, views: 1 })).toBe(1);
    expect(barPercent({ ratio: 0, views: 0 })).toBe(0);
  });
});

describe('fillDailyViews', () => {
  const period = { from: '2026-11-27', to: '2026-12-01' };

  it('서버가 뺀 0 인 날을 기간 전체에 걸쳐 채운다', () => {
    expect(
      fillDailyViews(period, [
        { day: '2026-11-28', views: 4 },
        { day: '2026-12-01', views: 1 },
      ]),
    ).toEqual([
      { day: '2026-11-27', views: 0 },
      { day: '2026-11-28', views: 4 },
      { day: '2026-11-29', views: 0 },
      { day: '2026-11-30', views: 0 },
      { day: '2026-12-01', views: 1 },
    ]);
  });

  it('응답이 비면 모두 0, 기간 밖 날짜는 버리고 같은 날은 더한다', () => {
    expect(fillDailyViews(period, []).every((day) => day.views === 0)).toBe(true);
    expect(fillDailyViews(period, []).map((day) => day.day)).toHaveLength(5);
    const filled = fillDailyViews(period, [
      { day: '2026-11-26', views: 9 },
      { day: '2026-11-29', views: 2 },
      { day: '2026-11-29', views: 3 },
    ]);
    expect(filled.find((day) => day.day === '2026-11-29')?.views).toBe(5);
    expect(summarizeDaily(filled).total).toBe(5);
  });
});

describe('summarizeDaily', () => {
  it('합계와 0 인 날을 포함한 일평균', () => {
    expect(
      summarizeDaily([
        { day: '2026-11-01', views: 3 },
        { day: '2026-11-02', views: 0 },
        { day: '2026-11-03', views: 4 },
      ]),
    ).toEqual({ total: 7, average: 7 / 3 });
    expect(summarizeDaily([])).toEqual({ total: 0, average: 0 });
    expect(formatAverage(7 / 3)).toBe('2.3');
    expect(formatAverage(4)).toBe('4');
    expect(formatCount(12345)).toBe('12,345');
  });
});

describe('niceTicks', () => {
  it('0 과 1 · 2 · 5 간격의 정수 눈금, 맨 위가 최댓값 이상이다', () => {
    expect(niceTicks(4)).toEqual([0, 2, 4]);
    expect(niceTicks(7)).toEqual([0, 5, 10]);
    expect(niceTicks(10)).toEqual([0, 5, 10]);
    expect(niceTicks(120)).toEqual([0, 50, 100, 150]);
    expect(niceTicks(1234)).toEqual([0, 500, 1000, 1500]);
  });

  it('작은 값도 간격은 1 이상, 최댓값 0 이면 [0, 1]', () => {
    expect(niceTicks(1)).toEqual([0, 1]);
    expect(niceTicks(2)).toEqual([0, 1, 2]);
    expect(niceTicks(0)).toEqual([0, 1]);
  });

  it('보조 눈금(0 제외)은 2~4개 안쪽이다', () => {
    for (let max = 1; max <= 5000; max += 7) {
      const ticks = niceTicks(max);
      expect(ticks.at(-1)! >= max).toBe(true);
      expect(ticks.length - 1).toBeLessThanOrEqual(4);
    }
  });
});

describe('labelStride', () => {
  it('라벨이 최대 개수를 넘지 않게 솎는다', () => {
    expect(labelStride(7, 6)).toBe(2);
    expect(labelStride(6, 6)).toBe(1);
    expect(labelStride(31, 6)).toBe(6);
    expect(Math.ceil(31 / labelStride(31, 6))).toBeLessThanOrEqual(6);
    expect(labelStride(0, 6)).toBe(1);
  });
});

describe('topRoundedBarPath', () => {
  it('위쪽 끝만 둥글고 아래는 기준선에 붙는다', () => {
    expect(topRoundedBarPath(10, 20, 8, 50, 4)).toBe(
      'M10,70V24A4,4 0 0 1 14,20H14A4,4 0 0 1 18,24V70Z',
    );
  });

  it('반경은 폭 절반 · 높이를 넘지 않고, 높이 0 이면 그리지 않는다', () => {
    expect(topRoundedBarPath(0, 98, 10, 2, 4)).toBe(
      'M0,100V100A2,2 0 0 1 2,98H8A2,2 0 0 1 10,100V100Z',
    );
    expect(topRoundedBarPath(0, 100, 10, 0, 4)).toBe('');
  });
});
