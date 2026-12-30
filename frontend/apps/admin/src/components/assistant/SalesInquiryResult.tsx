'use client';

import type { Currency } from '@cf/api-client';
import Link from 'next/link';
import { formatAdminMoney } from '@/lib/admin-money';
import { QUESTION_CURRENCIES } from '@/lib/assistant/question-intake';
import {
  SALES_INQUIRY_JOB,
  salesInquiryHref,
  type SalesAnswer,
  type SalesRow,
} from '@/lib/assistant/sales-inquiry';
import { useAssistantJobPoll, type JobPoll } from '@/lib/assistant/use-job-request';
import { formatDateTime } from '@/lib/display/text';
import { JobProgress } from './JobRequestStatus';

const count = new Intl.NumberFormat('ko-KR');
const currencyName = (code: Currency) =>
  QUESTION_CURRENCIES.find(({ currency }) => currency === code)?.label ?? code;

/** 발급된 문의 ID의 결과 화면. 홈에서 받은 답을 다시 볼 때 쓴다. */
export function SalesInquiryResult({ inquiryId }: { inquiryId: string }) {
  const poll = useAssistantJobPoll(SALES_INQUIRY_JOB, inquiryId);
  return <SalesInquiryView poll={poll} sentence={null} returnTo={salesInquiryHref(inquiryId)} />;
}

/**
 * 매출 문장 질문의 진행과 답. 홈과 결과 화면이 함께 쓴다.
 * 문장은 이 세션의 문의라고 서버가 답한 뒤에만 보인다 — 탭을 벗어난 사이 계정이 바뀌었을 수 있다.
 */
export function SalesInquiryView({
  poll,
  sentence,
  returnTo,
  resultHref,
}: {
  poll: JobPoll<SalesAnswer>;
  /** 이 화면에서 보낸 문장. 응답에는 없으므로 모르면 null */
  sentence: string | null;
  returnTo: string;
  /** 결과 화면 주소. 결과 화면 자신이면 없다 */
  resultHref?: string;
}) {
  const answer = poll.view?.result;
  return (
    <div className="flex flex-col gap-3 text-sm">
      {poll.view &&
        (sentence !== null ? (
          <div>
            <p className="text-muted-fg">보낸 질문</p>
            <p className="font-medium wrap-anywhere">{sentence}</p>
          </div>
        ) : (
          <p className="text-muted-fg">질문 문장은 서버가 돌려주지 않아 여기에 보이지 않습니다.</p>
        ))}
      <JobProgress poll={poll} copy={SALES_INQUIRY_JOB.copy} returnTo={returnTo} />
      {answer && <Answer answer={answer} />}
      {poll.view && resultHref && (
        <p className="text-muted-fg">
          화면을 떠나면 이 내용은 여기에서 사라집니다.{' '}
          <Link
            href={resultHref}
            prefetch={false}
            className="inline-flex min-h-10 items-center text-fg underline underline-offset-4"
          >
            결과 화면 열기
          </Link>
        </p>
      )}
    </div>
  );
}

function Answer({ answer }: { answer: SalesAnswer }) {
  const { kind, period, text, notices, answeredAt } = answer;
  const figures = answer.evidence === null ? null : answer.figures;
  return (
    <div className="flex flex-col gap-3">
      <p className="text-base font-medium wrap-anywhere">{text}</p>
      {notices.length > 0 && (
        <ul className="list-disc space-y-1 pl-5 text-muted-fg">
          {notices.map((notice, index) => (
            <li key={index}>{notice}</li>
          ))}
        </ul>
      )}
      <dl className="space-y-2">
        <Item label="종류">{kind.name}</Item>
        {period && (
          <Item label="기간">
            {period.name} · {period.startDate} ~ {period.endDate} ({period.zone})
            {/* 숫자가 있는 답은 서버 안내(`notices`)가 같은 말을 한다. */}
            {period.clamped &&
              answer.evidence === null &&
              ' · 아직 끝나지 않은 날을 빼고 종료일을 앞당겼습니다.'}
          </Item>
        )}
        {answer.evidence !== null && (
          <>
            <Item label="근거 상태">
              {answer.evidence.name} — {answer.evidence.description}
              {figures && ` (${figures.periodDays}일 중 ${figures.recordedDays}일)`}
            </Item>
            {answer.missingDates.length > 0 && (
              <Item label="매출 기록이 없는 날짜">{answer.missingDates.join(', ')}</Item>
            )}
            {answer.truncatedDates.length > 0 && (
              <Item label="상품 기록이 잘린 날짜">{answer.truncatedDates.join(', ')}</Item>
            )}
          </>
        )}
        <Item label="답한 시각 (이 기기 기준)">
          <time dateTime={answeredAt}>{formatDateTime(answeredAt)}</time>
        </Item>
      </dl>
      {figures?.basis === 'net' && (
        <table className="w-full text-left">
          <caption className="pb-1 text-left text-muted-fg">통화별 순매출과 주문 수</caption>
          <thead className="border-b border-border">
            <tr>
              <th scope="col" className="py-2 pr-3">
                통화
              </th>
              <th scope="col" className="py-2 pr-3 text-right">
                순매출
              </th>
              <th scope="col" className="py-2 text-right">
                주문 수
              </th>
            </tr>
          </thead>
          <tbody>
            {figures.currencies.map(({ currency, netSales, orderCount }) => (
              <tr key={currency} className="border-b border-border">
                <th scope="row" className="py-2 pr-3 font-normal">
                  {currencyName(currency)}
                </th>
                <td className="py-2 pr-3 text-right whitespace-nowrap tabular-nums">
                  {formatAdminMoney(netSales)}
                </td>
                <td className="py-2 text-right tabular-nums">{count.format(orderCount)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      {figures?.basis === 'gross' &&
        figures.currencies.map(({ currency, rows }) => (
          <Ranking
            key={currency}
            caption={`${currencyName(currency)} · 환불을 빼지 않은 주문 금액`}
            nameLabel={kind.code === 'CATEGORY_SALES' ? '카테고리' : '상품'}
            rows={rows}
          />
        ))}
    </div>
  );
}

function Item({ label, children }: { label: string; children: React.ReactNode }) {
  return (
    <div>
      <dt className="text-muted-fg">{label}</dt>
      <dd className="wrap-anywhere">{children}</dd>
    </div>
  );
}

function Ranking({
  caption,
  nameLabel,
  rows,
}: {
  caption: string;
  nameLabel: string;
  rows: SalesRow[];
}) {
  return (
    <table className="w-full text-left">
      <caption className="pb-1 text-left text-muted-fg">{caption}</caption>
      <thead className="border-b border-border">
        <tr>
          <th scope="col" className="py-2 pr-3 whitespace-nowrap">
            순위
          </th>
          <th scope="col" className="w-full py-2 pr-3">
            {nameLabel}
          </th>
          <th scope="col" className="py-2 pr-3 text-right whitespace-nowrap">
            수량
          </th>
          <th scope="col" className="py-2 text-right whitespace-nowrap">
            주문 금액
          </th>
        </tr>
      </thead>
      <tbody>
        {rows.map((row, index) => (
          <tr key={index} className="border-b border-border">
            <td className="py-2 pr-3 tabular-nums">{row.rank}</td>
            <th scope="row" className="py-2 pr-3 font-normal wrap-anywhere">
              {row.name}
            </th>
            <td className="py-2 pr-3 text-right tabular-nums">{count.format(row.quantity)}</td>
            <td className="py-2 text-right whitespace-nowrap tabular-nums">
              {formatAdminMoney(row.amount)}
            </td>
          </tr>
        ))}
      </tbody>
    </table>
  );
}
