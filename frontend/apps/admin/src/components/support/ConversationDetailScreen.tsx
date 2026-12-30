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
  advanceCustomerInquiry,
  CONVERSATIONS_HREF,
  CONVERSATION_OPERATOR_HEADER,
  CONVERSATION_SESSION_CHANGED,
  conversationPath,
  customerInquirySummary,
  isConversationEnded,
  NO_CUSTOMER_INQUIRY,
  siblingConversationHref,
  type ConversationDetail,
  type ConversationMessage,
  type ConversationSummary,
  type CustomerInquiry,
  type CustomerInquirySummary,
} from '@/lib/support/conversations';
import { onHandoffReceived } from '@/lib/support/handoff-events';
import { ConversationActions, ownsActiveConversation } from './ConversationActions';
import { ConversationMessages } from './ConversationMessages';
import { ConversationRetentionHold } from './ConversationRetentionHold';

type LoadResult =
  | { kind: 'ready'; detail: ConversationDetail }
  | { kind: 'denied'; denied: AccessDenied }
  | { kind: 'sessionChanged' }
  | { kind: 'missing' }
  | { kind: 'failed'; saveSessionExpired?: boolean };

type Refresh = { afterMutation: boolean };

type Notice = 'accepted' | 'conflict' | 'forbidden' | 'uncertain';

/** 상세를 화면 뒤에서 다시 읽는 간격. 새 메시지 · 같은 상담의 이관 알림이 오면 그 전에 읽는다 */
export const DETAIL_REFRESH_INTERVAL = 30_000;
/** 같은 변경 안내가 이어질 때 비웠다 다시 채우기까지의 간격(스크린리더가 다시 읽게) */
export const CHANGE_NOTICE_REFILL_MS = 100;

export function ConversationDetailScreen({
  conversationId,
  canAssign,
  canManage,
  operatorId,
  inboxHref = CONVERSATIONS_HREF,
  aiAnswers = null,
  retentionHold = false,
}: {
  conversationId: string;
  canAssign: boolean;
  canManage: boolean;
  operatorId: string | null;
  inboxHref?: string;
  /** AI 답변 · 피드백(#472). null 이면 대화 이력에 AI 답변을 읽지 않는다 */
  aiAnswers?: { canFeedback: boolean } | null;
  /** 본문 삭제 보류(BE #470). false 면 보류 상태를 읽지 않는다 */
  retentionHold?: boolean;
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
  const [customerInquiry, setCustomerInquiry] = useState<CustomerInquiry>(NO_CUSTOMER_INQUIRY);
  // 화면 뒤 재조회가 상태 · 담당자 · 이관 요청을 바꿨을 때의 안내. 늘 있는 status 영역에 넣어 초점을 옮기지 않고 읽힌다
  const [changeNotice, setChangeNotice] = useState('');
  const shownChangeNotice = useRef('');
  const changeNoticeTimer = useRef<ReturnType<typeof setTimeout>>(undefined);
  const mutationLock = useRef(false);
  // Retry-After 는 effect 가 다시 시작해도(쓰기 뒤 재조회 등) 지킨다
  const detailRetryAt = useRef(0);
  // 쓰기를 시작하거나 수락 응답을 반영할 때 올린다. 그 전에 나간 화면 뒤 재조회 결과는 버린다
  const detailEpoch = useRef(0);
  const shownDetail = useRef<ConversationDetail>(null);
  const focusBeforeBackground = useRef<Element>(null);
  const requestDetailRefresh = useRef<() => void>(() => {});
  const detailRead = useRef<{ cancel: () => void; refresh: Refresh }>(null);
  const readsBlocked = useRef(false);
  const heading = useRef<HTMLHeadingElement>(null);
  const historyRegion = useRef<HTMLElement>(null);
  const holdRegion = useRef<HTMLElement>(null);

  useEffect(() => {
    if (notice) heading.current?.focus();
  }, [notice]);

  /** 바뀐 항목이 같은 안내가 이어지면 비웠다가 다시 채운다. 빈 문자열은 안내를 지운다 */
  const announceChange = useCallback((text: string) => {
    clearTimeout(changeNoticeTimer.current);
    const repeated = text !== '' && text === shownChangeNotice.current;
    shownChangeNotice.current = repeated ? '' : text;
    setChangeNotice(shownChangeNotice.current);
    if (!repeated) return;
    changeNoticeTimer.current = setTimeout(() => {
      shownChangeNotice.current = text;
      setChangeNotice(text);
    }, CHANGE_NOTICE_REFILL_MS);
  }, []);

  useEffect(() => () => clearTimeout(changeNoticeTimer.current), []);

  const clearReadData = useCallback(() => {
    // 권한 확인으로 이력 · 보류 영역을 제거할 때만 그 안의 키보드 초점을 이어준다.
    if (
      [historyRegion, holdRegion].some((region) => region.current?.contains(document.activeElement))
    ) {
      heading.current?.focus();
    }
    readsBlocked.current = true;
    setShowMessages(false);
    setConfirmedEnded(null);
    setSentReplies([]);
    setCustomerInquiry(NO_CUSTOMER_INQUIRY);
    announceChange('');
  }, [announceChange]);

  const invalidateDetail = useCallback(
    (result: LoadResult) => {
      const active = detailRead.current;
      active?.cancel();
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
    let attempt: AbortController | null = null;
    let cancelled = false;

    function cancelAttempt() {
      attempt?.abort();
      attempt = null;
    }

    function cancel() {
      cancelled = true;
      cancelAttempt();
      window.removeEventListener('online', resume);
      window.removeEventListener('offline', pause);
    }

    function resume() {
      void read();
    }

    function waitForConnection() {
      window.addEventListener('online', resume, { once: true });
    }

    function pause() {
      if (!attempt) return;
      cancelAttempt();
      waitForConnection();
    }

    detailRead.current = { cancel, refresh };
    const save = (result: LoadResult) => {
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
    async function read() {
      if (cancelled || attempt) return;
      if (refresh.afterMutation && !navigator.onLine) {
        waitForConnection();
        return;
      }
      const request = new AbortController();
      attempt = request;
      try {
        const detail = await apiFetch<ConversationDetail>(path, {
          signal: request.signal,
          cache: 'no-store',
          headers: operatorId ? { [CONVERSATION_OPERATOR_HEADER]: operatorId } : undefined,
        });
        if (!request.signal.aborted) save({ kind: 'ready', detail });
      } catch (cause: unknown) {
        if (request.signal.aborted) return;
        if (cause instanceof ApiError && cause.code === CONVERSATION_SESSION_CHANGED) {
          save({ kind: 'sessionChanged' });
          return;
        }
        if (
          refresh.afterMutation &&
          !navigator.onLine &&
          cause instanceof ApiError &&
          cause.kind === 'network'
        ) {
          waitForConnection();
          return;
        }
        const denied = accessDeniedOf(cause);
        if (denied === 'unauthorized' && refresh.afterMutation) {
          save({ kind: 'failed', saveSessionExpired: true });
        } else if (denied) save({ kind: 'denied', denied });
        else if (cause instanceof ApiError && cause.kind === 'notFound') save({ kind: 'missing' });
        else save({ kind: 'failed' });
      } finally {
        if (attempt === request) attempt = null;
      }
    }

    if (refresh.afterMutation) window.addEventListener('offline', pause);
    void read();
    return cancel;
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
  // 해결 · 종료된 상담은 더 바뀌지 않는다(재개 전이 없음 — 재문의는 새 상담)
  const backgroundReady =
    current?.kind === 'ready' &&
    !sessionChanged &&
    !isConversationEnded(detail?.conversation.status.code);

  useEffect(() => {
    shownDetail.current = freshDetail;
  }, [freshDetail]);

  // 화면 뒤 재조회로 지금 초점이 있던 버튼(수락 등)이 사라지면 제목으로 옮긴다
  useEffect(() => {
    const focused = focusBeforeBackground.current;
    focusBeforeBackground.current = null;
    if (focused && focused !== document.body && !focused.isConnected) heading.current?.focus();
  }, [loaded]);

  /*
   * 상세 자동 갱신(#473) — 다른 운영자의 수락 · 종료, 고객의 이관 취소를 반영한다.
   * 상세를 보이는 동안 30초마다, 그리고 새 메시지 · 같은 상담의 이관 알림이 오면 바로 다시 읽는다.
   * 탭이 숨었거나 오프라인이면 읽지 않고 돌아오면 읽는다. 한 번에 하나만 읽고 그 사이 요청은 끝난 뒤 한 번 더 읽는다.
   * 429 는 Retry-After(기본 3초, 1초~1시간)까지 읽지 않는다. 그 밖 실패는 화면을 그대로 두고 다음 주기에 다시 읽는다.
   * 401 · 403 · 404 · 계정 전환은 메시지 조회와 같이 상세와 이력을 지운다.
   */
  useEffect(() => {
    if (!backgroundReady) return;
    let timer: ReturnType<typeof setTimeout> | undefined;
    let active: AbortController | null = null;
    let again = false;
    let due = !navigator.onLine;
    const visible = () => !document.hidden && navigator.onLine;

    function schedule(delay: number) {
      clearTimeout(timer);
      timer = setTimeout(run, delay);
    }

    function finish(controller: AbortController, delay: number) {
      if (active !== controller) return;
      active = null;
      if (again) {
        again = false;
        run();
      } else schedule(delay);
    }

    function run() {
      clearTimeout(timer);
      // 권한 확인 · 계정 전환으로 지운 화면은 다시 읽지 않는다(이 effect 정리보다 먼저 올 수 있다)
      if (readsBlocked.current) return;
      if (active) {
        again = true;
        return;
      }
      const wait = detailRetryAt.current - Date.now();
      if (wait > 0) return schedule(wait);
      if (!visible()) {
        due = true;
        return;
      }
      // 쓰기가 끝나면 그 쓰기가 상세를 다시 읽는다
      if (mutationLock.current) return schedule(DETAIL_REFRESH_INTERVAL);
      due = false;
      const controller = new AbortController();
      active = controller;
      const epoch = detailEpoch.current;
      apiFetch<ConversationDetail>(path, {
        signal: controller.signal,
        cache: 'no-store',
        headers: operatorId ? { [CONVERSATION_OPERATOR_HEADER]: operatorId } : undefined,
      }).then(
        (fresh) => {
          if (active !== controller) return;
          if (epoch === detailEpoch.current && !mutationLock.current && !readsBlocked.current) {
            const before = shownDetail.current?.conversation;
            // 바뀐 것이 없으면 이전 안내를 지운다
            announceChange(before ? changeNoticeText(before, fresh.conversation, operatorId) : '');
            focusBeforeBackground.current = document.activeElement;
            setLoaded({ refresh, result: { kind: 'ready', detail: fresh } });
          }
          finish(controller, DETAIL_REFRESH_INTERVAL);
        },
        (cause: unknown) => {
          if (active !== controller) return;
          if (cause instanceof ApiError && cause.code === CONVERSATION_SESSION_CHANGED) {
            active = null;
            handleReadDenial('unauthorized', true);
            return;
          }
          const denied = accessDeniedOf(cause);
          if (denied) {
            active = null;
            handleReadDenial(denied);
            return;
          }
          if (cause instanceof ApiError && cause.kind === 'notFound') {
            active = null;
            handleReadMissing();
            return;
          }
          if (cause instanceof ApiError && cause.kind === 'rateLimited') {
            const wait = Math.min(3_600, Math.max(1, cause.retryAfterSec ?? 3)) * 1_000;
            detailRetryAt.current = Date.now() + wait;
            // 그 사이 들어온 요청은 Retry-After 가 지난 뒤 읽는다(run 이 detailRetryAt 까지 미룬다)
            finish(controller, Math.max(wait, DETAIL_REFRESH_INTERVAL));
            return;
          }
          finish(controller, DETAIL_REFRESH_INTERVAL);
        },
      );
    }

    function resume() {
      if (due && visible()) run();
    }

    // 오프라인 · 숨김 — 진행 중인 조회를 버리고 돌아오면 한 번 읽는다(밀린 요청은 그 한 번에 합친다)
    function pause() {
      again = false;
      if (!active) return;
      active.abort();
      active = null;
      due = true;
    }

    function onOffline() {
      // 조회가 진행 중이지 않아도 끊긴 사이 상담 상태가 바뀌었을 수 있다.
      due = true;
      pause();
    }

    function onVisibilityChange() {
      if (document.hidden) pause();
      else resume();
    }

    requestDetailRefresh.current = run;
    document.addEventListener('visibilitychange', onVisibilityChange);
    window.addEventListener('online', resume);
    window.addEventListener('offline', onOffline);
    schedule(DETAIL_REFRESH_INTERVAL);
    return () => {
      requestDetailRefresh.current = () => {};
      active?.abort();
      active = null;
      clearTimeout(timer);
      document.removeEventListener('visibilitychange', onVisibilityChange);
      window.removeEventListener('online', resume);
      window.removeEventListener('offline', onOffline);
    };
  }, [
    backgroundReady,
    path,
    operatorId,
    refresh,
    handleReadDenial,
    handleReadMissing,
    announceChange,
  ]);

  useEffect(
    () =>
      onHandoffReceived(({ conversationIds }) => {
        if (conversationIds.includes(conversationId)) requestDetailRefresh.current();
      }),
    [conversationId],
  );

  const refreshDetailForMessages = useCallback(() => requestDetailRefresh.current(), []);
  const readMessagePage = useCallback((messages: ConversationMessage[], hasNext: boolean) => {
    if (readsBlocked.current) return;
    setCustomerInquiry((state) => advanceCustomerInquiry(state, messages, hasNext));
  }, []);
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
    detailEpoch.current += 1;
    announceChange('');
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
      detailEpoch.current += 1;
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
      {/* 늘 두는 알림 영역 — 문구를 새로 넣을 때 읽힌다. 비어 있으면 자리를 차지하지 않는다 */}
      <p role="status" data-change-notice className="text-sm text-muted-fg empty:sr-only">
        {changeNotice}
      </p>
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
      {detail && (
        <ConversationOverview
          detail={detail}
          operatorId={operatorId}
          inquiry={customerInquirySummary(customerInquiry)}
          inboxHref={inboxHref}
        />
      )}
      {showMessages && retentionHold && (
        <ConversationRetentionHold
          key={`hold:${conversationId}:${operatorId ?? ''}`}
          ref={holdRegion}
          conversationId={conversationId}
          operatorId={operatorId}
          canWrite={Boolean(canManage && operatorId && !writeForbidden)}
          onWriteForbidden={() => setWriteForbidden(true)}
          onReadDenied={handleReadDenial}
          onReadMissing={handleReadMissing}
        />
      )}
      {showMessages && (
        <ConversationMessages
          ref={historyRegion}
          conversationId={conversationId}
          operatorId={operatorId}
          refresh={messagesRefresh}
          sentReplies={sentReplies}
          onReadDenied={handleReadDenial}
          onReadMissing={handleReadMissing}
          onPageRead={readMessagePage}
          onNewMessages={refreshDetailForMessages}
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

function assignmentLabel(assigneeMemberId: string | null, operatorId: string | null): string {
  if (!assigneeMemberId) return '미지정';
  if (assigneeMemberId === operatorId) return '내 담당';
  return operatorId ? '다른 운영자 담당' : '배정됨';
}

type ConversationState = ConversationDetail['conversation'];

/** 화면 뒤 재조회에서 바뀐 항목(상태 · 담당자 · 이관 요청)을 새 값과 함께 적는다. 바뀐 것이 없으면 '' */
export function changeNoticeText(
  before: ConversationState,
  after: ConversationState,
  operatorId: string | null,
): string {
  const changes: string[] = [];
  if (before.status.code !== after.status.code) changes.push(`상태 ${after.status.name}`);
  if (before.assigneeMemberId !== after.assigneeMemberId) {
    changes.push(`담당자 ${assignmentLabel(after.assigneeMemberId, operatorId)}`);
  }
  if (before.handoffRequestedAt !== after.handoffRequestedAt) {
    changes.push(after.handoffRequestedAt ? '새 이관 요청' : '이관 요청 취소');
  }
  return changes.length === 0
    ? ''
    : `다른 곳에서 상담이 바뀌어 최신 정보로 갱신했습니다: ${changes.join(', ')}.`;
}

type CodeMetadata = ConversationState['status'];

/** 이관 사유와 AI 판단의 세부 사유. 세부 사유가 없으면 사유만 */
function reasonLabel(reason: CodeMetadata, reasonDetail: CodeMetadata | null | undefined): string {
  return reasonDetail ? `${reason.name} (${reasonDetail.name})` : reason.name;
}

function ConversationOverview({
  detail,
  operatorId,
  inquiry,
  inboxHref,
}: {
  detail: ConversationDetail;
  operatorId: string | null;
  inquiry: CustomerInquirySummary;
  inboxHref: string;
}) {
  const { conversation, events, previousConversation } = detail;
  const { assigneeMemberId, handoffReason, handoffRequestedAt } = conversation;
  const latestHandoff = events.findLast(
    (event) => event.kind.code === 'HANDOFF_REQUESTED' || event.kind.code === 'HANDOFF_CANCELLED',
  );
  // 지금 이관 요청을 만든 이력. 시각 · 사유가 어긋나면 다른 요청이라 주체 · 세부 사유를 붙이지 않는다
  const currentRequest =
    latestHandoff?.kind.code === 'HANDOFF_REQUESTED' &&
    latestHandoff.occurredAt === handoffRequestedAt &&
    latestHandoff.reason?.code === handoffReason?.code
      ? latestHandoff
      : null;
  const assignment = assignmentLabel(assigneeMemberId, operatorId);
  // [이름, 값, 한 줄 전체를 쓰는지]
  const fields: [string, ReactNode, boolean?][] = [
    ['상태', conversation.status.name],
    ['분류', conversation.category?.name ?? '기록 없음'],
    ['긴급도', conversation.urgency?.name ?? '기록 없음'],
    ['담당자', assignment],
    ['고객 구분', conversation.customerType.name],
    ['상담 언어', conversation.locale.name],
  ];
  if (assigneeMemberId) fields.push(['담당 운영자 ID', assigneeMemberId]);
  if (handoffReason && handoffRequestedAt) {
    fields.push(
      ['이관 사유', reasonLabel(handoffReason, currentRequest?.reasonDetail)],
      ['이관 요청 주체', currentRequest?.actorType.name ?? '기록 없음'],
      [
        '이관 요청 시각',
        <time key="handoffRequestedAt" dateTime={handoffRequestedAt}>
          {formatDateTime(handoffRequestedAt)}
        </time>,
      ],
    );
    // 본문은 대화 이력과 같은 CS_READ 범위다. 짧게 줄여 보이고 전체는 대화 이력에 있다
    if (inquiry.kind === 'shown') {
      fields.push(['고객 마지막 문의', <q key="inquiry">{inquiry.text}</q>, true]);
    } else if (inquiry.kind === 'elsewhere') {
      fields.push(['고객 마지막 문의', '아래 대화 이력에서 확인해 주세요.', true]);
    }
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
          {fields.map(([label, value, wide]) => (
            <div key={label} className={wide ? 'col-span-2 sm:col-span-3' : undefined}>
              <dt className="text-muted-fg">{label}</dt>
              <dd className="mt-1 font-medium wrap-anywhere">{value}</dd>
            </div>
          ))}
        </dl>
        {conversation.status.code === 'HUMAN_ACTIVE' && (
          <p className="mt-4 text-sm text-muted-fg">
            상담원이 응대 중이며 AI 자동 답변은 중지되었습니다.
          </p>
        )}
      </section>
      {previousConversation && (
        <PreviousConversation
          previous={previousConversation}
          href={siblingConversationHref(previousConversation.id, inboxHref)}
        />
      )}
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
                    {event.reason && ` · ${reasonLabel(event.reason, event.reasonDetail)}`}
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

/** 같은 고객의 바로 앞 상담 요약. 메시지 본문은 응답에 없고 회원 아이디는 보이지 않는다 */
function PreviousConversation({ previous, href }: { previous: ConversationSummary; href: string }) {
  const { handoffReason, handoffRequestedAt } = previous;
  const fields: [string, ReactNode][] = [['상태', previous.status.name]];
  if (previous.category) fields.push(['분류', previous.category.name]);
  if (previous.urgency) fields.push(['긴급도', previous.urgency.name]);
  if (handoffReason) fields.push(['이관 사유', handoffReason.name]);
  if (handoffRequestedAt) {
    fields.push([
      '이관 요청 시각',
      <time key="handoffRequestedAt" dateTime={handoffRequestedAt}>
        {formatDateTime(handoffRequestedAt)}
      </time>,
    ]);
  }
  fields.push(['메시지 수', `${previous.messageCount.toLocaleString('ko-KR')}건`]);

  return (
    <section
      aria-labelledby="conversation-previous"
      className="rounded-md border border-border p-4"
    >
      <h2 id="conversation-previous" className="font-semibold">
        같은 고객의 직전 상담
      </h2>
      <dl className="mt-3 grid grid-cols-2 gap-4 text-sm sm:grid-cols-3">
        {fields.map(([label, value]) => (
          <div key={label}>
            <dt className="text-muted-fg">{label}</dt>
            <dd className="mt-1 font-medium">{value}</dd>
          </div>
        ))}
      </dl>
      <Link href={href} className="mt-4 inline-block text-sm underline underline-offset-4">
        직전 상담 #{previous.id} 열기
      </Link>
    </section>
  );
}
