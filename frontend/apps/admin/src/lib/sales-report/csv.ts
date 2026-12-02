import type { ReportContent, ReportDetail } from './report';

type Cell = string | number | null;

function csvCell(value: Cell): string {
  if (value === null) return '';
  if (typeof value === 'number') return String(value);

  // 스프레드시트가 이름이나 안내 문구를 수식으로 해석하지 않게 한다.
  const text =
    /^[\t\r\n]/.test(value) || /^[=+\-@＝＋－＠]/u.test(value.trimStart()) ? "'" + value : value;
  return '"' + text.replaceAll('"', '""') + '"';
}

export function salesReportCsv(report: ReportDetail, content: ReportContent): string {
  const rows: Cell[][] = [['구분', '통화', '항목', '지표', '값', '단위']];
  const add = (
    group: string,
    currency: string,
    item: string,
    metrics: [string, Cell, string?][],
  ) => {
    for (const [label, value, unit = ''] of metrics) {
      rows.push([group, currency, item, label, value, unit]);
    }
  };
  add('기본 정보', '', '', [
    ['기간 유형', report.periodType.name],
    ['시작일', content.startDate],
    ['종료일', content.endDate],
    ['직전 시작일', content.previousStartDate],
    ['직전 종료일', content.previousEndDate],
    ['매장 시간대', content.zone],
    ['생성 방식', report.source.name],
    ['생성 시각', report.generatedAt],
    ['정의 버전', report.definitionVersion],
    ['원천 집계 버전', content.sourceDefinitionVersions.join(', ')],
    ['기록 없는 날짜', content.missingDates.join(', ')],
    ['상품 집계 일부인 날짜', content.truncatedDates.join(', ')],
    ['직전 기간 기록 없는 날짜 수', content.previousMissingDateCount, '일'],
    ...report.notices.map((notice): [string, string] => ['안내', notice]),
  ]);

  for (const {
    currency,
    totals,
    comparison,
    shippingScopes,
    topProducts,
    categories,
    paymentMethods,
  } of content.currencies) {
    const money = currency === 'USD' ? '센트' : '원';
    add('이번 기간 합계', currency, '', [
      ['결제 금액', totals.grossAmount, money],
      ['환불 금액', totals.refundedAmount, money],
      ['순매출', totals.netAmount, money],
      ['주문 수', totals.orderCount, '건'],
      ['객단가', totals.averageOrderAmount, money],
      ['취소 주문 수', totals.cancellationOrderCount, '건'],
      ['취소율', totals.cancellationRate, '비율'],
      ['반품 주문 수', totals.returnOrderCount, '건'],
      ['반품률', totals.returnRate, '비율'],
    ]);
    const comparisons = [
      {
        label: '주문 수',
        previous: comparison.previousOrderCount,
        change: comparison.orderCount,
        unit: '건',
      },
      {
        label: '결제 금액',
        previous: comparison.previousGrossAmount,
        change: comparison.grossAmount,
        unit: money,
      },
      {
        label: '순매출',
        previous: comparison.previousNetAmount,
        change: comparison.netAmount,
        unit: money,
      },
    ];
    for (const { label, previous, change, unit } of comparisons) {
      add('직전 기간 대비', currency, label, [
        ['직전 기간 값', previous, unit],
        ['차이', change.difference, unit],
        ['증감률', change.rate, '비율'],
      ]);
    }
    for (const row of shippingScopes) {
      const scope =
        row.shippingScope === 'DOMESTIC'
          ? '국내'
          : row.shippingScope === 'INTERNATIONAL'
            ? '해외'
            : row.shippingScope;
      add('배송 범위별 매출', currency, scope, [
        ['주문 수', row.orderCount, '건'],
        ['결제 금액', row.grossAmount, money],
        ['환불 금액', row.refundedAmount, money],
        ['순매출', row.netAmount, money],
      ]);
    }
    for (const row of topProducts) {
      add('상위 상품', currency, row.productName, [
        ['순위', row.rank],
        ['수량', row.quantity],
        ['상품 금액 합', row.lineAmount, money],
        ['주문 수', row.orderCount, '건'],
      ]);
    }
    for (const row of categories) {
      add('카테고리별 매출', currency, row.rootCategoryName ?? '미분류', [
        ['수량', row.quantity],
        ['상품 금액 합', row.lineAmount, money],
      ]);
    }
    for (const row of paymentMethods) {
      add('결제수단별 승인', currency, row.method, [
        ['승인 건수', row.approvalCount, '건'],
        ['최초 승인 원금', row.grossApprovedAmount, money],
      ]);
    }
  }

  return '\uFEFF' + rows.map((row) => row.map(csvCell).join(',')).join('\r\n') + '\r\n';
}
