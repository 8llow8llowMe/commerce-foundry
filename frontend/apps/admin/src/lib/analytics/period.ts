/**
 * 방문 분석 기간(#227 · BE #226). 날짜는 한국 날짜 `YYYY-MM-DD` 문자열이고 양 끝을 포함한다.
 * 계산은 모두 UTC 자정 `Date` 로 한다 — 브라우저 시간대에 기대지 않는다. "오늘" 만 `Asia/Seoul` 로 읽는다(`seoulToday`).
 *
 * 검사 규칙은 BE `VisitAnalyticsProcessor.validatePeriod` 의 사본이다(최대 31일 · 오늘까지 · 최근 400일 안).
 * 어긋나면 서버가 400 `VISIT_ANALYTICS_101` 을 주고 화면은 같은 안내를 보인다 — BE 값이 바뀌면 같이 바꾼다.
 */

export type Period = { from: string; to: string };

/** 한 번에 볼 수 있는 최대 일수(양 끝 포함) */
export const MAX_PERIOD_DAYS = 31;
/** 서버가 일별 집계를 남기는 일수 — 오늘부터 거꾸로 센다 */
export const RETENTION_DAYS = 400;

const DAY_MS = 86_400_000;
const DATE_PATTERN = /^(\d{4})-(\d{2})-(\d{2})$/;

const seoulDate = new Intl.DateTimeFormat('en-CA', {
  timeZone: 'Asia/Seoul',
  year: 'numeric',
  month: '2-digit',
  day: '2-digit',
});

/** 그 시각의 한국 날짜 */
export function seoulToday(now: Date): string {
  const parts = Object.fromEntries(seoulDate.formatToParts(now).map((p) => [p.type, p.value]));
  return `${parts.year}-${parts.month}-${parts.day}`;
}

/** 달력에 있는 `YYYY-MM-DD` 인가(2026-02-30 은 아니다) */
export function isDateOnly(value: unknown): value is string {
  if (typeof value !== 'string') return false;
  const match = DATE_PATTERN.exec(value);
  if (!match) return false;
  const date = toUtc(value);
  return (
    date.getUTCFullYear() === Number(match[1]) &&
    date.getUTCMonth() + 1 === Number(match[2]) &&
    date.getUTCDate() === Number(match[3])
  );
}

function toUtc(day: string): Date {
  return new Date(`${day}T00:00:00Z`);
}

function fromUtc(date: Date): string {
  return date.toISOString().slice(0, 10);
}

export function addDays(day: string, days: number): string {
  return fromUtc(new Date(toUtc(day).getTime() + days * DAY_MS));
}

/** 양 끝을 포함한 일수. 시작이 끝보다 뒤면 0 이하다 */
export function periodLength(period: Period): number {
  return Math.round((toUtc(period.to).getTime() - toUtc(period.from).getTime()) / DAY_MS) + 1;
}

/** 기간의 모든 날짜(오름차순) */
export function periodDays(period: Period): string[] {
  const length = periodLength(period);
  return Array.from({ length: Math.max(length, 0) }, (_, index) => addDays(period.from, index));
}

export const QUICK_RANGES = ['last7', 'last30', 'thisMonth', 'lastMonth'] as const;
export type QuickRange = (typeof QUICK_RANGES)[number];

export const QUICK_RANGE_LABELS: Record<QuickRange, string> = {
  last7: '최근 7일',
  last30: '최근 30일',
  thisMonth: '이번 달',
  lastMonth: '지난 달',
};

/** 빠른 선택 기간. 모두 31일 이하이고 오늘을 넘지 않는다(지난 달은 그 달 1일 ~ 말일) */
export function quickRange(kind: QuickRange, today: string): Period {
  switch (kind) {
    case 'last7':
      return { from: addDays(today, -6), to: today };
    case 'last30':
      return { from: addDays(today, -29), to: today };
    case 'thisMonth':
      return { from: `${today.slice(0, 8)}01`, to: today };
    case 'lastMonth': {
      const lastDay = addDays(`${today.slice(0, 8)}01`, -1);
      return { from: `${lastDay.slice(0, 8)}01`, to: lastDay };
    }
  }
}

/** 기본 기간 — 이번 달(이달 1일 ~ 오늘). BE 계약의 "월 순위" 와 같다 */
export function defaultPeriod(today: string): Period {
  return quickRange('thisMonth', today);
}

/**
 * 지금 기간과 같은 빠른 선택 모두. 빈 배열이면 직접 고른 기간이다.
 * 둘 이상일 수 있다 — 매달 7일의 "이번 달" 은 "최근 7일" 과, 30일의 "이번 달" 은 "최근 30일" 과 같은 기간이라 함께 눌림으로 보인다.
 */
export function matchQuickRanges(period: Period, today: string): QuickRange[] {
  return QUICK_RANGES.filter((kind) => {
    const range = quickRange(kind, today);
    return range.from === period.from && range.to === period.to;
  });
}

export type PeriodError = 'missing' | 'inverted' | 'future' | 'tooLong' | 'tooOld';

/** 운영자에게 보이는 기간 안내 */
export const PERIOD_ERROR_TEXT: Record<PeriodError, string> = {
  missing: '시작일과 종료일을 모두 골라 주세요.',
  inverted: '시작일이 종료일보다 늦습니다. 날짜를 다시 골라 주세요.',
  future: '오늘 이후의 날짜는 아직 볼 수 없습니다.',
  tooLong: `한 번에 최대 ${MAX_PERIOD_DAYS}일까지 볼 수 있습니다. 기간을 줄여 주세요.`,
  tooOld: `최근 ${RETENTION_DAYS}일 안의 날짜만 볼 수 있습니다.`,
};

/** 서버가 기간을 받지 않을 때(400 `VISIT_ANALYTICS_101`) — 클라이언트 검사를 지나도 날짜가 바뀌는 자정 무렵에 생길 수 있다 */
export const PERIOD_REJECTED_TEXT = `볼 수 없는 기간입니다. 오늘까지, 최근 ${RETENTION_DAYS}일 안에서 최대 ${MAX_PERIOD_DAYS}일로 다시 골라 주세요.`;

/** 기간 검사. 통과하면 null */
export function validatePeriod(
  from: string | null | undefined,
  to: string | null | undefined,
  today: string,
): PeriodError | null {
  if (!isDateOnly(from) || !isDateOnly(to)) return 'missing';
  if (from > to) return 'inverted';
  if (to > today) return 'future';
  if (from < earliestDay(today)) return 'tooOld';
  if (periodLength({ from, to }) > MAX_PERIOD_DAYS) return 'tooLong';
  return null;
}

/** 고를 수 있는 가장 이른 날짜 */
export function earliestDay(today: string): string {
  return addDays(today, -(RETENTION_DAYS - 1));
}

type SearchParams = Record<string, string | string[] | undefined>;

const first = (value: string | string[] | undefined) => (Array.isArray(value) ? value[0] : value);

/**
 * 주소(`?from=&to=`) → 기간. 둘 다 없으면 기본 기간(이번 달)이다.
 * 있는데 검사를 지나지 못하면(손으로 고친 주소 · 오래된 공유 링크) 기본 기간으로 보이고 `adjusted` 로 알린다 — 서버 400 을 보이지 않게.
 */
export function parsePeriodQuery(
  params: SearchParams,
  today: string,
): { period: Period; adjusted: boolean } {
  const from = first(params.from);
  const to = first(params.to);
  if (from === undefined && to === undefined)
    return { period: defaultPeriod(today), adjusted: false };
  if (validatePeriod(from, to, today) === null && from && to) {
    return { period: { from, to }, adjusted: false };
  }
  return { period: defaultPeriod(today), adjusted: true };
}

export const ANALYTICS_HREF = '/analytics';

/** 화면 주소. 기간은 늘 싣는다 — 새로 고침 · 공유해도 같은 기간을 본다 */
export function analyticsHref(period: Period): string {
  const params = new URLSearchParams({ from: period.from, to: period.to });
  return `${ANALYTICS_HREF}?${params.toString()}`;
}

/** `11월 27일` */
export function formatDay(day: string): string {
  return `${Number(day.slice(5, 7))}월 ${Number(day.slice(8, 10))}일`;
}

/** 축 라벨용 짧은 날짜 `11.27` */
export function formatShortDay(day: string): string {
  return `${Number(day.slice(5, 7))}.${Number(day.slice(8, 10))}`;
}

/** `2026년 11월 1일 ~ 11월 29일 · 29일간` — 해가 다르면 끝에도 연도를 붙인다 */
export function formatPeriod(period: Period): string {
  const fromYear = period.from.slice(0, 4);
  const toYear = period.to.slice(0, 4);
  const end = fromYear === toYear ? formatDay(period.to) : `${toYear}년 ${formatDay(period.to)}`;
  return `${fromYear}년 ${formatDay(period.from)} ~ ${end} · ${periodLength(period)}일간`;
}
