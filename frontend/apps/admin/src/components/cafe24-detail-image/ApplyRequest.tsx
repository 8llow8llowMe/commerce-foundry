'use client';

import { Button } from '@cf/ui';
import { useEffect, useRef, useState, type ReactNode } from 'react';
import { flushSync } from 'react-dom';
import { APPLY_JOBS_HREF } from '@/lib/cafe24-detail-image/contract';
import { registerApply, type IssueNotice } from '@/lib/cafe24-detail-image/request';
import { canApply, type Review } from '@/lib/cafe24-detail-image/review';
import { useJobRequest } from '@/lib/cafe24-detail-image/use-job-request';
import { IssueMessage, RequestStatus, UnknownOutcome } from './RequestNotice';

/**
 * 확인한 이미지를 상품 본문에 반영하는 작업을 요청한다(#678). 되돌리는 API 가 없어 한 번 더 묻는다.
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
  // 확인을 물을 때의 상태를 들고 있어, 그 뒤 이미지나 체크가 바뀌면 확인 단계가 저절로 풀린다
  const [asked, setAsked] = useState<Review | null>(null);
  const request = useJobRequest({
    storageKey: `cf.admin.cafe24-detail-image-apply.unresolved.${operatorId}.${transferJobId}`,
    send: (attempt) => registerApply(attempt, operatorId),
    onIssue: (issue) => {
      if (issue.kind !== 'error') onClosed(issue);
    },
  });
  const { view } = request;
  const ready = review !== null && canApply(review);
  const idleRef = useRef<HTMLDivElement>(null);
  const confirmRef = useRef<HTMLParagraphElement>(null);

  useEffect(() => {
    if (asked) confirmRef.current?.focus();
  }, [asked]);

  /** 누른 버튼이 사라지는 일을 한 뒤 포커스를 "반영 요청" 으로 돌린다 */
  function backToApply(change: () => void) {
    flushSync(change);
    idleRef.current?.querySelector('button')?.focus();
  }

  const hint = review && !ready && (
    <p className="text-sm text-muted-fg">
      이미지를 모두 불러와 모두 확인해야 반영을 요청할 수 있습니다.
    </p>
  );
  const submitting = view?.kind === 'submitting';
  let step: ReactNode;
  if (view?.kind === 'unknown') {
    step = (
      <>
        <UnknownOutcome
          view={view}
          jobs={{ href: APPLY_JOBS_HREF, label: '상세 이미지 반영 작업 확인' }}
          closed={!review}
          ready={ready}
          showReason={view.refused?.kind === 'error'}
          onResend={request.resend}
          onDismiss={() => backToApply(request.dismiss)}
        />
        {hint}
      </>
    );
  } else if (!review || view?.kind === 'accepted') {
    step = null;
  } else if (view?.kind === 'limited') {
    step = (
      <>
        {hint}
        <Button disabled={view.waiting || !ready} onClick={request.resend}>
          같은 요청 다시 보내기
        </Button>
      </>
    );
  } else if (submitting || (ready && asked === review)) {
    step = (
      <div className="flex flex-col gap-3 rounded-md bg-muted px-4 py-3">
        <p ref={confirmRef} tabIndex={-1} className="text-sm outline-none">
          확인한 이미지를 최대 {review.items.length}장 공개하고 상품 본문에 반영합니다. 지금 본문에
          남아 있는 이미지만 바뀝니다. 되돌릴 수 없습니다. 반영할까요?
        </p>
        <div className="flex gap-2">
          <Button
            disabled={submitting}
            onClick={() => {
              setAsked(null);
              request.start(transferJobId);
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
  } else {
    step = (
      <div ref={idleRef} className="flex flex-col items-start gap-3">
        {view?.kind === 'error' && <IssueMessage issue={view} />}
        {hint}
        <Button disabled={!ready} onClick={() => setAsked(review)}>
          반영 요청
        </Button>
      </div>
    );
  }

  return (
    <>
      <RequestStatus
        // 이미지를 닫으면 다시 보낼 수 없으므로 기다리라는 안내도 거둔다
        view={!review && view?.kind === 'limited' ? null : view}
        acceptedText="상품 본문 반영을 요청했습니다."
      />
      {step}
    </>
  );
}
