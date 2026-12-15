import { isJobId } from '@/lib/job/detail';

/**
 * 공헌이익 리포트(#362 · #221) 경로. 리포트 ID 는 생성 요청이 돌려준 작업 ID 와 같다(`backend/docs/contribution-margin.md`).
 * 상세 `GET /api/v1/admin/reports/contribution-margins/{reportId}` 는 `REPORT_READ` 와 `COST_READ` 를 함께 요구한다.
 */
const API_PATH = '/api/v1/admin/reports/contribution-margins';
export const CONTRIBUTION_MARGINS_HREF = '/reports/contribution-margins';

/** 작업 종류 코드 — BE `CONTRIBUTION_MARGIN_REPORT` */
export const CONTRIBUTION_MARGIN_JOB_TYPE = 'CONTRIBUTION_MARGIN_REPORT';

/** 리포트 ID 는 작업 ID 와 같은 Long 범위 양의 정수 문자열이다 */
export function isContributionMarginReportId(value: unknown): value is string {
  return typeof value === 'string' && isJobId(value);
}

export function contributionMarginReportHref(reportId: string): string {
  return `${CONTRIBUTION_MARGINS_HREF}/${encodeURIComponent(reportId)}`;
}

export function contributionMarginReportApiPath(reportId: string): string {
  return `${API_PATH}/${encodeURIComponent(reportId)}`;
}

export function reportJobHref(reportId: string): string {
  return `/jobs/${encodeURIComponent(reportId)}`;
}

/** 어드민 상품 상세 화면 */
export function productDetailHref(productId: string): string {
  return `/products/${encodeURIComponent(productId)}`;
}
