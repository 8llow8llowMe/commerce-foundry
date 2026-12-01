import { ApiError, apiFetch } from '@cf/api-client';
import { FORBIDDEN_INLINE } from '@/lib/api-errors';
import type { OperatorRole } from '@/lib/auth/permissions';
import type { StatusMeta } from '@/lib/job/types';
import {
  isReportId,
  SALES_REPORT_OPERATOR_HEADER,
  SALES_REPORT_SESSION_CHANGED,
  salesReportRequestPath,
  type PeriodType,
} from './query';
import { isReportDate } from './report';

export type ReportRequest = { period: PeriodType; date: string; key: string };

type ReportReceipt = {
  jobId: string;
  periodType: StatusMeta;
  startDate: string;
  endDate: string;
};

/** 화면 노출만 정한다. REPORT_MANAGE 인가의 정본은 서버다. */
export function salesReportRequestOperator(
  role: OperatorRole | null,
  memberId: string | null,
): string | null {
  return (role === 'ADMIN' || role === 'OWNER') && isReportId(memberId) ? memberId : null;
}

function isReceipt(value: unknown, request: ReportRequest): value is ReportReceipt {
  if (typeof value !== 'object' || value === null) return false;
  const { jobId, periodType, startDate, endDate } = value as Record<string, unknown>;
  if (typeof periodType !== 'object' || periodType === null) return false;
  const { code, name, description } = periodType as Record<string, unknown>;
  return (
    isReportId(jobId) &&
    code === request.period &&
    typeof name === 'string' &&
    typeof description === 'string' &&
    isReportDate(startDate) &&
    isReportDate(endDate) &&
    startDate <= endDate &&
    (!request.date || (startDate <= request.date && request.date <= endDate))
  );
}

export async function requestSalesReport(
  request: ReportRequest,
  operatorId: string,
): Promise<ReportReceipt> {
  let status = 0;
  const data = await apiFetch<unknown>(
    salesReportRequestPath(request.period, request.date),
    {
      method: 'POST',
      headers: { [SALES_REPORT_OPERATOR_HEADER]: operatorId },
      idempotencyKey: request.key,
    },
    async (input, init) => {
      const response = await fetch(input, init);
      status = response.status;
      return response;
    },
  );
  if (status !== 202 || !isReceipt(data, request))
    throw new ApiError('invalidResponse', status, null, null);
  return data;
}

type RequestFailure =
  | { kind: 'error' | 'blocked' | 'disabled' | 'unknown'; message: string }
  | { kind: 'limited'; waitMs: number };

export function requestFailure(cause: unknown): RequestFailure {
  if (cause instanceof ApiError && cause.kind !== 'invalidResponse') {
    if (cause.status === 503 && cause.code === 'SALES_REPORT_501') {
      return { kind: 'disabled', message: '매출 리포트 생성 기능이 꺼져 있습니다.' };
    }
    if (cause.status === 401) {
      return {
        kind: 'blocked',
        message:
          cause.code === SALES_REPORT_SESSION_CHANGED
            ? '로그인 계정이 바뀌었습니다. 현재 계정에서 매출 리포트 화면을 다시 열어 주세요.'
            : '로그인이 만료되었습니다. 다시 로그인한 뒤 생성 요청을 보내 주세요.',
      };
    }
    if (cause.status === 403) return { kind: 'blocked', message: FORBIDDEN_INLINE };
    if (cause.status === 400) {
      return {
        kind: 'error',
        message:
          cause.code === 'SALES_REPORT_002'
            ? '아직 종료되지 않은 기간입니다. 종료된 기간을 선택해 주세요.'
            : '생성 기간과 기준 날짜를 확인해 주세요.',
      };
    }
    if (cause.status === 429) {
      const waitMs = Math.max(1, cause.retryAfterSec ?? 3) * 1000;
      return waitMs <= 2_147_483_647
        ? { kind: 'limited', waitMs }
        : { kind: 'blocked', message: '요청 한도가 풀린 뒤 매출 리포트 화면을 다시 열어 주세요.' };
    }
  }
  // 종료된 작업의 키는 다시 등록할 수 있으므로 결과를 모를 때는 같은 키도 보내지 않는다.
  return {
    kind: 'unknown',
    message: '요청 접수 여부를 확인할 수 없습니다. 작업 목록이나 저장된 리포트에서 확인해 주세요.',
  };
}
