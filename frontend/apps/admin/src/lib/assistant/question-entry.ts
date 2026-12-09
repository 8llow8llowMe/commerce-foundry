import type { Currency } from '@cf/api-client';
import { permissionsOf, type OperatorRole } from '@/lib/auth/permissions';
import { isPeriodType, isReportId, type PeriodType } from '@/lib/sales-report/query';
import { isReportDate } from '@/lib/sales-report/report';
import { questionResultHref } from './question-result';

type QuestionFields = {
  periodType: string;
  date: string;
  currency: string;
  sourceSalesReportJobId: string;
  requestKey: string;
};

type StructuredQuestion = Readonly<{
  periodType: PeriodType;
  date: string;
  currency: Currency;
  sourceSalesReportJobId: string;
  requestKey: string;
}>;

// #224 내부 사전 대조를 모델링하는 합성 경계. 공개 HTTP 요청·응답 형식이 아니다.
type ReviewActiveQuestion = (question: StructuredQuestion) => Promise<{
  status: 'SAME_ACTIVE_REQUEST' | 'REQUEST_CONFLICT' | 'AWAITING_REGISTRATION_POLICY' | 'DENIED';
  questionId: unknown;
}>;

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

function isCalendarDate(value: string): boolean {
  return isReportDate(value) && !value.startsWith('0000-');
}

function finishesBefore(periodType: PeriodType, date: string, storeToday: string): boolean {
  // 입력은 매장 달력 날짜다. UTC 연산으로 일자만 이동해 브라우저 시간대를 섞지 않는다.
  const end = new Date(date);
  if (periodType === 'WEEKLY') end.setUTCDate(end.getUTCDate() + ((7 - end.getUTCDay()) % 7));
  if (periodType === 'MONTHLY') end.setUTCMonth(end.getUTCMonth() + 1, 0);
  const isoEnd = end.toISOString();
  const endDate = isoEnd.slice(0, isoEnd.indexOf('T'));
  return isCalendarDate(endDate) && endDate < storeToday;
}

/** 접수 전 합성 검증용이다. 서버 인가, 최신 매장 날짜, 원천의 소속은 실연동에서 확인해야 한다. */
export async function reviewStructuredQuestion(
  fields: QuestionFields,
  context: { role: OperatorRole | null; storeToday: string },
  review: ReviewActiveQuestion,
): Promise<string | null> {
  const { periodType, date, currency, sourceSalesReportJobId, requestKey } = fields;
  if (
    !permissionsOf(context.role)?.includes('REPORT_READ') ||
    !isPeriodType(periodType) ||
    !isCalendarDate(date) ||
    !isCalendarDate(context.storeToday) ||
    !finishesBefore(periodType, date, context.storeToday) ||
    (currency !== 'KRW' && currency !== 'USD') ||
    !isReportId(sourceSalesReportJobId) ||
    !UUID.test(requestKey)
  ) {
    return null;
  }

  const result = await review({
    periodType,
    date,
    currency,
    sourceSalesReportJobId,
    requestKey: requestKey.toLowerCase(),
  });
  return result.status === 'SAME_ACTIVE_REQUEST' &&
    isReportId(result.questionId) &&
    result.questionId !== sourceSalesReportJobId
    ? questionResultHref(result.questionId)
    : null;
}
