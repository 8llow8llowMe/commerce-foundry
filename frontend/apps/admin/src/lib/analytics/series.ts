import { periodDays, type Period } from './period';
import type { DailyViews, TopProduct } from './types';

/** 순위 표 한 줄. `ratio` 는 1위 조회수 대비 비율(0~1) — 막대 길이다 */
export type RankingRow = TopProduct & { rank: number; ratio: number };

/**
 * 순위 표 줄. 서버 순서(조회수 내림차순)를 그대로 두고, 같은 조회수는 같은 순위다(1 · 2 · 2 · 4).
 * 막대는 1위 값 기준이다 — 1위가 0 이면 모두 0.
 */
export function rankingRows(products: readonly TopProduct[]): RankingRow[] {
  const top = products[0]?.views ?? 0;
  let rank = 0;
  return products.map((product, index) => {
    if (index === 0 || product.views !== products[index - 1]?.views) rank = index + 1;
    return { ...product, rank, ratio: top > 0 ? Math.min(product.views / top, 1) : 0 };
  });
}

/** 순위 막대 길이(%). 조회가 있으면 아주 작아도 보이게 1% 는 둔다 */
export function barPercent(row: Pick<RankingRow, 'ratio' | 'views'>): number {
  if (row.views <= 0) return 0;
  return Math.max(Number((row.ratio * 100).toFixed(1)), 1);
}

/**
 * 서버가 뺀 조회수 0 인 날을 기간 전체에 걸쳐 0 으로 채운다. 기간 밖 날짜는 버리고, 같은 날이 두 번 오면 더한다.
 */
export function fillDailyViews(period: Period, rows: readonly DailyViews[]): DailyViews[] {
  const byDay = new Map<string, number>();
  for (const row of rows) byDay.set(row.day, (byDay.get(row.day) ?? 0) + row.views);
  return periodDays(period).map((day) => ({ day, views: byDay.get(day) ?? 0 }));
}

/** 합계와 일평균(기간 전체 일수로 나눈다, 0 인 날 포함) */
export function summarizeDaily(days: readonly DailyViews[]): { total: number; average: number } {
  const total = days.reduce((sum, day) => sum + day.views, 0);
  return { total, average: days.length > 0 ? total / days.length : 0 };
}

/**
 * 세로축 눈금 — 0 과 1 · 2 · 5 × 10ⁿ 간격의 정수. 맨 위 눈금이 최댓값 이상이고, 0 을 빼고 `target` 개 안팎(2~4)이다.
 * 조회수는 정수라 간격은 1 보다 작아지지 않는다. 최댓값이 0 이면 [0, 1] 이다(빈 차트도 높이를 갖게).
 */
export function niceTicks(max: number, target = 3): number[] {
  if (!(max > 0)) return [0, 1];
  const raw = max / target;
  const magnitude = 10 ** Math.floor(Math.log10(raw));
  const step = Math.max(
    1,
    [1, 2, 5, 10].map((factor) => factor * magnitude).find((candidate) => candidate >= raw) ??
      10 * magnitude,
  );
  const count = Math.ceil(max / step);
  return Array.from({ length: count + 1 }, (_, index) => index * step);
}

/**
 * 날짜 라벨을 몇 칸마다 둘지 — 라벨이 `maxLabels` 개를 넘지 않게 솎는다. 첫날부터 이 간격으로 둔다.
 */
export function labelStride(count: number, maxLabels: number): number {
  if (count <= 0 || maxLabels <= 0) return 1;
  return Math.max(1, Math.ceil(count / maxLabels));
}

/**
 * 날짜 라벨 정렬. 마지막 날은 오른쪽 맞춤, 첫날은 왼쪽 맞춤, 나머지는 가운데 — 양 끝 라벨이 차트 밖으로 잘리지 않게
 * (가운데 맞춤이면 31일 기간의 `12.31` 이 오른쪽 끝에서 잘린다).
 */
export function dayLabelAnchor(index: number, count: number): 'start' | 'middle' | 'end' {
  if (count > 1 && index === count - 1) return 'end';
  if (index === 0) return 'start';
  return 'middle';
}

/**
 * 글자 폭 어림(SVG 단위). 숫자 · 쉼표 · 점만 쓰는 축 라벨용이라 글자 크기의 0.62배로 넉넉히 잡는다
 * (보통 글꼴의 숫자는 0.55~0.6배, 쉼표는 그보다 좁다).
 */
export function estimateTextWidth(text: string, fontSize: number): number {
  return Math.ceil(text.length * fontSize * 0.62);
}

/** 세로축 라벨이 잘리지 않을 왼쪽 여백 — 가장 긴 눈금 라벨 폭 + 라벨과 축 사이 `gap` + 바깥 여유 2 */
export function axisLeftMargin(ticks: readonly number[], fontSize: number, gap: number): number {
  const widest = Math.max(
    0,
    ...ticks.map((tick) => estimateTextWidth(formatCount(tick), fontSize)),
  );
  return widest + gap + 2;
}

/**
 * 위쪽 끝만 둥근 세로 막대(SVG path). 아래는 0 기준선에 붙어 각지다.
 * 둥근 반경은 막대 폭의 절반과 높이를 넘지 않는다 — 낮은 막대가 찌그러지지 않게. 높이가 0 이하면 빈 문자열(그리지 않는다).
 */
export function topRoundedBarPath(
  x: number,
  top: number,
  width: number,
  height: number,
  radius: number,
): string {
  if (!(height > 0) || !(width > 0)) return '';
  const r = Math.min(radius, width / 2, height);
  const f = (value: number) => Number(value.toFixed(2));
  const bottom = f(top + height);
  const arc = `A${f(r)},${f(r)} 0 0 1`;
  return (
    `M${f(x)},${bottom}V${f(top + r)}${arc} ${f(x + r)},${f(top)}` +
    `H${f(x + width - r)}${arc} ${f(x + width)},${f(top + r)}V${bottom}Z`
  );
}

const integer = new Intl.NumberFormat('ko-KR');
const oneDecimal = new Intl.NumberFormat('ko-KR', {
  minimumFractionDigits: 0,
  maximumFractionDigits: 1,
});

/** 조회수 `1,234` */
export function formatCount(value: number): string {
  return integer.format(value);
}

/** 일평균 `3.5` (소수 한 자리까지) */
export function formatAverage(value: number): string {
  return oneDecimal.format(value);
}
