'use client';

import { cx } from '@cf/ui';
import {
  useEffect,
  useRef,
  useState,
  type KeyboardEvent,
  type PointerEvent as ReactPointerEvent,
} from 'react';
import { formatDay, formatShortDay } from '@/lib/analytics/period';
import {
  axisLeftMargin,
  dayLabelAnchor,
  formatAverage,
  formatCount,
  labelStride,
  niceTicks,
  summarizeDaily,
  topRoundedBarPath,
} from '@/lib/analytics/series';
import type { DailyViews } from '@/lib/analytics/types';

/** viewBox 단위. 폭 360 은 375px 화면의 본문 폭과 비슷해 글자가 줄어들지 않는다 — 넓은 화면에서는 같은 비율로 커진다 */
const WIDTH = 360;
const HEIGHT = 200;
const MARGIN_TOP = 12;
const MARGIN_RIGHT = 4;
const MARGIN_BOTTOM = 24;
const PLOT_HEIGHT = HEIGHT - MARGIN_TOP - MARGIN_BOTTOM;
const BASELINE = MARGIN_TOP + PLOT_HEIGHT;
/** 세로축 라벨과 축 사이 */
const TICK_GAP = 6;
/** 막대 사이 간격 · 위쪽 끝 반경 */
const BAR_GAP = 2;
const BAR_RADIUS = 4;
/** 날짜 라벨 최대 개수 — 겹치지 않게 솎는다 */
const MAX_DAY_LABELS = 6;
const FONT_SIZE = 11;

export const tooltipText = (day: DailyViews) =>
  `${formatDay(day.day)} · ${formatCount(day.views)}회`;

type Layout = {
  ticks: number[];
  /** 그림 영역 왼쪽 끝 — 가장 긴 세로축 라벨에 맞춘다(`12,345` 도 잘리지 않게) */
  left: number;
  band: number;
  barWidth: number;
  y: (value: number) => number;
};

function layoutOf(days: readonly DailyViews[]): Layout {
  const ticks = niceTicks(Math.max(0, ...days.map((day) => day.views)));
  const top = ticks.at(-1) ?? 1;
  const left = axisLeftMargin(ticks, FONT_SIZE, TICK_GAP);
  const band = (WIDTH - left - MARGIN_RIGHT) / Math.max(days.length, 1);
  return {
    ticks,
    left,
    band,
    barWidth: Math.max(band - BAR_GAP, 1),
    y: (value) => MARGIN_TOP + PLOT_HEIGHT - (value / top) * PLOT_HEIGHT,
  };
}

/**
 * 한 상품의 일별 조회수 세로 막대(#227). `days` 는 0 인 날까지 채운 기간 전체다(`fillDailyViews`).
 * 계열이 하나라 범례는 없다 — 부모 제목이 상품을 말한다. 색은 토큰 클래스만 쓴다(막대 `fill-primary`, 축 · 글자 `text-muted-fg` 의 currentColor).
 * 막대마다 마우스를 올리거나, 터치로 누르거나, 키보드(차트에 포커스 → ← → · Home · End)로 옮기면 "11월 27일 · 4회" 를 보인다.
 * 터치로 고른 말풍선은 손을 떼도 남고, 차트 밖을 누르거나 포커스가 나가면 닫힌다.
 * 색 · 모양에만 기대지 않게 "표로 보기"(`table`, 상품을 바꿔도 유지되게 부모가 든다)로 같은 값을 표로 본다.
 */
export function DailyViewsChart({
  days,
  label,
  table,
  onTableChange,
}: {
  days: readonly DailyViews[];
  label: string;
  table: boolean;
  onTableChange: (table: boolean) => void;
}) {
  const [active, setActive] = useState<number | null>(null);
  /** 터치로 고정한 말풍선 — 손을 뗄 때 오는 pointerleave 로 닫지 않는다 */
  const [pinned, setPinned] = useState(false);
  const chartRef = useRef<HTMLDivElement>(null);
  const { total, average } = summarizeDaily(days);
  const activeDay = active === null ? undefined : days[active];
  const layout = layoutOf(days);

  useEffect(() => {
    if (!pinned) return;
    const closeOutside = (event: PointerEvent) => {
      if (event.target instanceof Node && chartRef.current?.contains(event.target)) return;
      setPinned(false);
      setActive(null);
    };
    document.addEventListener('pointerdown', closeOutside);
    return () => document.removeEventListener('pointerdown', closeOutside);
  }, [pinned]);

  const pick = (index: number, event: ReactPointerEvent) => {
    setActive(index);
    if (event.pointerType === 'touch') setPinned(true);
  };

  return (
    <div className="flex flex-col gap-3">
      <div className="flex flex-wrap items-baseline justify-between gap-x-4 gap-y-1">
        <dl className="flex gap-4 text-sm tabular-nums">
          <div className="flex gap-1.5">
            <dt className="text-muted-fg">합계</dt>
            <dd>{formatCount(total)}회</dd>
          </div>
          <div className="flex gap-1.5">
            <dt className="text-muted-fg">일평균</dt>
            <dd>{formatAverage(average)}회</dd>
          </div>
        </dl>
        <button
          type="button"
          aria-pressed={table}
          onClick={() => onTableChange(!table)}
          className="text-sm underline-offset-4 hover:underline focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-primary"
        >
          표로 보기
        </button>
      </div>

      {table ? (
        <DailyViewsTable days={days} label={label} />
      ) : (
        <div
          ref={chartRef}
          role="group"
          tabIndex={0}
          aria-label={`${label} 일별 조회수 차트. 왼쪽 · 오른쪽 화살표로 날짜를 옮겨 봅니다.`}
          onFocus={() => setActive((value) => value ?? lastIndex(days))}
          onBlur={() => {
            setPinned(false);
            setActive(null);
          }}
          onKeyDown={(event) => moveActive(event, days.length, setActive)}
          className="relative rounded-md focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-primary"
        >
          <svg
            viewBox={`0 0 ${WIDTH} ${HEIGHT}`}
            aria-hidden="true"
            className="block h-auto w-full"
            onPointerLeave={(event) => {
              if (event.pointerType !== 'touch' && !pinned) setActive(null);
            }}
          >
            <Bars days={days} layout={layout} active={active} onPick={pick} />
          </svg>
          {activeDay && active !== null && (
            <Tooltip index={active} count={days.length} layout={layout} day={activeDay} />
          )}
          <p aria-live="polite" className="sr-only">
            {activeDay ? tooltipText(activeDay) : ''}
          </p>
        </div>
      )}
    </div>
  );
}

function lastIndex(days: readonly DailyViews[]): number | null {
  return days.length > 0 ? days.length - 1 : null;
}

function moveActive(
  event: KeyboardEvent,
  count: number,
  setActive: (update: (value: number | null) => number | null) => void,
) {
  const step: Record<string, (value: number) => number> = {
    ArrowLeft: (value) => Math.max(value - 1, 0),
    ArrowRight: (value) => Math.min(value + 1, count - 1),
    Home: () => 0,
    End: () => count - 1,
  };
  const move = step[event.key];
  if (!move || count === 0) return;
  event.preventDefault();
  setActive((value) => move(value ?? count - 1));
}

function Bars({
  days,
  layout,
  active,
  onPick,
}: {
  days: readonly DailyViews[];
  layout: Layout;
  active: number | null;
  onPick: (index: number, event: ReactPointerEvent) => void;
}) {
  const { ticks, left, band, barWidth, y } = layout;
  const stride = labelStride(days.length, MAX_DAY_LABELS);
  const right = WIDTH - MARGIN_RIGHT;
  const labelX = (index: number, anchor: 'start' | 'middle' | 'end') =>
    anchor === 'start'
      ? left + band * index
      : anchor === 'end'
        ? right
        : left + band * (index + 0.5);

  return (
    <>
      {/* 보조 눈금(0 은 기준선이 대신한다) — 흐리게 */}
      {ticks.slice(1).map((tick) => (
        <line
          key={tick}
          x1={left}
          x2={right}
          y1={y(tick)}
          y2={y(tick)}
          strokeWidth={1}
          className="stroke-border"
        />
      ))}
      {active !== null && (
        <rect
          x={left + band * active}
          y={MARGIN_TOP}
          width={band}
          height={PLOT_HEIGHT}
          className="fill-muted"
        />
      )}
      {/* 0 인 날은 막대 없이 기준선만 — 칸(맞힘 영역 · 말풍선 · 표)은 그대로 있다 */}
      {days.map((day, index) =>
        day.views > 0 ? (
          <path
            key={day.day}
            d={topRoundedBarPath(
              left + band * index + (band - barWidth) / 2,
              y(day.views),
              barWidth,
              BASELINE - y(day.views),
              BAR_RADIUS,
            )}
            className="fill-primary"
          />
        ) : null,
      )}
      <g className="fill-current text-muted-fg tabular-nums" fontSize={FONT_SIZE}>
        {ticks.map((tick) => (
          <text
            key={tick}
            x={left - TICK_GAP}
            y={y(tick)}
            textAnchor="end"
            dominantBaseline="middle"
          >
            {formatCount(tick)}
          </text>
        ))}
        {days.map((day, index) => {
          if (index % stride !== 0) return null;
          const anchor = dayLabelAnchor(index, days.length);
          return (
            <text
              key={day.day}
              data-day-label=""
              x={labelX(index, anchor)}
              y={HEIGHT - 6}
              textAnchor={anchor}
            >
              {formatShortDay(day.day)}
            </text>
          );
        })}
      </g>
      <line
        x1={left}
        x2={right}
        y1={BASELINE}
        y2={BASELINE}
        strokeWidth={1}
        className="stroke-current text-muted-fg"
      />
      {/* 맞힘 영역 — 막대보다 크게(칸 전체 높이 · 폭). 마우스는 올리면, 터치는 누르면 고른다 */}
      {days.map((day, index) => (
        <rect
          key={day.day}
          data-hit=""
          x={left + band * index}
          y={MARGIN_TOP}
          width={band}
          height={PLOT_HEIGHT + MARGIN_BOTTOM}
          className="fill-transparent"
          onPointerEnter={(event) => {
            if (event.pointerType !== 'touch') onPick(index, event);
          }}
          onPointerDown={(event) => onPick(index, event)}
        />
      ))}
    </>
  );
}

/** 막대 위 말풍선. 양 끝 막대에서는 안쪽으로 붙여 화면 밖으로 나가지 않게 한다 */
function Tooltip({
  index,
  count,
  layout,
  day,
}: {
  index: number;
  count: number;
  layout: Layout;
  day: DailyViews;
}) {
  const left = ((layout.left + layout.band * (index + 0.5)) / WIDTH) * 100;
  const align = index < count / 5 ? 'start' : index >= count - count / 5 ? 'end' : 'center';
  return (
    <div
      aria-hidden="true"
      style={{ left: `${left}%`, top: `${(MARGIN_TOP / HEIGHT) * 100}%` }}
      className={cx(
        'pointer-events-none absolute z-10 -translate-y-full whitespace-nowrap rounded-md bg-fg px-2 py-1 text-xs text-bg tabular-nums',
        align === 'center' && '-translate-x-1/2',
        align === 'end' && '-translate-x-full',
      )}
    >
      {tooltipText(day)}
    </div>
  );
}

/** 같은 값을 표로 — 색 · 모양 없이 읽는다 */
export function DailyViewsTable({ days, label }: { days: readonly DailyViews[]; label: string }) {
  return (
    <table className="w-full text-sm">
      <caption className="sr-only">{label} 일별 조회수</caption>
      <thead className="text-left text-xs text-muted-fg">
        <tr className="border-b border-border">
          <th scope="col" className="py-2 font-medium">
            날짜
          </th>
          <th scope="col" className="py-2 text-right font-medium">
            조회수
          </th>
        </tr>
      </thead>
      <tbody>
        {days.map((day) => (
          <tr key={day.day} className="border-b border-border">
            <td className="py-1.5">{formatDay(day.day)}</td>
            <td className="py-1.5 text-right tabular-nums">{formatCount(day.views)}회</td>
          </tr>
        ))}
      </tbody>
    </table>
  );
}
