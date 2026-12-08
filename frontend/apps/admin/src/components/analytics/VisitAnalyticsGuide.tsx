import { MAX_PERIOD_DAYS, QUICK_RANGE_LABELS, RETENTION_DAYS } from '@/lib/analytics/period';
import { ReadingGuideTour } from '@/components/report-guides/ReadingGuideTour';
import type { TourStep } from '@/lib/tour/tours';

export const VISIT_GUIDE_TARGETS = {
  period: 'analytics-guide-period',
  summary: 'analytics-guide-summary',
  ranking: 'analytics-guide-ranking',
  traffic: 'analytics-guide-referrers',
  countries: 'analytics-guide-countries',
};

export const VISIT_GUIDE_STEPS: TourStep[] = [
  {
    target: VISIT_GUIDE_TARGETS.period,
    title: '기간 고르기',
    body: `‘${QUICK_RANGE_LABELS.last7}’을 고르면 최근 7일의 지표를 한 기간으로 볼 수 있습니다. 직접 고를 때는 한국 날짜 기준 오늘까지 최근 ${RETENTION_DAYS}일 안에서, 양 끝을 포함해 최대 ${MAX_PERIOD_DAYS}일까지 선택합니다.`,
  },
  {
    target: VISIT_GUIDE_TARGETS.summary,
    title: '방문 요약과 체류 시간',
    body: '방문 분석에 동의한 고객의 활동을 집계합니다. 유입 수는 브라우저 탭의 첫 페이지 조회 횟수입니다. 평균 체류 시간의 0초는 관측값이고, —는 표본이 없다는 뜻입니다.',
  },
  {
    target: VISIT_GUIDE_TARGETS.ranking,
    title: '상품 조회수 순위와 일별 추이',
    body: '상품 상세를 연 횟수로 최대 20위를 표시합니다. 순위에서 상품의 조회수 막대를 누르면 같은 기간의 일별 조회수를 차트나 표로 볼 수 있습니다.',
    optional: true,
  },
  {
    target: VISIT_GUIDE_TARGETS.traffic,
    optional: true,
    title: '유입 경로와 UTM 유입',
    body: '유입 경로는 출처별, UTM 유입은 소스·매체·캠페인 조합별 첫 페이지 조회입니다. 출처와 캠페인 태그에는 별도 선택 동의와 허용 범위가 적용됩니다. 출처가 비어 있으면 직접 유입으로 표시합니다.',
  },
  {
    target: VISIT_GUIDE_TARGETS.countries,
    optional: true,
    title: '국가별 유입',
    body: '국가별 유입은 저장된 국가 집계의 범위에서 확인합니다. 집계된 국가를 확인할 수 없는 행은 미분류로 표시합니다. 국가 집계가 있으면 표에서 건수를 확인합니다. 이 합계는 방문 요약의 유입 수와 다를 수 있습니다.',
  },
];

export function VisitAnalyticsGuide() {
  return (
    <details className="rounded-md border border-border p-4 text-sm">
      <summary className="cursor-pointer font-medium">방문 분석 조회 가이드</summary>
      <ol className="mt-3 list-decimal space-y-3 pl-5">
        {VISIT_GUIDE_STEPS.map(({ title, body }) => (
          <li key={title}>
            <span className="font-medium">{title}</span>
            <p className="mt-1 text-muted-fg">{body}</p>
          </li>
        ))}
      </ol>
      <p className="mt-3 text-muted-fg">
        결과가 비어 있으면 먼저 기간을 확인하세요. 그 기간에 동의한 고객의 활동이 집계되지 않았을 수
        있습니다. 조회에 실패한 항목은 다시 불러올 수 있습니다.
      </p>
      <ReadingGuideTour steps={VISIT_GUIDE_STEPS} />
    </details>
  );
}
