'use client';

import { ApiError, apiFetch } from '@cf/api-client';
import { Button } from '@cf/ui';
import Link from 'next/link';
import { useCallback, useEffect, useRef, useState, type ReactNode } from 'react';
import { AccessNotice } from '@/components/AccessNotice';
import { AreaGuide } from '@/components/member-support-guide/AreaGuide';
import { supportConversationTour } from '@/components/member-support-guide/guides';
import { accessDeniedOf, FORBIDDEN_INLINE, type AccessDenied } from '@/lib/api-errors';
import { formatDateTime } from '@/lib/display/text';
import {
  CONVERSATIONS_HREF,
  CONVERSATION_OPERATOR_HEADER,
  CONVERSATION_SESSION_CHANGED,
  conversationPath,
  isConversationEnded,
  type ConversationDetail,
  type ConversationMessage,
} from '@/lib/support/conversations';
import { ConversationActions, ownsActiveConversation } from './ConversationActions';
import { ConversationMessages } from './ConversationMessages';

type LoadResult =
  | { kind: 'ready'; detail: ConversationDetail }
  | { kind: 'denied'; denied: AccessDenied }
  | { kind: 'sessionChanged' }
  | { kind: 'missing' }
  | { kind: 'failed'; saveSessionExpired?: boolean };

type Refresh = { afterMutation: boolean };

type Notice = 'accepted' | 'conflict' | 'forbidden' | 'uncertain';

export function ConversationDetailScreen({
  conversationId,
  canAssign,
  canManage,
  operatorId,
  inboxHref = CONVERSATIONS_HREF,
  aiAnswers = null,
}: {
  conversationId: string;
  canAssign: boolean;
  canManage: boolean;
  operatorId: string | null;
  inboxHref?: string;
  /** AI 답변 · 피드백(#472). null 이면 대화 이력에 AI 답변을 읽지 않는다 */
  aiAnswers?: { canFeedback: boolean } | null;
}) {
  const path = conversationPath(conversationId);
  const [loaded, setLoaded] = useState<{ refresh: Refresh; result: LoadResult } | null>(null);
  const [refresh, setRefresh] = useState<Refresh>({ afterMutation: false });
  const [messagesRefresh, setMessagesRefresh] = useState(0);
  const [showMessages, setShowMessages] = useState(false);
  const [sentReplies, setSentReplies] = useState<ConversationMessage[]>([]);
  // 해결·종료 응답이 확인한 종결 상태. 이후 상세 조회가 실패하거나 늦어도 쓰기 동작을 다시 열지 않는다.
  const [confirmedEnded, setConfirmedEnded] = useState<ConversationDetail | null>(null);
  const [notice, setNotice] = useState<Notice | null>(null);
  const [pending, setPending] = useState(false);
  const [writeForbidden, setWriteForbidden] = useState(false);
  const mutationLock = useRef(false);
  const detailRead = useRef<{ request: AbortController; refresh: Refresh }>(null);
  const readsBlocked = useRef(false);
  const heading = useRef<HTMLHeadingElement>(null);
  const historyRegion = useRef<HTMLElement>(null);

  useEffect(() => {
    if (notice) heading.current?.focus();
  }, [notice]);

  const clearReadData = useCallback(() => {
    // 권한 확인으로 이력 영역을 제거할 때만 그 안의 키보드 초점을 이어준다.
    if (historyRegion.current?.contains(document.activeElement)) heading.current?.focus();
    readsBlocked.current = true;
    setShowMessages(false);
    setConfirmedEnded(null);
    setSentReplies([]);
  }, []);

  const invalidateDetail = useCallback(
    (result: LoadResult) => {
      const active = detailRead.current;
      active?.request.abort();
      clearReadData();
      if (active) {
        setLoaded((previous) =>
          previous?.result.kind === 'sessionChanged'
            ? previous
            : { refresh: active.refresh, result },
        );
      }
    },
    [clearReadData],
  );

  const handleReadDenial = useCallback(
    (denied: AccessDenied, changed = false) => {
      if (changed) {
        invalidateDetail({ kind: 'sessionChanged' });
        return;
      }
      const result: LoadResult =
        denied === 'unauthorized' && canManage && operatorId
          ? { kind: 'failed', saveSessionExpired: true }
          : { kind: 'denied', denied };
      invalidateDetail(result);
    },
    [canManage, invalidateDetail, operatorId],
  );

  const handleReadMissing = useCallback(() => {
    invalidateDetail({ kind: 'missing' });
  }, [invalidateDetail]);

  const sessionChanged = loaded?.result.kind === 'sessionChanged';

  useEffect(() => {
    if (sessionChanged) return;
    const request = new AbortController();
    detailRead.current = { request, refresh };
    const save = (result: LoadResult) => {
      if (request.signal.aborted) return;
      setLoaded({ refresh, result });
      if (result.kind === 'ready') {
        readsBlocked.current = false;
        setShowMessages(true);
      }
      if (
        result.kind === 'denied' ||
        result.kind === 'sessionChanged' ||
        result.kind === 'missing' ||
        (result.kind === 'failed' && result.saveSessionExpired)
      ) {
        clearReadData();
      }
      if (
        refresh.afterMutation &&
        (result.kind === 'ready' || (result.kind === 'failed' && !result.saveSessionExpired))
      ) {
        setMessagesRefresh((value) => value + 1);
      }
    };
    void apiFetch<ConversationDetail>(path, {
      signal: request.signal,
      cache: 'no-store',
      headers: operatorId ? { [CONVERSATION_OPERATOR_HEADER]: operatorId } : undefined,
    }).then(
      (detail) => save({ kind: 'ready', detail }),
      (cause: unknown) => {
        if (request.signal.aborted) return;
        if (cause instanceof ApiError && cause.code === CONVERSATION_SESSION_CHANGED) {
          save({ kind: 'sessionChanged' });
          return;
        }
        const denied = accessDeniedOf(cause);
        if (denied === 'unauthorized' && refresh.afterMutation) {
          save({ kind: 'failed', saveSessionExpired: true });
        } else if (denied) save({ kind: 'denied', denied });
        else if (cause instanceof ApiError && cause.kind === 'notFound') save({ kind: 'missing' });
        else save({ kind: 'failed' });
      },
    );
    return () => request.abort();
  }, [path, refresh, operatorId, clearReadData, sessionChanged]);

  const current = loaded && (sessionChanged || loaded.refresh === refresh) ? loaded.result : null;
  const freshDetail = current?.kind === 'ready' ? current.detail : null;
  const detail =
    current?.kind === 'denied' ||
    sessionChanged ||
    current?.kind === 'missing' ||
    (current?.kind === 'failed' && current.saveSessionExpired)
      ? null
      : isConversationEnded(freshDetail?.conversation.status.code)
        ? freshDetail
        : (confirmedEnded ?? freshDetail);
  const waiting = detail?.conversation.status.code === 'WAITING_AGENT';
  const canAccept = Boolean(canAssign && operatorId && waiting && notice !== 'forbidden');
  const seeAcceptGuide = canAccept && canManage && !writeForbidden;
  const canReply = Boolean(
    canManage &&
    !writeForbidden &&
    operatorId &&
    freshDetail &&
    ownsActiveConversation(detail, conversationId, operatorId),
  );

  function acquireMutation() {
    if (mutationLock.current) return false;
    mutationLock.current = true;
    return true;
  }

  function releaseMutation() {
    mutationLock.current = false;
  }

  async function accept() {
    if (!canAssign || !operatorId || !waiting || notice === 'forbidden' || !acquireMutation())
      return;
    setPending(true);
    setNotice(null);

    try {
      const response = await apiFetch<ConversationDetail>(`${path}/assign`, {
        method: 'POST',
        headers: { [CONVERSATION_OPERATOR_HEADER]: operatorId },
      });
      if (readsBlocked.current) return;
      setLoaded({ refresh, result: { kind: 'ready', detail: response } });
      setNotice('accepted');
    } catch (cause: unknown) {
      if (readsBlocked.current) return;
      const denied = accessDeniedOf(cause);
      if (denied === 'unauthorized') {
        invalidateDetail(
          cause instanceof ApiError && cause.code === CONVERSATION_SESSION_CHANGED
            ? { kind: 'sessionChanged' }
            : { kind: 'denied', denied },
        );
      } else if (denied === 'forbidden') {
        setNotice('forbidden');
        setWriteForbidden(true);
      } else {
        setNotice(
          cause instanceof ApiError && cause.status === 409 && cause.code === 'SUPPORT_021'
            ? 'conflict'
            : 'uncertain',
        );
        // 이미 성공했거나 다른 운영자가 맡았을 수 있다. 쓰기를 재전송하기 전에 상태를 읽는다.
        setRefresh({ afterMutation: false });
      }
    } finally {
      releaseMutation();
      setPending(false);
    }
  }

  function reconcileAction(update?: { ended?: ConversationDetail; reply?: ConversationMessage }) {
    if (readsBlocked.current) return;
    const { ended, reply } = update ?? {};
    if (ended) setConfirmedEnded(ended);
    if (reply) {
      setSentReplies((messages) => [
        ...messages.filter((message) => message.seq !== reply.seq),
        reply,
      ]);
    }
    setRefresh({ afterMutation: true });
  }

  const message = noticeText(notice, detail, operatorId);

  return (
    <div className="flex max-w-4xl flex-col gap-6">
      <Link href={inboxHref} className="w-fit text-sm underline underline-offset-4">
        상담 인박스
      </Link>
      <div className="flex flex-wrap items-center justify-between gap-3">
        <h1 ref={heading} tabIndex={-1} className="text-xl font-semibold">
          상담 상세 #{conversationId}
        </h1>
        {canAccept && (
          <Button onClick={() => void accept()} disabled={pending}>
            {pending ? '수락 중…' : '내가 수락하기'}
          </Button>
        )}
      </div>

      {freshDetail && !sessionChanged && (
        <AreaGuide
          key={String(seeAcceptGuide) + ':' + String(canReply)}
          tour={supportConversationTour(seeAcceptGuide, canReply)}
        />
      )}

      {message && (
        <p
          role={notice === 'accepted' ? 'status' : 'alert'}
          className="rounded-md bg-muted px-4 py-3 text-sm"
        >
          {message}
        </p>
      )}
      {!current && (
        <p role="status" className="text-sm text-muted-fg">
          상담을 불러오는 중…
        </p>
      )}
      {current?.kind === 'denied' && <AccessNotice denied={current.denied} />}
      {sessionChanged && (
        <p role="alert" className="text-sm text-danger">
          이 상담을 열었던 계정으로 다시 로그인해 주세요.
        </p>
      )}
      {current?.kind === 'missing' && (
        <p role="status" className="text-sm text-muted-fg">
          상담을 찾을 수 없습니다.
        </p>
      )}
      {current?.kind === 'failed' && (
        <div className="flex items-center gap-3">
          <p role="alert" className="text-sm text-danger">
            {current.saveSessionExpired
              ? '로그인이 만료되어 상담을 불러올 수 없습니다. 새 탭에서 어드민에 다시 로그인한 뒤 다시 불러와 주세요.'
              : '상담 상세를 불러오지 못했습니다. 잠시 후 다시 시도해 주세요.'}
          </p>
          <Button
            variant="secondary"
            onClick={() => setRefresh({ afterMutation: refresh.afterMutation })}
          >
            다시 불러오기
          </Button>
        </div>
      )}
      {detail && <ConversationOverview detail={detail} operatorId={operatorId} />}
      {showMessages && (
        <ConversationMessages
          ref={historyRegion}
          conversationId={conversationId}
          operatorId={operatorId}
          refresh={messagesRefresh}
          sentReplies={sentReplies}
          onReadDenied={handleReadDenial}
          onReadMissing={handleReadMissing}
          aiAnswers={aiAnswers}
        />
      )}
      {canManage && operatorId && !sessionChanged && (
        <ConversationActions
          key={conversationId + ':' + operatorId}
          conversationId={conversationId}
          operatorId={operatorId}
          detail={freshDetail ? detail : null}
          knownStatus={detail?.conversation.status.code ?? null}
          forbidden={writeForbidden}
          onWriteForbidden={() => setWriteForbidden(true)}
          isMutationLocked={() => mutationLock.current}
          acquireMutation={acquireMutation}
          releaseMutation={releaseMutation}
          onReconcile={reconcileAction}
          onReadDenied={handleReadDenial}
        />
      )}
    </div>
  );
}

function noticeText(
  notice: Notice | null,
  detail: ConversationDetail | null,
  operatorId: string | null,
): string | null {
  switch (notice) {
    case 'accepted':
      return '상담을 수락했습니다.';
    case 'forbidden':
      return FORBIDDEN_INLINE;
    case 'uncertain':
      return '수락 결과를 확인하지 못했습니다. 최신 상담 상태를 확인해 주세요.';
    case 'conflict': {
      const conversation = detail?.conversation;
      if (
        operatorId &&
        conversation?.assigneeMemberId &&
        conversation.assigneeMemberId !== operatorId
      )
        return '다른 운영자가 먼저 수락했습니다.';
      if (conversation && conversation.status.code !== 'WAITING_AGENT')
        return '상담이 수락 대기 상태에서 변경되었습니다.';
      return '다른 운영자가 먼저 수락했거나 상담이 수락 대기 상태에서 변경되었습니다.';
    }
    default:
      return null;
  }
}

function ConversationOverview({
  detail,
  operatorId,
}: {
  detail: ConversationDetail;
  operatorId: string | null;
}) {
  const { conversation, events } = detail;
  const { assigneeMemberId, handoffReason, handoffRequestedAt } = conversation;
  const latestHandoff = events.findLast(
    (event) => event.kind.code === 'HANDOFF_REQUESTED' || event.kind.code === 'HANDOFF_CANCELLED',
  );
  const requestActor =
    latestHandoff?.kind.code === 'HANDOFF_REQUESTED' &&
    latestHandoff.occurredAt === handoffRequestedAt &&
    latestHandoff.reason?.code === handoffReason?.code
      ? latestHandoff.actorType.name
      : '기록 없음';
  const assignment = assigneeMemberId
    ? assigneeMemberId === operatorId
      ? '내 담당'
      : operatorId
        ? '다른 운영자 담당'
        : '배정됨'
    : '미지정';
  const fields: [string, ReactNode][] = [
    ['상태', conversation.status.name],
    ['담당자', assignment],
    ['고객 구분', conversation.customerType.name],
    ['상담 언어', conversation.locale.name],
  ];
  if (assigneeMemberId) fields.push(['담당 운영자 ID', assigneeMemberId]);
  if (handoffReason && handoffRequestedAt) {
    fields.push(
      ['이관 사유', handoffReason.name],
      ['이관 요청 주체', requestActor],
      [
        '이관 요청 시각',
        <time key="handoffRequestedAt" dateTime={handoffRequestedAt}>
          {formatDateTime(handoffRequestedAt)}
        </time>,
      ],
    );
  } else {
    fields.push([
      '이관 요청',
      latestHandoff?.kind.code === 'HANDOFF_CANCELLED'
        ? '현재 이관 요청이 없습니다. 마지막 요청이 취소되었습니다.'
        : '현재 이관 요청이 없습니다.',
    ]);
  }

  return (
    <>
      <section
        aria-labelledby="conversation-overview"
        className="rounded-md border border-border p-4"
      >
        <h2
          id="conversation-overview"
          className="font-semibold"
          data-tour="support-conversation-overview"
        >
          상담 정보
        </h2>
        <dl className="mt-3 grid grid-cols-2 gap-4 text-sm sm:grid-cols-3">
          {fields.map(([label, value]) => (
            <div key={label}>
              <dt className="text-muted-fg">{label}</dt>
              <dd className="mt-1 font-medium">{value}</dd>
            </div>
          ))}
        </dl>
        {conversation.status.code === 'HUMAN_ACTIVE' && (
          <p className="mt-4 text-sm text-muted-fg">
            상담원이 응대 중이며 AI 자동 답변은 중지되었습니다.
          </p>
        )}
      </section>
      <section
        aria-labelledby="conversation-events"
        className="rounded-md border border-border p-4"
      >
        <h2
          id="conversation-events"
          className="font-semibold"
          data-tour="support-conversation-events"
        >
          처리 이력
        </h2>
        {events.length === 0 ? (
          <p className="mt-3 text-sm text-muted-fg">아직 처리 이력이 없습니다.</p>
        ) : (
          <ol className="mt-3 divide-y divide-border text-sm">
            {events.map((event, index) => (
              <li
                key={`${event.occurredAt}-${index}`}
                className="flex flex-wrap justify-between gap-2 py-2"
              >
                <div>
                  <p className="font-medium">{event.kind.name}</p>
                  <p className="text-muted-fg">
                    {event.fromStatus.name} → {event.toStatus.name} · {event.actorType.name}
                    {event.reason && ` · ${event.reason.name}`}
                  </p>
                  {event.kind.code === 'ASSIGNED' && event.assigneeMemberId && (
                    <p className="text-muted-fg">배정된 담당자 ID {event.assigneeMemberId}</p>
                  )}
                </div>
                <time dateTime={event.occurredAt} className="text-muted-fg">
                  {formatDateTime(event.occurredAt)}
                </time>
              </li>
            ))}
          </ol>
        )}
      </section>
    </>
  );
}
