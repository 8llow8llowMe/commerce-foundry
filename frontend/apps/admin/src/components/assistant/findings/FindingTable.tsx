import Link from 'next/link';
import { findingTypeName, type FindingItem } from '@/lib/assistant/findings/types';
import type { CodeName } from '@/lib/product/detail';

const dateTime = new Intl.DateTimeFormat('ko-KR', {
  dateStyle: 'short',
  timeStyle: 'short',
  timeZone: 'Asia/Seoul',
});

/** 시각 표시 — 한국 시간 고정. 읽을 수 없는 값은 "-" (표가 깨지지 않게) */
export function formatFindingTime(value: string | null): string {
  if (!value) return '-';
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? '-' : dateTime.format(date);
}

/** 심각도 표시 이름 — 서버 name 그대로. 비면 코드 값 대신 "-" 를 보인다 */
const severityName = (severity: CodeName | null | undefined) => severity?.name || '-';

/** 심각도 강조 — 긴급(CRITICAL)만 위험 색이다. 모르는 코드는 기본 글자색 */
const severityClass = (severity: CodeName | null | undefined) =>
  severity?.code === 'CRITICAL' ? 'font-medium text-danger' : '';

export type FindingRow = { item: FindingItem; sourceHref: string | null };

/**
 * 탐지 결과 표 — 종류 · 심각도 · 발생 시각 · 이번 회차 첫 탐지 · 마지막 확인 · (닫힌 상태면) 닫힌 시각 · 업무 화면 링크.
 * 종류 · 심각도는 서버 `name`(설명은 `title`)이다. 원천 아이디(`sourceId`)는 보이지 않는다 —
 * 결제 실패 급증만 통화 이름으로 바꿔 종류 옆에 붙인다(`findingTypeName`).
 * 링크 이름에는 발생 시각(표시 문자열)을 붙여 같은 종류의 행끼리도 구분한다.
 */
export function FindingTable({ rows, closed }: { rows: FindingRow[]; closed: boolean }) {
  return (
    <div className="relative overflow-x-auto">
      <table className="w-full min-w-[48rem] text-left text-sm">
        <caption className="sr-only">탐지 결과 목록</caption>
        <thead className="text-muted-fg">
          <tr>
            <th scope="col" className="py-2 pr-4 font-medium">
              종류
            </th>
            <th scope="col" className="py-2 pr-4 font-medium">
              심각도
            </th>
            <th scope="col" className="py-2 pr-4 font-medium">
              발생 시각
            </th>
            <th scope="col" className="py-2 pr-4 font-medium">
              이번 회차 첫 탐지
            </th>
            <th scope="col" className="py-2 pr-4 font-medium">
              마지막 확인
            </th>
            {closed && (
              <th scope="col" className="py-2 pr-4 font-medium">
                닫힌 시각
              </th>
            )}
            <th scope="col" className="py-2 font-medium">
              업무 화면
            </th>
          </tr>
        </thead>
        <tbody>
          {rows.map(({ item, sourceHref }) => (
            <tr key={item.findingId} className="border-t border-border align-top">
              <th
                scope="row"
                className="py-3 pr-4 font-normal whitespace-nowrap"
                title={item.type?.description}
              >
                {findingTypeName(item)}
              </th>
              <td
                className={`py-3 pr-4 whitespace-nowrap ${severityClass(item.severity)}`}
                title={item.severity?.description}
              >
                {severityName(item.severity)}
              </td>
              <td className="py-3 pr-4 whitespace-nowrap text-muted-fg">
                {formatFindingTime(item.occurredAt)}
              </td>
              <td className="py-3 pr-4 whitespace-nowrap">
                {formatFindingTime(item.firstDetectedAt)}
              </td>
              <td className="py-3 pr-4 whitespace-nowrap text-muted-fg">
                {formatFindingTime(item.lastSeenAt)}
              </td>
              {closed && (
                <td className="py-3 pr-4 whitespace-nowrap text-muted-fg">
                  {formatFindingTime(item.resolvedAt)}
                </td>
              )}
              <td className="py-3 whitespace-nowrap">
                {sourceHref ? (
                  <Link
                    href={sourceHref}
                    prefetch={false}
                    aria-label={`${findingTypeName(item)} (발생 ${formatFindingTime(item.occurredAt)}) 업무 화면 열기`}
                    className="underline underline-offset-4"
                  >
                    열기
                  </Link>
                ) : (
                  <span className="text-muted-fg">-</span>
                )}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}
