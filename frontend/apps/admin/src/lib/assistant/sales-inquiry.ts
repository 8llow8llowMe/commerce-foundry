import type { Currency, Money } from '@cf/api-client';
import type { CodeName } from '@/lib/product/detail';
import { isReportDate } from '@/lib/sales-report/report';
import {
  isCodeName,
  isCount,
  isText,
  listOf,
  readJobView,
  readReceiptId,
  type AssistantJob,
} from './job-request';
import { isInstant, isRecord } from './question-result';

/** 매출을 문장으로 묻기(#224). 계약 정본은 `backend/docs/operations-assistant.md` "매출 문장 문의"다. */
export const SALES_INQUIRY_PATH = '/api/v1/admin/assistant/sales-inquiries';
export const MAX_INQUIRY_LENGTH = 200;

export type SalesInquiryBody = Readonly<{ question: string }>;

export type SalesRow = { rank: number; name: string; quantity: number; amount: Money };
type Period = { name: string; startDate: string; endDate: string; zone: string; clamped: boolean };
type Common = {
  kind: CodeName;
  period: Period | null;
  text: string;
  notices: string[];
  answeredAt: string;
};
type Recorded = Common & {
  period: Period;
  evidence: CodeName;
  missingDates: string[];
  truncatedDates: string[];
};
/** 표에 쓸 숫자가 있는 답만 `figures` 를 갖는다. 기록 없음 · 상품 기록 잘림 · 답할 수 없는 질문에는 숫자가 없다. */
export type SalesAnswer =
  | (Common & { evidence: null })
  | (Recorded & { figures: null })
  | (Recorded & {
      figures: { periodDays: number; recordedDays: number } & (
        | {
            basis: 'net';
            currencies: { currency: Currency; netSales: Money; orderCount: number }[];
          }
        | { basis: 'gross'; currencies: { currency: Currency; rows: SalesRow[] }[] }
      );
    });

export function salesInquiryHref(inquiryId: string): string {
  return '/assistant/sales-inquiries/' + encodeURIComponent(inquiryId);
}

/** 서버가 저장 · 대조하는 모양(NFKC, 앞뒤 공백 제거)으로 맞춘다. 화면에 되보이는 문장도 이 값이다. */
export function normalizeInquiry(input: string): string {
  return input.normalize('NFKC').trim();
}

/** 서버와 같은 단위(코드 포인트)로 센다. */
export function inquiryLength(input: string): number {
  return [...normalizeInquiry(input)].length;
}

const INVALID_TEXT =
  '질문을 줄바꿈 없이 1자 이상 200자 이하로 입력해 주세요. 보이지 않는 문자나 일부 이모지는 쓸 수 없습니다.';

/** 보낼 본문. 형식이 틀리면 입력 칸에 보일 문구다. */
export function salesInquiryBody(input: string): SalesInquiryBody | string {
  const question = normalizeInquiry(input);
  if (question === '') return '질문을 입력해 주세요.';
  if (inquiryLength(question) > MAX_INQUIRY_LENGTH) {
    return `질문은 ${MAX_INQUIRY_LENGTH}자까지 입력할 수 있습니다.`;
  }
  return /[\p{Cc}\p{Cf}\p{Cs}\p{Zl}\p{Zp}]/u.test(question) ? INVALID_TEXT : { question };
}

/** 부분 취소 · 환불로 0보다 작을 수 있어 부호는 보지 않는다. */
function isMoney(value: unknown, currency: Currency): value is Money {
  return (
    isRecord(value) && value.currency === currency && Number.isSafeInteger(value.amount as number)
  );
}

function isPeriod(value: unknown): value is Period {
  return (
    isRecord(value) &&
    isText(value.name) &&
    isReportDate(value.startDate) &&
    isReportDate(value.endDate) &&
    value.startDate <= value.endDate &&
    isText(value.zone) &&
    typeof value.clamped === 'boolean'
  );
}

function readFigures(
  net: boolean,
  { currencies, periodDays, recordedDays }: Record<string, unknown>,
): Extract<SalesAnswer, { figures: object }>['figures'] | null {
  if (!Array.isArray(currencies) || currencies.length === 0) return null;
  if (!isCount(periodDays) || !isCount(recordedDays)) return null;
  const valid = currencies.every((entry: unknown, index) => {
    if (!isRecord(entry)) return false;
    const { currency, netSales, orderCount, rows } = entry;
    if (currency !== 'KRW' && currency !== 'USD') return false;
    if (currencies.findIndex((other) => other?.currency === currency) !== index) return false;
    if (net) return isMoney(netSales, currency) && isCount(orderCount);
    return (
      Array.isArray(rows) &&
      rows.length > 0 &&
      rows.every(
        (row: unknown) =>
          isRecord(row) &&
          isCount(row.rank) &&
          isText(row.name) &&
          isCount(row.quantity) &&
          isMoney(row.amount, currency),
      )
    );
  });
  if (!valid) return null;
  return { basis: net ? 'net' : 'gross', currencies, periodDays, recordedDays };
}

function readAnswer(value: unknown): SalesAnswer | null {
  if (!isRecord(value)) return null;
  const { kind, period, evidence, missingDates, truncatedDates, text, notices, answeredAt } = value;
  if (
    !isCodeName(kind) ||
    !isCodeName(evidence) ||
    !(period === null || isPeriod(period)) ||
    !isText(text) ||
    !listOf(notices, isText) ||
    !isInstant(answeredAt)
  )
    return null;
  const common = { kind, period, text, notices, answeredAt };
  if (kind.code === 'UNSUPPORTED') {
    return evidence.code === 'NOT_APPLICABLE' ? { ...common, evidence: null } : null;
  }
  if (!['NET_SALES', 'TOP_PRODUCTS', 'CATEGORY_SALES'].includes(kind.code)) return null;
  if (period === null || !listOf(missingDates, isReportDate)) return null;
  if (!listOf(truncatedDates, isReportDate)) return null;
  const recorded = { ...common, period, evidence, missingDates, truncatedDates };
  switch (evidence.code) {
    case 'EMPTY':
    case 'TRUNCATED':
      return { ...recorded, figures: null };
    case 'AVAILABLE':
    case 'PARTIAL': {
      const figures = readFigures(kind.code === 'NET_SALES', value);
      return figures && { ...recorded, figures };
    }
    default:
      return null;
  }
}

export const SALES_INQUIRY_JOB: AssistantJob<SalesInquiryBody, SalesAnswer> = {
  path: SALES_INQUIRY_PATH,
  readReceipt: (value) => readReceiptId(value, 'inquiryId'),
  readView: (value, id) =>
    readJobView(value, { idField: 'inquiryId', id, resultField: 'answer' }, readAnswer),
  copy: {
    sending: '질문을 보내는 중입니다.',
    unknown: '질문이 접수됐는지 확인하지 못했습니다. 접수 결과를 다시 확인해 주세요.',
    retry: '질문을 접수하지 못했습니다. 잠시 후 다시 보내 주세요.',
    notFound: '질문 결과를 찾을 수 없습니다. 질문한 계정으로 로그인했는지 확인해 주세요.',
    byCode: {
      OPERATIONS_ASSISTANT_002: {
        kind: 'retry',
        message: '이전 질문과 내용이 달라 접수하지 않았습니다. 다시 보내면 새 질문으로 접수합니다.',
      },
      OPERATIONS_ASSISTANT_105: { kind: 'input', message: INVALID_TEXT },
      OPERATIONS_ASSISTANT_106: {
        kind: 'input',
        message:
          '전화번호 · 주소 · 계좌번호처럼 보이는 표현이 있어 접수하지 않았습니다. 그 표현을 빼거나 바꿔 다시 보내 주세요. ‘~로’ 바로 뒤에 숫자를 쓰면 주소로 볼 수 있습니다.',
      },
      OPERATIONS_ASSISTANT_502: {
        kind: 'disabled',
        message: '지금은 매출을 문장으로 물을 수 없습니다. 기능이 준비되면 다시 이용해 주세요.',
      },
    },
  },
};
