'use client';

import { Button } from '@cf/ui';
import { useEffect, useEffectEvent, useId, useRef, useState, useSyncExternalStore } from 'react';
import { flushSync } from 'react-dom';
import { AccessNotice } from '@/components/AccessNotice';
import { formatAdminMoney } from '@/lib/admin-money';
import {
  JOB_STATUS_LABELS,
  questionAnswerOf,
  questionResultApiPath,
  questionResultHref,
  readQuestionResult,
} from '@/lib/assistant/question-result';
import { formatDateTime } from '@/lib/display/text';
import { JOB_POLL_INTERVAL_MS } from '@/lib/job/detail';
import { PERIOD_LABELS } from '@/lib/sales-report/query';
import { useReportRead } from '@/lib/sales-report/use-report-read';

export function AssistantQuestionResult({ questionId }: { questionId: string }) {
  const [page] = useState(createPageReadStore);
  const readVersion = useSyncExternalStore(page.subscribe, page.getSnapshot, () => 0);
  return readVersion === null ? null : (
    <VisibleQuestionResult key={`${questionId}:${readVersion}`} questionId={questionId} />
  );
}

function createPageReadStore() {
  let pageHidden = false;
  let readVersion = 0;
  return {
    getSnapshot: () => (pageHidden || !isTabVisible() ? null : readVersion),
    subscribe(onChange: () => void) {
      const hidePage = () => {
        pageHidden = true;
        // Commit the removal before the browser can freeze the document in BFCache.
        flushSync(onChange);
      };
      const restorePage = (event: PageTransitionEvent) => {
        if (!event.persisted) return;
        pageHidden = false;
        readVersion += 1;
        onChange();
      };
      document.addEventListener('visibilitychange', onChange);
      window.addEventListener('pagehide', hidePage);
      window.addEventListener('pageshow', restorePage);
      return () => {
        document.removeEventListener('visibilitychange', onChange);
        window.removeEventListener('pagehide', hidePage);
        window.removeEventListener('pageshow', restorePage);
      };
    },
  };
}

function isTabVisible() {
  return document.visibilityState === 'visible';
}

function VisibleQuestionResult({ questionId }: { questionId: string }) {
  const { state, reload } = useReportRead(questionResultApiPath(questionId));
  const [hasRetried, setHasRetried] = useState(false);
  const lastRefreshedState = useRef<typeof state>(null);
  const statusId = useId();
  const errorId = `${statusId}-error`;
  const result = state?.kind === 'ready' ? readQuestionResult(state.data, questionId) : null;
  const source = result?.source;
  const evidence = source?.evidence;
  const answer = questionAnswerOf(result);
  const failed = state?.kind === 'failed' || (state?.kind === 'ready' && !result);

  const questionStatus = result?.status.code;
  const shouldAutoRefresh =
    questionStatus === 'QUEUED' ||
    questionStatus === 'RUNNING' ||
    questionStatus === 'RETRY_WAITING';

  function refresh() {
    if (!state || lastRefreshedState.current === state || !isTabVisible()) return;
    lastRefreshedState.current = state;
    setHasRetried(true);
    reload();
  }

  const refreshAutomatically = useEffectEvent((scheduledState: typeof state) => {
    if (state === scheduledState) refresh();
  });

  useEffect(() => {
    if (!shouldAutoRefresh) return;
    const timer = window.setTimeout(() => refreshAutomatically(state), JOB_POLL_INTERVAL_MS);
    return () => window.clearTimeout(timer);
  }, [state, shouldAutoRefresh]);

  return (
    <>
      <div>
        <Button
          variant="secondary"
          onClick={refresh}
          aria-disabled={!state}
          aria-describedby={!state ? statusId : failed ? errorId : undefined}
          className="aria-disabled:cursor-not-allowed aria-disabled:opacity-50"
        >
          다시 조회
        </Button>
      </div>
      <p
        id={statusId}
        role="status"
        aria-atomic="true"
        className={!state || state.kind === 'notFound' ? 'text-sm text-muted-fg' : 'sr-only'}
      >
        {!state && (hasRetried ? '질문 결과를 다시 불러오는 중…' : '질문 결과를 불러오는 중…')}
        {state?.kind === 'notFound' && '질문 결과를 찾을 수 없습니다.'}
        {result && `질문 상태 ${JOB_STATUS_LABELS[result.status.code]}.`}
        {source && ` 원천 상태 ${JOB_STATUS_LABELS[source.status.code]}.`}
      </p>
      {state?.kind === 'denied' && <AccessNotice denied={state.denied} />}
      <p id={errorId} role="alert" aria-atomic="true" className="text-sm text-danger empty:sr-only">
        {failed ? '질문 결과를 불러오지 못했습니다. 잠시 후 다시 조회해 주세요.' : ''}
      </p>
      {result && (
        <div className="space-y-4">
          {result.status.code === 'SUCCEEDED' && <CopyQuestionResultLink questionId={questionId} />}
          <dl className="space-y-3 rounded-md border border-border p-4 text-sm">
            <div>
              <dt className="text-muted-fg">질문 상태</dt>
              <dd>{JOB_STATUS_LABELS[result.status.code]}</dd>
            </div>
            {result.retryScheduledAt && <RetryTime instant={result.retryScheduledAt} />}
          </dl>
          {result.status.code === 'SUCCEEDED' && !source && (
            <p className="text-sm text-muted-fg">질문의 매출 리포트 원천을 확인할 수 없습니다.</p>
          )}
          {source && (
            <section
              aria-labelledby="assistant-source-heading"
              className="space-y-3 rounded-md border border-border p-4 text-sm"
            >
              <h2 id="assistant-source-heading" className="text-base font-semibold">
                매출 리포트 근거
              </h2>
              <dl className="space-y-2">
                <div>
                  <dt className="text-muted-fg">원천 상태</dt>
                  <dd>{JOB_STATUS_LABELS[source.status.code]}</dd>
                </div>
                {source.retryScheduledAt && <RetryTime instant={source.retryScheduledAt} />}
                <div>
                  <dt className="text-muted-fg">조회 기간</dt>
                  <dd>
                    {PERIOD_LABELS[source.periodType.code]} · {source.startDate} ~ {source.endDate}{' '}
                    ({source.zone})
                  </dd>
                </div>
                <div>
                  <dt className="text-muted-fg">통화</dt>
                  <dd>{source.currency}</dd>
                </div>
              </dl>
              {evidence?.status.code === 'UNVERIFIED' && (
                <p className="text-muted-fg">표시할 수 있는 저장 근거를 확인하지 못했습니다.</p>
              )}
              {evidence && evidence.generatedAt !== null && (
                <>
                  {answer && (
                    <p className="text-base font-medium">
                      {answer}{' '}
                      <span className="text-sm font-normal text-muted-fg">
                        아래 리포트 생성 시각과 일별 순매출이 근거입니다.
                      </span>
                    </p>
                  )}
                  <dl className="space-y-2">
                    <div>
                      <dt className="text-muted-fg">리포트 생성 시각 (이 기기 기준)</dt>
                      <dd>
                        <time dateTime={evidence.generatedAt}>
                          {formatDateTime(evidence.generatedAt)}
                        </time>
                      </dd>
                    </div>
                    <div>
                      <dt className="text-muted-fg">기간 순매출</dt>
                      <dd>
                        {evidence.periodNetSales === null
                          ? '확인 불가'
                          : formatAdminMoney(evidence.periodNetSales)}
                      </dd>
                    </div>
                  </dl>
                  {evidence.status.code === 'PARTIAL' && (
                    <p className="text-muted-fg">근거가 확인된 날짜만 표시합니다.</p>
                  )}
                  <table className="w-full text-left">
                    <caption className="sr-only">확인된 일별 순매출</caption>
                    <thead className="border-b border-border">
                      <tr>
                        <th scope="col" className="py-2">
                          기준일
                        </th>
                        <th scope="col" className="py-2 text-right">
                          순매출
                        </th>
                      </tr>
                    </thead>
                    <tbody>
                      {evidence.dailyNetSales.map(({ date, netSales }) => (
                        <tr key={date} className="border-b border-border">
                          <th scope="row" className="py-2 font-normal">
                            {date}
                          </th>
                          <td className="py-2 text-right tabular-nums">
                            {formatAdminMoney(netSales)}
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </>
              )}
            </section>
          )}
        </div>
      )}
    </>
  );
}

function CopyQuestionResultLink({ questionId }: { questionId: string }) {
  const [notice, setNotice] = useState('');

  async function copyLink() {
    const url = new URL(questionResultHref(questionId), window.location.origin);
    try {
      await navigator.clipboard.writeText(url.href);
      setNotice('결과 링크를 복사했습니다.');
    } catch {
      setNotice('복사하지 못했습니다. 브라우저 주소창에서 링크를 복사해 주세요.');
    }
  }

  return (
    <div className="space-y-2 text-sm">
      <p className="text-muted-fg">링크를 열려면 질문을 요청한 계정과 조회 권한이 필요합니다.</p>
      <Button variant="secondary" onClick={copyLink}>
        결과 링크 복사
      </Button>
      <p role="status" className="text-muted-fg">
        {notice}
      </p>
    </div>
  );
}

function RetryTime({ instant }: { instant: string }) {
  return (
    <div>
      <dt className="text-muted-fg">재시도 예약 시각 (이 기기 기준)</dt>
      <dd>
        <time dateTime={instant}>{formatDateTime(instant)}</time>
      </dd>
    </div>
  );
}
