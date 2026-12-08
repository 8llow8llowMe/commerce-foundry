import { ReadingGuideTour } from '@/components/report-guides/ReadingGuideTour';
import type { TourStep } from '@/lib/tour/tours';

export const SALES_GUIDE_TARGETS = {
  period: 'sales-guide-period',
  rows: 'sales-guide-saved-rows',
  metadata: 'sales-guide-metadata',
  amounts: 'sales-guide-amounts',
  csv: 'sales-guide-csv',
};

export const SALES_LIST_GUIDE_STEPS: TourStep[] = [
  {
    target: SALES_GUIDE_TARGETS.period,
    title: '저장된 리포트 고르기',
    body: '전체·일간·주간·월간으로 기간 유형을 거릅니다. 예를 들어 ‘주간’을 고르면 저장된 주간 리포트를 볼 수 있습니다. 결과가 비어 있으면 ‘전체’ 유형에서 확인하고, 조회에 실패하면 다시 불러오세요.',
  },
  {
    target: SALES_GUIDE_TARGETS.rows,
    title: '저장된 리포트 열기',
    body: '목록의 기간을 선택하면 해당 리포트의 상세를 볼 수 있습니다. 이 목록에는 저장된 결과가 표시됩니다.',
    optional: true,
  },
];

export const SALES_DETAIL_GUIDE_STEPS: TourStep[] = [
  {
    target: SALES_GUIDE_TARGETS.metadata,
    title: '보고 기간 확인하기',
    body: '시작일과 종료일을 포함하는 매장 시간대 기준의 기간입니다. 일간은 하루, 주간은 월요일부터 일요일, 월간은 달력의 한 달입니다.',
  },
  {
    target: SALES_GUIDE_TARGETS.amounts,
    title: '통화별 매출과 직전 기간 비교',
    body: '저장된 통화별로 읽습니다. KRW와 USD는 각각 표시합니다. 결제 금액, 환불 금액, 순매출, 주문 수 등을 해당 통화에서 확인하세요. 부분 관측은 저장된 범위의 값입니다. 확인된 0은 수치로, 관측이 없거나 비교할 수 없는 값은 기록 없음·확인 불가·—로 표시합니다.',
    optional: true,
  },
  {
    target: SALES_GUIDE_TARGETS.csv,
    title: 'CSV 받기',
    body: '저장된 리포트에서 CSV를 내려받습니다. 파일의 금액 단위는 KRW는 원, USD는 센트입니다. 계산할 수 없는 증감률처럼 저장값이 비어 있으면 빈칸입니다. 저장된 숫자는 그대로 나오므로 화면의 관측 범위와 함께 확인하세요. 일별 차트와 AI 요약은 파일에 포함되지 않습니다.',
    optional: true,
  },
];

type Props =
  | { mode: 'list'; canRequest: boolean }
  | { mode: 'detail'; hasContent: boolean; hasAmounts: boolean };

export function SalesReportGuide(props: Props) {
  const steps =
    props.mode === 'list'
      ? SALES_LIST_GUIDE_STEPS
      : SALES_DETAIL_GUIDE_STEPS.filter(({ target }) => {
          if (target === SALES_GUIDE_TARGETS.amounts) return props.hasAmounts;
          if (target === SALES_GUIDE_TARGETS.csv) return props.hasContent;
          return true;
        });
  return (
    <details className="rounded-md border border-border p-4 text-sm">
      <summary className="cursor-pointer font-medium">매출 리포트 조회 가이드</summary>
      <ul className="mt-3 space-y-3">
        {steps.map(({ title, body }) => (
          <li key={title}>
            <span className="font-medium">{title}</span>
            <p className="mt-1 text-muted-fg">{body}</p>
          </li>
        ))}
      </ul>
      {props.mode === 'list' && props.canRequest && (
        <p className="mt-3 text-muted-fg">
          생성 요청을 접수했다면 작업 상세에서 대기·처리·실패 상태를 확인하세요. 완료되어 저장된
          리포트는 이 목록을 새로 고침해 찾을 수 있습니다.
        </p>
      )}
      {props.mode === 'detail' && !props.hasContent && (
        <p className="mt-3 text-muted-fg">저장된 본문을 표시할 수 없으면 CSV도 받을 수 없습니다.</p>
      )}
      <ReadingGuideTour steps={steps} />
    </details>
  );
}
