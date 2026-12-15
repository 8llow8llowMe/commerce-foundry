import { accessDeniedOf } from '@/lib/api-errors';
import { canAccessPath, permissionsOf, type OperatorRole } from '@/lib/auth/permissions';
import {
  isReportId,
  reportHref,
  SALES_REPORTS_HREF,
  type PeriodType,
} from '@/lib/sales-report/query';
import { isReportDate } from '@/lib/sales-report/report';
import { homeRequestInit, type HomeLoad } from './request';

/** 매장 시간대에서 가장 최근에 끝난 기간의 정기 리포트 관측 경로 */
export function reportObservationPath(period: PeriodType): string {
  return '/api/v1/admin/reports/sales/scheduled-observation?period=' + period;
}

export const DAILY_REPORT_OBSERVATION_PATH = reportObservationPath('DAILY');

export const DAILY_REPORT_STATUS = {
  GENERATED: '정기 리포트가 저장되었습니다.',
  SOURCE_UNAVAILABLE: '일별 집계 원천 조회 실패 기록이 있습니다.',
  IN_PROGRESS: '정기 리포트 생성 작업이 대기 또는 실행 중입니다.',
  FINISHED_WITHOUT_REPORT: '정기 생성 작업은 끝났으며 저장된 리포트가 없습니다.',
  NOT_RUN: '이 날짜의 정기 리포트와 날짜 지정 생성 작업 기록이 없습니다.',
} as const;

type ReportStatus = keyof typeof DAILY_REPORT_STATUS;

export type ReportObservation = {
  kind: 'observed';
  /** 기간 시작일(매장 달력) */
  date: string;
  endDate: string;
  status: ReportStatus;
  href: string | null;
  /** 저장된 정기 리포트를 만든 `SALES_REPORT` 작업 ID. 저장 행이 없거나 예전 행이면 null */
  sourceJobId: string | null;
};

export type AssistantEvidence =
  { kind: 'forbidden' | 'unauthorized' | 'error' } | ReportObservation;

function codeOf(value: unknown): unknown {
  return value && typeof value === 'object' && 'code' in value ? value.code : null;
}

function isReportStatus(value: unknown): value is ReportStatus {
  return typeof value === 'string' && Object.hasOwn(DAILY_REPORT_STATUS, value);
}

/** 기간 단위의 시작일에서 정해지는 종료일. 시작일이 그 단위의 첫날이 아니면 null */
function periodEndDate(period: PeriodType, startDate: string): string | null {
  // 매장 달력 날짜다. UTC 연산으로 일자만 옮겨 브라우저 시간대를 섞지 않는다.
  const end = new Date(startDate + 'T00:00:00Z');
  if (period === 'WEEKLY') {
    if (end.getUTCDay() !== 1) return null;
    end.setUTCDate(end.getUTCDate() + 6);
  }
  if (period === 'MONTHLY') {
    if (end.getUTCDate() !== 1) return null;
    end.setUTCMonth(end.getUTCMonth() + 1, 0);
  }
  const iso = end.toISOString();
  return /^\d{4}-/.test(iso) ? iso.slice(0, 10) : null;
}

/**
 * 정기 리포트 관측 응답(`backend/docs/sales-report.md` 정기 리포트 관측)을 확인한다.
 * 요청한 기간 단위와 그 단위의 온전한 기간, 상태별 ID · 실패일 조합이 맞을 때만 받는다.
 */
export function readReportObservation(
  raw: unknown,
  period: PeriodType,
): ReportObservation | { kind: 'error' } {
  if (raw === null || typeof raw !== 'object' || Array.isArray(raw)) return { kind: 'error' };
  const { periodType, startDate, endDate, status, reportId, jobId, sourceFailureDate } =
    raw as Record<string, unknown>;
  const code = codeOf(status);
  if (
    codeOf(periodType) !== period ||
    !isReportDate(startDate) ||
    startDate.startsWith('0000-') ||
    !isReportDate(endDate) ||
    endDate !== periodEndDate(period, startDate) ||
    !isReportStatus(code)
  ) {
    return { kind: 'error' };
  }
  const observed = { kind: 'observed', date: startDate, endDate, status: code } as const;
  if (code === 'GENERATED') {
    if (!isReportId(reportId) || sourceFailureDate !== null) return { kind: 'error' };
    // 예전 저장 행은 작업 ID가 null 이다. 값이 있으면 형식이 맞아야 한다.
    const sourceJobId = isReportId(jobId) ? jobId : null;
    if (sourceJobId === null && jobId !== null && jobId !== undefined) return { kind: 'error' };
    return { ...observed, href: reportHref(reportId), sourceJobId };
  }
  const failureInPeriod =
    code === 'SOURCE_UNAVAILABLE'
      ? isReportDate(sourceFailureDate) &&
        startDate <= sourceFailureDate &&
        sourceFailureDate <= endDate
      : sourceFailureDate === null;
  if (reportId !== null || !failureInPeriod) return { kind: 'error' };
  return { ...observed, href: null, sourceJobId: null };
}

export async function loadAssistantEvidence(
  role: OperatorRole | null,
  load: HomeLoad,
): Promise<AssistantEvidence> {
  if (role === null) return { kind: 'unauthorized' };
  if (!canAccessPath(permissionsOf(role), SALES_REPORTS_HREF)) return { kind: 'forbidden' };
  try {
    return readReportObservation(
      await load(DAILY_REPORT_OBSERVATION_PATH, homeRequestInit()),
      'DAILY',
    );
  } catch (cause) {
    return { kind: accessDeniedOf(cause) ?? 'error' };
  }
}
