import type { Currency, PageResponse } from '@cf/api-client';
import type { StatusMeta } from '@/lib/job/types';
import { isPeriodType, isReportId, type PeriodType } from './query';

type ReportItem = {
  reportId: string;
  periodType: StatusMeta & { code: PeriodType };
  startDate: string;
  endDate: string;
  source: StatusMeta;
  jobId: string | null;
  definitionVersion: string;
  generatedAt: string;
};

export type ReportDetail = ReportItem & { notices: string[]; result: unknown };
export type ReportsPage = PageResponse<ReportItem>;

type Change = { difference: number; rate: number | null };
type Totals = {
  orderCount: number;
  grossAmount: number;
  refundedAmount: number;
  netAmount: number;
  averageOrderAmount: number | null;
  cancellationOrderCount: number;
  returnOrderCount: number;
  cancellationRate: number | null;
  returnRate: number | null;
};

export type ReportCurrency = {
  currency: Currency;
  totals: Totals;
  comparison: {
    previousOrderCount: number;
    previousGrossAmount: number;
    previousNetAmount: number;
    orderCount: Change;
    grossAmount: Change;
    netAmount: Change;
  };
  shippingScopes: {
    shippingScope: string;
    orderCount: number;
    grossAmount: number;
    refundedAmount: number;
    netAmount: number;
  }[];
  topProducts: {
    productId: string;
    productName: string;
    rank: number;
    quantity: number;
    lineAmount: number;
    orderCount: number;
  }[];
  categories: {
    rootCategoryId: string | null;
    rootCategoryName: string | null;
    classified: boolean;
    quantity: number;
    lineAmount: number;
  }[];
  paymentMethods: { method: string; approvalCount: number; grossApprovedAmount: number }[];
};

export type ReportContent = {
  periodType: PeriodType;
  startDate: string;
  endDate: string;
  previousStartDate: string;
  previousEndDate: string;
  zone: string;
  currencies: ReportCurrency[];
  missingDates: string[];
  truncatedDates: string[];
  previousMissingDateCount: number;
  sourceDefinitionVersions: string[];
};

const record = (value: unknown): value is Record<string, unknown> =>
  typeof value === 'object' && value !== null && !Array.isArray(value);
const string = (value: unknown): value is string => typeof value === 'string';
const integer = (value: unknown): value is number => Number.isSafeInteger(value);
const count = (value: unknown): value is number => integer(value) && value >= 0;
const rate = (value: unknown) =>
  value === null || (typeof value === 'number' && Number.isFinite(value));
const listOf = (value: unknown, accepts: (item: unknown) => boolean) =>
  Array.isArray(value) && value.every(accepts);
const integers = (row: Record<string, unknown>, keys: string[]) =>
  keys.every((key) => integer(row[key]));
const metadata = (value: unknown): value is StatusMeta =>
  record(value) && string(value.code) && string(value.name) && string(value.description);

export function isReportDate(value: unknown): value is string {
  if (!string(value) || !/^\d{4}-\d{2}-\d{2}$/.test(value)) return false;
  const instant = new Date(value);
  return Number.isFinite(instant.getTime()) && instant.toISOString().startsWith(value + 'T');
}

function isReportItem(value: unknown): value is ReportItem {
  return (
    record(value) &&
    isReportId(value.reportId) &&
    metadata(value.periodType) &&
    isPeriodType(value.periodType.code) &&
    isReportDate(value.startDate) &&
    isReportDate(value.endDate) &&
    value.startDate <= value.endDate &&
    metadata(value.source) &&
    (value.jobId === null || isReportId(value.jobId)) &&
    string(value.definitionVersion) &&
    string(value.generatedAt) &&
    Number.isFinite(Date.parse(value.generatedAt))
  );
}

export function isReportsPage(value: unknown): value is ReportsPage {
  return (
    record(value) &&
    listOf(value.contents, isReportItem) &&
    count(value.page) &&
    count(value.size) &&
    count(value.totalElements) &&
    count(value.totalPages)
  );
}

export function isReportDetail(value: unknown): value is ReportDetail {
  return record(value) && listOf(value.notices, string) && isReportItem(value);
}

function isCurrencySection(value: unknown): value is ReportCurrency {
  if (!record(value) || (value.currency !== 'KRW' && value.currency !== 'USD')) return false;
  const { totals, comparison } = value;
  const change = (item: unknown) => record(item) && integer(item.difference) && rate(item.rate);
  return (
    record(totals) &&
    integers(totals, [
      'orderCount',
      'grossAmount',
      'refundedAmount',
      'netAmount',
      'cancellationOrderCount',
      'returnOrderCount',
    ]) &&
    (totals.averageOrderAmount === null || integer(totals.averageOrderAmount)) &&
    rate(totals.cancellationRate) &&
    rate(totals.returnRate) &&
    record(comparison) &&
    integers(comparison, ['previousOrderCount', 'previousGrossAmount', 'previousNetAmount']) &&
    change(comparison.orderCount) &&
    change(comparison.grossAmount) &&
    change(comparison.netAmount) &&
    listOf(
      value.shippingScopes,
      (row) =>
        record(row) &&
        string(row.shippingScope) &&
        integers(row, ['orderCount', 'grossAmount', 'refundedAmount', 'netAmount']),
    ) &&
    listOf(
      value.topProducts,
      (row) =>
        record(row) &&
        isReportId(row.productId) &&
        string(row.productName) &&
        integers(row, ['rank', 'quantity', 'lineAmount', 'orderCount']),
    ) &&
    listOf(
      value.categories,
      (row) =>
        record(row) &&
        typeof row.classified === 'boolean' &&
        (row.classified
          ? isReportId(row.rootCategoryId) && string(row.rootCategoryName)
          : row.rootCategoryId === null && row.rootCategoryName === null) &&
        integers(row, ['quantity', 'lineAmount']),
    ) &&
    listOf(
      value.paymentMethods,
      (row) =>
        record(row) &&
        string(row.method) &&
        integers(row, ['approvalCount', 'grossApprovedAmount']),
    )
  );
}

/** 결과 JSON은 저장 당시 스키마를 따른다. 정의를 모르거나 안전하게 읽을 수 없으면 메타데이터만 표시한다. */
function isReportContent(value: unknown): value is ReportContent {
  return (
    record(value) &&
    isPeriodType(value.periodType) &&
    isReportDate(value.startDate) &&
    isReportDate(value.endDate) &&
    isReportDate(value.previousStartDate) &&
    isReportDate(value.previousEndDate) &&
    value.previousStartDate <= value.previousEndDate &&
    value.previousEndDate < value.startDate &&
    string(value.zone) &&
    value.zone.length > 0 &&
    Array.isArray(value.currencies) &&
    value.currencies.every(isCurrencySection) &&
    new Set(value.currencies.map((section) => section.currency)).size === value.currencies.length &&
    listOf(value.missingDates, isReportDate) &&
    listOf(value.truncatedDates, isReportDate) &&
    count(value.previousMissingDateCount) &&
    listOf(value.sourceDefinitionVersions, string)
  );
}

export function readReportContent(report: ReportDetail): ReportContent | null {
  const { result } = report;
  if (
    report.definitionVersion !== 'v1' ||
    !isReportContent(result) ||
    report.periodType.code !== result.periodType ||
    report.startDate !== result.startDate ||
    report.endDate !== result.endDate
  )
    return null;
  return result;
}
