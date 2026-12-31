'use client';

import { Button } from '@cf/ui';
import Link from 'next/link';
import { useEffect, useRef, useState, type ReactNode } from 'react';
import { UNKNOWN_OUTCOME, type IssueNotice } from '@/lib/cafe24-detail-image/request';
import type { JobRequestView } from '@/lib/cafe24-detail-image/use-job-request';

const LINK_CLASS = 'text-sm underline underline-offset-4';

/** 오류 안내와 다음에 갈 곳. 누른 버튼이 사라지거나 잠기므로 나타날 때 포커스를 옮긴다 */
export function IssueMessage({
  issue,
  showLink = true,
}: {
  issue: Pick<IssueNotice, 'message' | 'link'>;
  /** 그 화면을 쓸 수 없는 역할이면 끈다 */
  showLink?: boolean;
}) {
  const messageRef = useRef<HTMLParagraphElement>(null);
  useEffect(() => messageRef.current?.focus(), []);
  return (
    <div className="flex flex-col items-start gap-2">
      <p ref={messageRef} role="alert" tabIndex={-1} className="text-sm text-danger outline-none">
        {issue.message}
      </p>
      {issue.link && showLink && (
        <Link href={issue.link.href} className={LINK_CLASS}>
          {issue.link.label}
        </Link>
      )}
    </div>
  );
}

/** 접수됨 · 요청 제한. live region 은 늘 두고 내용만 바꾼다 */
export function RequestStatus({
  view,
  acceptedText,
  limitedAction = '같은 요청을 다시 보낼 수 있습니다.',
}: {
  view: JobRequestView | { kind: 'reading' } | { kind: 'limited'; waiting: boolean } | null;
  acceptedText: string;
  /** 요청 제한이 풀린 뒤 할 수 있는 것 */
  limitedAction?: string;
}) {
  const statusRef = useRef<HTMLParagraphElement>(null);
  const kind = view?.kind;
  useEffect(() => {
    if (kind === 'accepted' || kind === 'limited') statusRef.current?.focus();
  }, [kind]);
  return (
    <>
      <p ref={statusRef} role="status" tabIndex={-1} className="text-sm outline-none empty:hidden">
        {view?.kind === 'accepted' && acceptedText}
        {view?.kind === 'limited' &&
          (view.waiting ? `요청이 많습니다. 기다린 뒤 ${limitedAction}` : limitedAction)}
      </p>
      {view?.kind === 'accepted' && (
        <Link href={`/jobs/${view.jobId}`} className={LINK_CLASS}>
          작업 상세 보기
        </Link>
      )}
    </>
  );
}

/**
 * 접수 여부 모름. 작업 목록을 연 뒤에만 안내를 닫거나 같은 요청을 다시 보낼 수 있다.
 * 보내는 동안 이 안내가 사라지므로, 다시 보낸 뒤에는 목록도 다시 열어야 한다.
 */
export function UnknownOutcome({
  view,
  jobs,
  closed,
  ready = true,
  showReason = true,
  note,
  onResend,
  onDismiss,
}: {
  view: Extract<JobRequestView, { kind: 'unknown' }>;
  jobs: { href: string; label: string };
  /** 이 화면에서 더 보낼 수 없다. 안내만 닫을 수 있다 */
  closed: boolean;
  ready?: boolean;
  /** 거절 이유를 다른 곳에서 보여 주면 끈다 */
  showReason?: boolean;
  /** 다시 보낼 수 없는 이유. 잠긴 버튼보다 먼저 읽히게 버튼 앞에 둔다 */
  note?: ReactNode;
  onResend: () => void;
  onDismiss: () => void;
}) {
  const [openedList, setOpenedList] = useState(false);
  const messageRef = useRef<HTMLParagraphElement>(null);
  const { attempt, refused } = view;
  const resendable = attempt !== null && !closed;

  // 화면을 다시 열어 나온 안내(`attempt` 없음)는 포커스를 가져오지 않는다
  useEffect(() => {
    if (attempt) messageRef.current?.focus();
  }, [attempt]);

  return (
    <div className="flex flex-col items-start gap-3">
      {refused && showReason && (
        <IssueMessage issue={refused} showLink={refused.link?.href !== jobs.href} />
      )}
      <p ref={messageRef} role="alert" tabIndex={-1} className="text-sm text-danger outline-none">
        {refused ? `처음 보낸 요청의 ${UNKNOWN_OUTCOME}` : UNKNOWN_OUTCOME}
      </p>
      <Link
        href={jobs.href}
        target="_blank"
        rel="noopener noreferrer"
        onClick={() => setOpenedList(true)}
        className={LINK_CLASS}
      >
        {jobs.label} (새 탭)
      </Link>
      {note}
      <div className="flex flex-wrap gap-2">
        <Button variant="secondary" disabled={!openedList} onClick={onDismiss}>
          {resendable ? '목록에 있습니다 · 안내 닫기' : '목록을 확인했습니다 · 안내 닫기'}
        </Button>
        {resendable && (
          <Button variant="secondary" disabled={!openedList || !ready} onClick={onResend}>
            목록에 없습니다 · 같은 요청 다시 보내기
          </Button>
        )}
      </div>
    </div>
  );
}
