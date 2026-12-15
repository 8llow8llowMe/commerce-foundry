import type { Currency, Money } from '@cf/api-client';
import type { StatusMeta } from '@/lib/job/types';
import { isJobId } from '@/lib/job/detail';
import { isContributionMarginReportId } from './query';

/**
 * 공헌이익 리포트 상세 응답(`ContributionMarginReportDetailResponse`)을 화면 모델로 좁힌다.
 * 금액 · 상태 · 사유는 서버 값을 그대로 쓴다. 화면은 합계나 차감을 다시 계산하지 않는다.
 * 모르는 상태 코드, 통화가 섞인 금액, 미완성인데 공헌이익이 있는 등 계약과 다른 모양은 통째로 거절한다(null).
 */

/** 확정 · 잠정 · 미완성 — BE `ContributionMarginResult.Status` */
export const MARGIN_STATUS_CODES = ['COMPLETE', 'ESTIMATED', 'INCOMPLETE'] as const;
export type MarginStatusCode = (typeof MARGIN_STATUS_CODES)[number];

export type MarginEvidence = {
  merchandiseNetSales: Money;
  knownGoodsCost: Money;
  knownPackagingCost: Money;
  /** 부호 있는 순수수료. 미배분 몫을 포함한다 */
  knownNetPaymentFee: Money;
  /** 순수수료 안의 미배분 몫 */
  unallocatedPaymentFee: Money;
  /** 공헌이익 산식에 포함하지 않는 수입 */
  netShippingRevenue: Money;
  returnDeductionRevenue: Money;
  /** 미완성이면 null, 잠정이면 잠정값 */
  contributionMargin: Money | null;
  status: StatusMeta & { code: MarginStatusCode };
  reasons: StatusMeta[];
};

export type RankedProduct = { rank: number; productId: string; totals: MarginEvidence };

export type MarginCurrencySection = {
  currency: Currency;
  totals: MarginEvidence;
  salesRanking: RankedProduct[];
  marginRanking: RankedProduct[];
};

export type ContributionMarginReport = {
  reportId: string;
  definitionVersion: number;
  generatedAt: string;
  /** 결제 승인 구간 시작(포함) */
  from: string;
  /** 결제 승인 구간 끝(미포함) */
  to: string;
  /** 요청 통화. null 이면 전체 통화 */
  currency: Currency | null;
  currencies: MarginCurrencySection[];
  notices: string[];
};

const MONEY_KEYS = [
  'merchandiseNetSales',
  'knownGoodsCost',
  'knownPackagingCost',
  'knownNetPaymentFee',
  'unallocatedPaymentFee',
  'netShippingRevenue',
  'returnDeductionRevenue',
] as const;

const record = (value: unknown): value is Record<string, unknown> =>
  typeof value === 'object' && value !== null && !Array.isArray(value);
const string = (value: unknown): value is string => typeof value === 'string';
const currency = (value: unknown): value is Currency => value === 'KRW' || value === 'USD';
const instant = (value: unknown): value is string =>
  string(value) && Number.isFinite(Date.parse(value));
const metadata = (value: unknown): value is StatusMeta =>
  record(value) && string(value.code) && string(value.name) && string(value.description);
/** 상품 ID — Long 범위 양의 정수 문자열(작업 ID 와 같은 형식) */
const isProductId = (value: unknown): value is string => string(value) && isJobId(value);
const isMarginStatus = (value: unknown): value is MarginStatusCode =>
  MARGIN_STATUS_CODES.some((code) => code === value);

/** 금액은 최소 화폐 단위 정수이고 통화가 섹션 통화와 같아야 한다 — 통화끼리 섞어 보이지 않는다 */
const moneyIn = (value: unknown, expected: Currency): value is Money =>
  record(value) && Number.isSafeInteger(value.amount) && value.currency === expected;

function isEvidence(value: unknown, expected: Currency): value is MarginEvidence {
  if (!record(value)) return false;
  if (!MONEY_KEYS.every((key) => moneyIn(value[key], expected))) return false;
  const { status, reasons, contributionMargin } = value;
  if (!metadata(status) || !isMarginStatus(status.code)) return false;
  if (!Array.isArray(reasons) || !reasons.every(metadata)) return false;
  // 미완성은 공헌이익이 없고(null), 확정 · 잠정은 반드시 있다
  return status.code === 'INCOMPLETE'
    ? contributionMargin === null
    : moneyIn(contributionMargin, expected);
}

function isRankedProduct(value: unknown, expected: Currency): value is RankedProduct {
  return (
    record(value) &&
    Number.isSafeInteger(value.rank) &&
    (value.rank as number) >= 1 &&
    isProductId(value.productId) &&
    isEvidence(value.totals, expected)
  );
}

function isSection(value: unknown): value is MarginCurrencySection {
  if (!record(value) || !currency(value.currency)) return false;
  const expected = value.currency;
  const ranking = (rows: unknown) =>
    Array.isArray(rows) && rows.every((row) => isRankedProduct(row, expected));
  return (
    isEvidence(value.totals, expected) &&
    ranking(value.salesRanking) &&
    ranking(value.marginRanking)
  );
}

export function parseContributionMarginReport(value: unknown): ContributionMarginReport | null {
  if (!record(value)) return null;
  const { reportId, definitionVersion, generatedAt, from, to, currencies, notices } = value;
  const requested = value.currency;
  if (
    !isContributionMarginReportId(reportId) ||
    !Number.isSafeInteger(definitionVersion) ||
    (definitionVersion as number) < 1 ||
    !instant(generatedAt) ||
    !instant(from) ||
    !instant(to) ||
    // 밀리초 아래(마이크로초)만 다른 구간은 Date 로 구분할 수 없어 같다고 보이므로 거꾸로인 경우만 거른다
    Date.parse(from) > Date.parse(to) ||
    (requested !== null && !currency(requested)) ||
    !Array.isArray(currencies) ||
    !currencies.every(isSection) ||
    !Array.isArray(notices) ||
    !notices.every(string)
  ) {
    return null;
  }
  const codes = currencies.map((section) => section.currency);
  // 통화는 섹션마다 하나씩이고, 통화를 정해 요청했으면 그 통화만 있어야 한다
  if (new Set(codes).size !== codes.length) return null;
  if (requested !== null && codes.some((code) => code !== requested)) return null;
  return {
    reportId,
    definitionVersion: definitionVersion as number,
    generatedAt,
    from,
    to,
    currency: requested,
    currencies,
    notices,
  };
}
