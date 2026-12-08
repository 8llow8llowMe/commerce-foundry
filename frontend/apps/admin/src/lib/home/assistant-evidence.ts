import { accessDeniedOf } from '@/lib/api-errors';
import { canAccessPath, permissionsOf, type OperatorRole } from '@/lib/auth/permissions';
import { isReportId, reportHref, SALES_REPORTS_HREF } from '@/lib/sales-report/query';
import { isReportDate } from '@/lib/sales-report/report';
import { homeRequestInit, type HomeLoad } from './request';

export const DAILY_REPORT_OBSERVATION_PATH =
  '/api/v1/admin/reports/sales/scheduled-observation?period=DAILY';

export const DAILY_REPORT_STATUS = {
  GENERATED: '정기 리포트가 저장되었습니다.',
  SOURCE_UNAVAILABLE: '일별 집계 원천 조회 실패 기록이 있습니다.',
  IN_PROGRESS: '정기 리포트 생성 작업이 대기 또는 실행 중입니다.',
  FINISHED_WITHOUT_REPORT: '정기 생성 작업은 끝났으며 저장된 리포트가 없습니다.',
  NOT_RUN: '이 날짜의 정기 리포트와 날짜 지정 생성 작업 기록이 없습니다.',
} as const;

type ReportStatus = keyof typeof DAILY_REPORT_STATUS;

export type AssistantEvidence =
  | { kind: 'forbidden' | 'unauthorized' | 'error' }
  | { kind: 'observed'; date: string; status: ReportStatus; href: string | null };

function codeOf(value: unknown): unknown {
  return value && typeof value === 'object' && 'code' in value ? value.code : null;
}

function isReportStatus(value: unknown): value is ReportStatus {
  return typeof value === 'string' && Object.hasOwn(DAILY_REPORT_STATUS, value);
}

function readObservation(raw: unknown): AssistantEvidence {
  if (raw === null || typeof raw !== 'object' || Array.isArray(raw)) return { kind: 'error' };
  const { periodType, startDate, endDate, status, reportId, sourceFailureDate } = raw as Record<
    string,
    unknown
  >;
  const code = codeOf(status);
  if (
    codeOf(periodType) !== 'DAILY' ||
    !isReportDate(startDate) ||
    startDate.startsWith('0000-') ||
    endDate !== startDate ||
    !isReportStatus(code)
  ) {
    return { kind: 'error' };
  }
  if (code === 'GENERATED') {
    if (!isReportId(reportId) || sourceFailureDate !== null) return { kind: 'error' };
    return { kind: 'observed', date: startDate, status: code, href: reportHref(reportId) };
  }
  const expectedFailureDate = code === 'SOURCE_UNAVAILABLE' ? startDate : null;
  if (reportId !== null || sourceFailureDate !== expectedFailureDate) return { kind: 'error' };
  return { kind: 'observed', date: startDate, status: code, href: null };
}

export async function loadAssistantEvidence(
  role: OperatorRole | null,
  load: HomeLoad,
): Promise<AssistantEvidence> {
  if (role === null) return { kind: 'unauthorized' };
  if (!canAccessPath(permissionsOf(role), SALES_REPORTS_HREF)) return { kind: 'forbidden' };
  try {
    return readObservation(await load(DAILY_REPORT_OBSERVATION_PATH, homeRequestInit()));
  } catch (cause) {
    return { kind: accessDeniedOf(cause) ?? 'error' };
  }
}
