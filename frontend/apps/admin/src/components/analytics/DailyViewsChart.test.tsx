import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import type { DailyViews } from '@/lib/analytics/types';
import { estimateTextWidth, fillDailyViews } from '@/lib/analytics/series';
import { DailyViewsChart, DailyViewsTable, tooltipText } from './DailyViewsChart';

const PERIOD = { from: '2026-11-01', to: '2026-11-07' };
const DAYS = fillDailyViews(PERIOD, [
  { day: '2026-11-02', views: 4 },
  { day: '2026-11-05', views: 3 },
]);

const chart = (days: readonly DailyViews[], table = false) =>
  renderToStaticMarkup(
    <DailyViewsChart days={days} label="치마" table={table} onTableChange={() => undefined} />,
  );

/** `<text ... x="..." ...>글자</text>` 들 */
function texts(html: string) {
  return [...html.matchAll(/<text([^>]*)>([^<]*)<\/text>/g)].map(([, attrs = '', text = '']) => ({
    x: Number(/ x="([^"]+)"/.exec(attrs)?.[1]),
    anchor: / text-anchor="([^"]+)"/.exec(attrs)?.[1],
    dayLabel: attrs.includes('data-day-label'),
    text,
  }));
}

describe('DailyViewsChart', () => {
  it('합계 · 일평균, 0 인 날까지 기간 전체의 맞힘 영역, 토큰 클래스만 쓴다', () => {
    const html = chart(DAYS);
    expect(html).toContain('합계');
    expect(html).toContain('7회');
    expect(html).toContain('일평균');
    expect(html).toContain('viewBox="0 0 360 200"');
    // 조회가 있는 날만 막대, 맞힘 영역은 7일 모두
    expect(html.match(/<path d="M/g)).toHaveLength(2);
    expect(html.match(/data-hit=""/g)).toHaveLength(7);
    expect(html).toContain('fill-primary');
    expect(html).toContain('stroke-border');
    expect(html).toContain('aria-label="치마 일별 조회수 차트');
    expect(html).toContain('aria-pressed="false"');
    expect(html).not.toMatch(/#[0-9a-f]{3,6}\b/i);
  });

  it('세로 눈금은 0 · 2 · 4', () => {
    const ticks = texts(chart(DAYS)).filter((text) => !text.dayLabel);
    expect(ticks.map((tick) => tick.text)).toEqual(['0', '2', '4']);
  });

  it('31일 기간 — 날짜 라벨은 최대 6개, 양 끝은 안쪽으로 맞춰 viewBox 를 넘지 않는다', () => {
    const month = fillDailyViews({ from: '2026-12-01', to: '2026-12-31' }, []);
    const labels = texts(chart(month)).filter((text) => text.dayLabel);
    expect(labels.length).toBeLessThanOrEqual(6);
    expect(labels[0]).toMatchObject({ text: '12.1', anchor: 'start' });
    expect(labels.at(-1)).toMatchObject({ text: '12.31', anchor: 'end', x: 356 });
    for (const label of labels.slice(1, -1)) expect(label.anchor).toBe('middle');
  });

  it('큰 값(12,345) — 세로축 라벨이 왼쪽 밖으로 잘리지 않는다', () => {
    const big = fillDailyViews({ from: '2026-11-01', to: '2026-11-03' }, [
      { day: '2026-11-02', views: 12345 },
    ]);
    const ticks = texts(chart(big)).filter((text) => !text.dayLabel);
    expect(ticks.map((tick) => tick.text)).toEqual(['0', '5,000', '10,000', '15,000']);
    for (const tick of ticks) {
      // 오른쪽 맞춤이므로 왼쪽 끝 = x − 글자 폭
      expect(tick.anchor).toBe('end');
      expect(tick.x - estimateTextWidth(tick.text, 11)).toBeGreaterThanOrEqual(0);
    }
  });

  it('표 보기는 날짜 · 조회수를 모두 글자로 보이고, 말풍선 문구는 "11월 2일 · 4회" 다', () => {
    expect(chart(DAYS, true)).toContain('aria-pressed="true"');
    const html = renderToStaticMarkup(<DailyViewsTable days={DAYS} label="치마" />);
    expect(html).toContain('<caption class="sr-only">치마 일별 조회수</caption>');
    expect(html.match(/<tr/g)).toHaveLength(8);
    expect(html).toContain('11월 3일');
    expect(tooltipText({ day: '2026-11-02', views: 4 })).toBe('11월 2일 · 4회');
  });
});
