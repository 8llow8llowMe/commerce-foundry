'use client';

import { Button } from '@cf/ui';
import { useEffect, useRef, useState, type ReactNode } from 'react';
import { flushSync } from 'react-dom';
import { APPLY_JOBS_HREF } from '@/lib/cafe24-detail-image/contract';
import {
  fetchTransferProduct,
  productIssue,
  registerApply,
  type IssueNotice,
} from '@/lib/cafe24-detail-image/request';
import { sameSelection, selectedShas, type Review } from '@/lib/cafe24-detail-image/review';
import { useJobRequest, type JobRequestView } from '@/lib/cafe24-detail-image/use-job-request';
import { IssueMessage, RequestStatus, UnknownOutcome } from './RequestNotice';

/** 확인 단계에 보일 상품을 읽는 중이거나, 읽지 못했다 */
type Lookup =
  { kind: 'reading' } | IssueNotice | { kind: 'limited'; waitMs: number; waiting: boolean };

/**
 * 고른 이미지를 상품 본문에 반영하는 작업을 요청한다(#678). 되돌리는 API 가 없어 상품과 장수를 보이고 한 번 더 묻는다.
 * 이미지를 보지 않은 상태(`review` 없음)에서는 앞 요청의 결과만 안내한다.
 */
export function ApplyRequest({
  transferJobId,
  operatorId,
  review,
  onClosed,
}: {
  transferJobId: string;
  operatorId: string;
  review: Review | null;
  /** 보관 만료처럼 이 화면에서 더 할 수 없는 오류. 안내는 부모가 그린다 */
  onClosed: (issue: IssueNotice) => void;
}) {
  const [asked, setAsked] = useState<{ shas: string[]; productId: string } | null>(null);
  const [lookup, setLookup] = useState<Lookup | null>(null);
  const reading = useRef(false);
  const leaving = useRef<AbortController | null>(null);
  const request = useJobRequest({
    storageKey: `cf.admin.cafe24-detail-image-apply.unresolved.${operatorId}.${transferJobId}`,
    send: (attempt) => registerApply(attempt, operatorId, leaving.current?.signal),
    onIssue: (issue) => {
      if (issue.kind !== 'error') onClosed(issue);
    },
  });
  const { view } = request;
  const idleRef = useRef<HTMLDivElement>(null);
  const confirmRef = useRef<HTMLParagraphElement>(null);

  // 묻거나 상품을 읽는 동안 선택이 바뀌면 처음부터 다시 묻는다. 고르지 않은 이미지의 변화는 상관없다
  if (asked && !sameSelection(review, asked.shas)) setAsked(null);

  useEffect(() => {
    const controller = new AbortController();
    leaving.current = controller;
    return () => controller.abort();
  }, []);
  useEffect(() => {
    if (asked) confirmRef.current?.focus();
  }, [asked]);
  useEffect(() => {
    if (lookup?.kind !== 'limited' || !lookup.waiting) return;
    const timer = window.setTimeout(() => setLookup({ ...lookup, waiting: false }), lookup.waitMs);
    return () => window.clearTimeout(timer);
  }, [lookup]);

  async function ask() {
    const shas = selectedShas(review);
    const signal = leaving.current?.signal;
    if (reading.current || shas.length === 0) return;
    reading.current = true;
    request.clear();
    setLookup({ kind: 'reading' });
    try {
      const productId = await fetchTransferProduct(transferJobId, signal);
      if (signal?.aborted) return;
      setLookup(null);
      setAsked({ shas, productId });
    } catch (cause) {
      if (signal?.aborted) return;
      const issue = productIssue(cause);
      if (issue.kind === 'limited') setLookup({ ...issue, waiting: true });
      else if (issue.kind === 'error') setLookup(issue);
      else {
        setLookup(null);
        onClosed(issue);
      }
    } finally {
      reading.current = false;
    }
  }

  /** 누른 버튼이 사라지는 일을 한 뒤 포커스를 "반영 요청" 으로 돌린다. 고른 것이 없어 잠겼으면 그 안내로 간다 */
  function backToApply(change: () => void) {
    flushSync(change);
    const idle = idleRef.current;
    (idle?.querySelector<HTMLElement>('button:enabled') ?? idle)?.focus();
  }

  // 결과를 모르는 시도. 처음 보낸 키와 목록으로만 다시 보낸다
  const unsure: Extract<JobRequestView, { kind: 'unknown' }> | null =
    view?.kind === 'unknown'
      ? view
      : view?.kind === 'limited' && view.attempt.unsure
        ? { kind: 'unknown', attempt: view.attempt }
        : null;
  const sentShas = unsure?.attempt?.shas;
  const resendable = sameSelection(review, sentShas);
  // 마지막에 한 일의 결과만 보인다
  const notice = lookup ?? view;
  const waiting = notice?.kind === 'limited' && notice.waiting;

  let step: ReactNode = null;
  if (unsure) {
    step = (
      <UnknownOutcome
        view={unsure}
        jobs={{ href: APPLY_JOBS_HREF, label: '상세 이미지 반영 작업 확인' }}
        closed={!review}
        ready={resendable && !waiting}
        showReason={unsure.refused?.kind === 'error'}
        note={review && sentShas && !resendable && <SentNote review={review} shas={sentShas} />}
        onResend={request.resend}
        onDismiss={() => backToApply(request.dismiss)}
      />
    );
  } else if (view?.kind === 'accepted') {
    step = (
      <p className="text-sm text-muted-fg">
        작업이 끝나도 바뀐 이미지가 없을 수 있습니다. 작업 상세의 반영 결과를 확인해 주세요. 고르지
        않은 이미지는 이 작업이 끝난 뒤 이 화면을 다시 열어 반영할 수 있습니다.
      </p>
    );
  } else if (review && (view?.kind === 'submitting' || asked)) {
    const submitting = view?.kind === 'submitting';
    step = (
      <div className="flex flex-col gap-3 rounded-md bg-muted px-4 py-3">
        <p ref={confirmRef} tabIndex={-1} className="text-sm outline-none">
          {asked ? confirmText(asked, review.items.length) : '요청하는 중입니다.'}
        </p>
        <div className="flex gap-2">
          <Button
            disabled={submitting}
            onClick={() => {
              if (!asked) return;
              setAsked(null);
              request.start(transferJobId, asked.shas);
            }}
          >
            {submitting ? '요청하는 중…' : '반영하기'}
          </Button>
          <Button
            variant="secondary"
            disabled={submitting}
            onClick={() => backToApply(() => setAsked(null))}
          >
            그만두기
          </Button>
        </div>
      </div>
    );
  } else if (review) {
    const busy = lookup?.kind === 'reading';
    const count = selectedShas(review).length;
    step = (
      <div ref={idleRef} tabIndex={-1} className="flex flex-col items-start gap-3 outline-none">
        {notice && 'message' in notice && <IssueMessage issue={notice} />}
        <p className="text-sm">
          고른 이미지 {count}장 / 전체 {review.items.length}장
        </p>
        {count === 0 && (
          <p className="text-sm text-muted-fg">
            반영할 이미지를 한 장 이상 골라 주세요. 불러온 이미지만 고를 수 있습니다.
          </p>
        )}
        <Button
          disabled={!busy && (count === 0 || waiting)}
          aria-disabled={busy || undefined}
          className="aria-disabled:cursor-not-allowed aria-disabled:opacity-50"
          onClick={() => void ask()}
        >
          {busy ? '상품 확인 중…' : '반영 요청'}
        </Button>
      </div>
    );
  }

  return (
    <>
      <RequestStatus
        // 이미지를 닫았거나 처음 보낸 것과 다르게 고르면 다시 보낼 수 없으므로 기다리라는 안내도 거둔다
        view={notice?.kind === 'limited' && (!review || (unsure && !resendable)) ? null : notice}
        acceptedText="상품 본문 반영을 요청했습니다."
        limitedAction={unsure ? undefined : '다시 요청할 수 있습니다.'}
      />
      {step}
    </>
  );
}

function confirmText({ shas, productId }: { shas: string[]; productId: string }, total: number) {
  const left = total - shas.length;
  return [
    `상품 ${productId} 본문에 고른 이미지 ${shas.length}장(전체 ${total}장)을 공개하고 반영합니다.`,
    '고른 이미지에 고객 개인정보가 없음을 확인했다는 뜻으로 요청합니다.',
    left > 0 &&
      `고르지 않은 ${left}장은 이번 요청으로 공개하지 않고 본문도 그대로 둡니다. 앞선 요청에서 공개된 이미지는 계속 공개됩니다.`,
    '지금 본문에 남아 있는 이미지만 바뀝니다. 되돌릴 수 없습니다. 반영할까요?',
  ]
    .filter(Boolean)
    .join(' ');
}

/** 결과를 모르는 요청과 지금 선택이 다를 때. 똑같이 고를 수 있게 처음 보낸 번호를 알린다 */
function SentNote({ review, shas }: { review: Review; shas: readonly string[] }) {
  const numbers = review.items.flatMap(({ sha }, index) => (shas.includes(sha) ? [index + 1] : []));
  return (
    <p className="text-sm">
      처음 보낸 요청은 {numbers.length === shas.length && `${numbers.join(', ')}번 `}이미지{' '}
      {shas.length}장입니다. 지금 고른 이미지가 그때와 달라 같은 요청을 다시 보낼 수 없습니다.
      똑같이 고르거나, 목록을 확인한 뒤 안내를 닫고 새로 요청해 주세요.
    </p>
  );
}
