'use client';

import { ApiError, createIdempotencyKey } from '@cf/api-client';
import { useRouter } from 'next/navigation';
import {
  useCallback,
  useEffect,
  useEffectEvent,
  useId,
  useRef,
  useState,
  useTransition,
  type FormEvent,
} from 'react';
import { useSupportMode } from '@/components/auth/SessionProvider';
import { Link } from '@/components/i18n/Link';
import { useDictionary, useLocale, useLocalePrefix } from '@/components/i18n/LocaleProvider';
import { announceToOtherTabs, watchSessionChanges } from '@/lib/auth/session-change';
import { stripLocalePrefix } from '@/lib/i18n/routing';
import { DEFAULT_COOLDOWN_SEC } from '@/lib/retry-cooldown';
import {
  changeSupportHandoff,
  clearSupportGuestSession,
  ensureSupportGuestSession,
  getSupportConversation,
  getSupportMessages,
  mergeSupportMessages,
  openSupportConversation,
  resolveSupportConversation,
  sendSupportMessage,
  supportHoursNotice,
  withSupportRequest,
  type SupportConversation,
  type SupportMessage,
} from '@/lib/support';
import {
  isSupportAccessError,
  startSupportRealtime,
  type SupportConnectionState,
  type SupportResumeState,
} from '@/lib/support-realtime';
import { useRetryCooldown } from '@/lib/use-retry-cooldown';
import { SUPPORT_OPEN_EVENT } from './SupportEntry';
import { SupportExchangeGuide } from './SupportExchangeGuide';
import { SupportMessages, SupportStatus } from './SupportMessages';

type Thread = {
  conversation: SupportConversation;
  messages: SupportMessage[];
  cursor: number;
};

type SendAttempt = { id: string; content: string; key: string };
type ErrorLabel =
  | 'signInAgain'
  | 'guestEnded'
  | 'guestUnavailable'
  | 'agentSignIn'
  | 'noAccess'
  | 'tryAgain'
  | 'rateLimited'
  | 'statusUnavailable';
type StatusAction = 'requestingAgent' | 'cancellingAgent' | 'resolving';
type BusyAction =
  'loading' | 'sending' | 'clearing' | { label: StatusAction; previous: SupportConversation };

const draftTopics = ['size', 'exchange', 'order'] as const;
/** 주문은 로그인해야 볼 수 있어 비회원에게 권하지 않는다 */
const guestDraftTopics = ['size', 'exchange'] as const;
const statusReadTimeout = 15_000;

const actionClass = 'min-h-11 px-2 text-sm underline underline-offset-4 disabled:opacity-50';
const primaryClass = 'min-h-11 bg-primary px-4 py-2 text-sm text-primary-fg disabled:opacity-50';

export function SupportWidget({
  realtime = false,
  customerCareHref,
}: {
  realtime?: boolean;
  /**
   * 고객센터(고객 안내 검색) 경로. 레이아웃이 연락처가 있어 열 수 있을 때만 넘긴다 — 없으면 그 화면은 404 라 링크를 두지 않는다.
   * 서버 모듈(`lib/customer-care`)을 클라이언트로 끌어오지 않으려고 경로를 값으로 받는다
   */
  customerCareHref?: string;
}) {
  const mode = useSupportMode();
  const { refresh } = useRouter();
  const [refreshing, startRefresh] = useTransition();
  const [session, setSession] = useState({ version: 0, changing: false });
  const refreshSession = useCallback(() => {
    // 이전 탭의 쿠키 스냅샷을 다시 읽을 때까지 상담을 다시 열지 않는다.
    startRefresh(() => refresh());
    setSession(({ version }) => ({ version: version + 1, changing: false }));
  }, [refresh, startRefresh]);
  useEffect(() => {
    let release: ReturnType<typeof setTimeout> | undefined;
    const stop = watchSessionChanges((change) => {
      clearTimeout(release);
      if (change === 'changed') {
        refreshSession();
      } else {
        setSession(({ version }) => ({ version: version + 1, changing: true }));
        // 전환 탭이 닫혀 완료 알림이 사라져도 서버의 현재 세션을 확인한다.
        release = setTimeout(refreshSession, 30_000);
      }
    });
    return () => {
      clearTimeout(release);
      stop();
    };
  }, [refreshSession]);
  // 로그인 · 로그아웃하면 key 가 바뀌어 앞 세션의 이력 · 초안 · 소켓을 통째로 버린다.
  return mode && !session.changing && !refreshing ? (
    <SupportDialog
      key={`${mode}-${session.version}`}
      guest={mode === 'guest'}
      onSessionChanged={refreshSession}
      realtime={realtime}
      customerCareHref={customerCareHref}
    />
  ) : null;
}

function SupportDialog({
  guest,
  onSessionChanged,
  realtime,
  customerCareHref,
}: {
  guest: boolean;
  /** 화면이 아는 로그인 상태가 실제 쿠키와 다를 때 — 세션을 다시 읽고 이 위젯은 버려진다 */
  onSessionChanged: () => void;
  realtime: boolean;
  customerCareHref: string | undefined;
}) {
  const locale = useLocale();
  const labels = useDictionary().support;
  const dialogId = useId();
  const dialog = useRef<HTMLDialogElement>(null);
  const closeButton = useRef<HTMLButtonElement>(null);
  const resumeRetry = useRef<HTMLButtonElement>(null);
  const threadActions = useRef<HTMLDivElement>(null);
  const handoffAction = useRef<HTMLButtonElement>(null);
  const resolveAction = useRef<HTMLButtonElement>(null);
  const refreshAction = useRef<HTMLButtonElement>(null);
  const composer = useRef<HTMLDivElement>(null);
  const messageScroll = useRef<HTMLDivElement>(null);
  const messageInput = useRef<HTMLTextAreaElement>(null);
  const operation = useRef<AbortController | null>(null);
  const live = useRef<ReturnType<typeof startSupportRealtime> | null>(null);
  const threadRef = useRef<Thread | null>(null);
  const statusRevision = useRef(0);
  const readNotBefore = useRef(0);
  const cooldown = useRetryCooldown();
  const attempt = useRef<SendAttempt | null>(null);
  const draftConversationId = useRef<string | null>(null);
  const [thread, setThread] = useState<Thread | null>(null);
  const [resume, setResume] = useState<SupportResumeState | null>(null);
  const [connection, setConnection] = useState<SupportConnectionState>('connecting');
  const [draft, setDraft] = useState('');
  const [showDeliveryGuide, setShowDeliveryGuide] = useState(false);
  const [showExchangeGuide, setShowExchangeGuide] = useState(false);
  const [showClear, setShowClear] = useState(false);
  const [receipt, setReceipt] = useState(false);
  const [faqNotice, setFaqNotice] = useState<string | null>(null);
  /** 탭을 벗어나 응답을 확인하지 못한 전송. 자동으로 다시 보내지 않고 고객에게 알린다 */
  const [interruptedSend, setInterruptedSend] = useState<SendAttempt | null>(null);
  /** 서버가 마지막 답변이 아니라고 거절한 답변. 해결 확인을 다시 권하지 않는다 */
  const [staleAnswerId, setStaleAnswerId] = useState<string | null>(null);
  const [latestReply, setLatestReply] = useState<Pick<SupportMessage, 'seq' | 'authorType'> | null>(
    null,
  );
  const [busyAction, setBusyAction] = useState<BusyAction | null>(null);
  const [readRetryAt, setReadRetryAt] = useState(0);
  const [statusRecovery, setStatusRecovery] = useState<
    'checkingHandoff' | 'checkingResolution' | 'unavailable' | null
  >(null);
  const [error, setError] = useState<ErrorLabel | null>(null);

  useEffect(() => () => operation.current?.abort(), []);
  useEffect(() => {
    if (!readRetryAt) return;
    const timer = setTimeout(
      () => {
        setReadRetryAt((current) => (current <= Date.now() ? 0 : current));
      },
      Math.max(0, readRetryAt - Date.now()),
    );
    return () => clearTimeout(timer);
  }, [readRetryAt]);

  const visibleThread = resume === null || resume === 'restored' ? thread : null;
  const messageCount = visibleThread?.messages.length ?? 0;
  const visibleId = visibleThread?.conversation.id;
  useEffect(() => {
    const scroll = messageScroll.current;
    if (messageCount > 0 && scroll) scroll.scrollTop = scroll.scrollHeight;
  }, [messageCount, visibleId]);

  function updateThread(next: Thread | null) {
    const previous = threadRef.current?.conversation;
    const conversation = next?.conversation;
    if (!conversation || previous?.id !== conversation.id) {
      preserveDialogFocus(threadActions.current);
      setLatestReply(null);
      setReceipt(false);
      setFaqNotice(null);
      setInterruptedSend(null);
      setShowDeliveryGuide(false);
      setShowExchangeGuide(false);
      setShowClear(false);
      setStatusRecovery(null);
    } else if (previous.status !== conversation.status) {
      setFaqNotice(null);
      preserveDialogFocus(handoffAction.current);
      if (!canSend(conversation.status)) preserveDialogFocus(composer.current);
      // 응답을 잃은 요청이 서버에서 끝났다면 재시도 안내는 더 이상 맞지 않는다.
      if (isEnded(conversation.status)) {
        setError((current) => (current === 'tryAgain' ? null : current));
      }
    }
    if (!resolvableAnswerId(next)) preserveDialogFocus(resolveAction.current);
    if (conversation && isEnded(conversation.status)) {
      setDraft('');
      attempt.current = null;
      setInterruptedSend(null);
      setShowDeliveryGuide(false);
      setShowExchangeGuide(false);
    }
    threadRef.current = next;
    setThread(next);
  }

  function abortOperation() {
    operation.current?.abort();
    operation.current = null;
    setBusyAction(null);
  }

  function preserveDialogFocus(removed: HTMLElement | null) {
    if (removed?.contains(document.activeElement)) closeButton.current?.focus();
  }

  function showAccessError(error: ApiError) {
    if (dialog.current?.open) closeButton.current?.focus();
    live.current?.stop();
    abortOperation();
    updateThread(null);
    setDraft('');
    attempt.current = null;
    draftConversationId.current = null;
    setResume(null);
    setError(accessErrorLabel(error, guest));
  }

  async function syncThread(
    id: string,
    signal: AbortSignal,
    verifyAccess = statusRecovery !== null,
  ) {
    const current = threadRef.current;
    if (current?.conversation.id !== id) return;
    const wait = readNotBefore.current - Date.now();
    if (wait > 0) throw new ApiError('rateLimited', 429, null, null, [], Math.ceil(wait / 1000));
    const revision = statusRevision.current;

    async function read<T>(request: Promise<T>) {
      try {
        return await request;
      } catch (cause) {
        if (!signal.aborted && cause instanceof ApiError && cause.kind === 'rateLimited') {
          preserveDialogFocus(refreshAction.current);
          const seconds = Math.max(cause.retryAfterSec ?? DEFAULT_COOLDOWN_SEC, 1);
          const delay = Math.min(seconds * 1000, 2_147_483_647);
          readNotBefore.current = Math.max(readNotBefore.current, Date.now() + delay);
          setReadRetryAt(readNotBefore.current);
        }
        throw cause;
      }
    }

    const [conversation, history] = await withSupportRequest(
      signal,
      async (batchSignal) => {
        if (guest) {
          // 같은 비회원의 동시 요청은 서버에서 충돌(409)하므로 하나씩 읽는다.
          const detail = await read(getSupportConversation(id, batchSignal));
          const messages = await read(getSupportMessages(id, current.cursor, batchSignal));
          return [detail, messages] as const;
        }
        const detail = read(getSupportConversation(id, batchSignal));
        const messages = read(getSupportMessages(id, current.cursor, batchSignal));
        if (!verifyAccess) return Promise.all([detail, messages]);
        const [detailResult, messagesResult] = await Promise.all([
          captureReadFailure(detail),
          captureReadFailure(messages),
        ]);
        if (!detailResult.ok) throw detailResult.error;
        if (!messagesResult.ok) throw messagesResult.error;
        return [detailResult.value, messagesResult.value] as const;
      },
      statusReadTimeout,
    );
    signal.throwIfAborted();
    const latest = threadRef.current;
    if (latest?.conversation.id !== id) return;
    const latestStatus = latest.conversation.status;
    const statusIsCurrent = revision === statusRevision.current;
    const nextStatus = conversation.status;
    const wouldRegress =
      latestStatus === 'CLOSED' ||
      (latestStatus === 'RESOLVED' && !isEnded(nextStatus)) ||
      (latestStatus === 'HUMAN_ACTIVE' &&
        (nextStatus === 'AI_ACTIVE' || nextStatus === 'WAITING_AGENT'));
    if (statusIsCurrent) setStatusRecovery(null);
    const newReply = history.messages.findLast(
      (message) =>
        message.seq > latest.cursor &&
        (message.authorType === 'AGENT' || message.authorType === 'AI'),
    );
    if (newReply) setLatestReply({ seq: newReply.seq, authorType: newReply.authorType });
    updateThread({
      conversation: statusIsCurrent && !wouldRegress ? conversation : latest.conversation,
      messages: mergeSupportMessages(latest.messages, history.messages),
      cursor: Math.max(latest.cursor, history.cursor),
    });
  }

  const onAccessLost = useEffectEvent(showAccessError);
  const syncLive = useEffectEvent(syncThread);
  const onResume = useEffectEvent((next: SupportResumeState) => {
    if (next === 'paused') {
      preserveDialogFocus(threadActions.current);
      if (busyAction === 'sending') setInterruptedSend(attempt.current);
      abortOperation();
      setLatestReply(null);
      setShowExchangeGuide(false);
    }
    if (next !== 'failed') preserveDialogFocus(resumeRetry.current);
    setResume(next);
  });
  const id = thread?.conversation.id;
  useEffect(() => {
    if (!realtime || !id) return;
    const controller = startSupportRealtime({
      conversationId: id,
      cursor: () => threadRef.current?.cursor ?? 0,
      sync: (signal) => syncLive(id, signal),
      onAccessLost: (error) => onAccessLost(error),
      onResume: (next) => onResume(next),
      onConnection: setConnection,
    });
    live.current = controller;
    return () => {
      controller.stop();
      live.current = null;
    };
  }, [id, realtime]);

  async function run(
    work: (signal: AbortSignal) => Promise<void>,
    { readOnly = false, action = 'loading' }: { readOnly?: boolean; action?: BusyAction } = {},
  ) {
    if (operation.current) return;
    const controller = new AbortController();
    operation.current = controller;
    setBusyAction(action);
    setError(null);
    try {
      await work(controller.signal);
    } catch (cause) {
      if (controller.signal.aborted) return;
      if (isSupportAccessError(cause)) {
        showAccessError(cause);
      } else if (cause instanceof ApiError && cause.code === 'SUPPORT_022') {
        // 비회원 상담원 연결이 꺼져 있다. 다시 눌러도 같으므로 재시도 대신 로그인을 안내한다.
        setError('agentSignIn');
      } else {
        const limited = readOnly
          ? cause instanceof ApiError && cause.kind === 'rateLimited'
          : cooldown.startFrom(cause);
        // 쓰기 응답을 잃는 동안 실시간 조회가 종료를 먼저 확인했을 수 있다.
        const latest = threadRef.current;
        const ended =
          action !== 'loading' &&
          action !== 'clearing' &&
          latest &&
          isEnded(latest.conversation.status);
        setError(limited ? 'rateLimited' : ended ? null : 'tryAgain');
        // 비회원은 요청 전에 실시간 연결을 끊었을 수 있다. 남은 대화는 새로고침으로 확인한다.
        if (guest && latest && !live.current) setConnection('fallback');
      }
    } finally {
      if (operation.current === controller) {
        operation.current = null;
        if (!controller.signal.aborted) setBusyAction(null);
        controller.abort();
      }
    }
  }

  /** 실시간 연결의 티켓 요청 · 조회 · 폴링을 모두 끊는다 */
  function disconnect() {
    live.current?.stop();
    live.current = null;
  }

  async function ensureGuestSession(signal: AbortSignal) {
    try {
      await ensureSupportGuestSession(signal);
    } catch (cause) {
      if (!signal.aborted && cause instanceof ApiError && cause.kind === 'forbidden') {
        // 다른 탭에서 로그인했다. 권한 오류를 보이지 않고 화면을 다시 읽어 회원 상담으로 바꾼다.
        abortOperation();
        onSessionChanged();
      }
      throw cause;
    }
  }

  async function openConversation(signal: AbortSignal) {
    if (!guest) return openSupportConversation(locale, signal);
    // 앞 자격으로 보낸 요청의 늦은 401 은 새로 받은 자격 쿠키까지 지운다. 발급 전에 모두 끊는다.
    disconnect();
    await ensureGuestSession(signal);
    try {
      return await openSupportConversation(locale, signal);
    } catch (cause) {
      if (!(cause instanceof ApiError) || cause.kind !== 'unauthorized') throw cause;
      // 만료된 자격은 BFF 가 지웠다. 한 번만 다시 발급하고, 또 거절되면 고객이 다시 시도한다.
      await ensureGuestSession(signal);
      return openSupportConversation(locale, signal);
    }
  }

  function open(previousId?: string) {
    if (cooldown.coolingDown) {
      setError('rateLimited');
      return;
    }
    void run(async (signal) => {
      const conversation = await openConversation(signal);
      if (conversation.id === previousId) throw new ApiError('invalidResponse', null, null, null);
      const history = await getSupportMessages(conversation.id, 0, signal);
      signal.throwIfAborted();
      if (previousId) {
        live.current?.stop();
        setResume(null);
        setConnection('connecting');
      }
      if (attempt.current && attempt.current.id !== conversation.id) attempt.current = null;
      // 이력 조회가 끝나기 전에는 작성창을 숨기고, 다른 상담이 열리면 초안을 비운다.
      if (draftConversationId.current !== conversation.id) setDraft('');
      draftConversationId.current = conversation.id;
      updateThread({
        conversation,
        messages: mergeSupportMessages([], history.messages),
        cursor: history.cursor,
      });
    });
  }

  function show() {
    const node = dialog.current;
    if (!node || node.open) return;
    // 닫기 이벤트가 아직 도착하지 않아도 이전 조회와 실시간 연결을 종료한다.
    live.current?.stop();
    abortOperation();
    node.showModal();
    // 보관된 상세를 먼저 그리지 않고 현재 세션으로 소유 검사를 다시 거친다.
    updateThread(null);
    setResume(null);
    setConnection('connecting');
    open();
  }

  const openFromCustomerCare = useEffectEvent((event: Event) => {
    if (!dialog.current) return;
    event.preventDefault();
    show();
  });
  useEffect(() => {
    const open = (event: Event) => openFromCustomerCare(event);
    window.addEventListener(SUPPORT_OPEN_EVENT, open);
    return () => window.removeEventListener(SUPPORT_OPEN_EVENT, open);
  }, []);

  function onClose() {
    if (dialog.current?.open) return;
    live.current?.stop();
    abortOperation();
    updateThread(null);
    setResume(null);
    setError(null);
  }

  /** 이 브라우저의 비회원 자격과 화면을 비운다. 접수된 서버 기록은 그대로다 */
  function clearGuestConversation() {
    void run(
      async (signal) => {
        disconnect();
        await clearSupportGuestSession(signal);
        signal.throwIfAborted();
        updateThread(null);
        setDraft('');
        attempt.current = null;
        draftConversationId.current = null;
        dialog.current?.close();
        // 같은 대화를 연 다른 탭도 화면을 비운다.
        announceToOtherTabs();
      },
      { action: 'clearing' },
    );
  }

  function refresh() {
    if (!id || readNotBefore.current > Date.now()) return;
    if (live.current) {
      live.current.sync();
      return;
    }
    preserveDialogFocus(refreshAction.current);
    void run((signal) => syncThread(id, signal), { readOnly: true });
  }

  function send(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const content = draft.trim();
    if (!visibleThread || !content || writesDisabled || !canSend(visibleThread.conversation.status))
      return;
    void run(
      async (signal) => {
        const id = visibleThread.conversation.id;
        const previous = attempt.current;
        const current =
          previous?.id === id && previous.content === content
            ? previous
            : { id, content, key: createIdempotencyKey() };
        attempt.current = current;
        setReceipt(false);
        setFaqNotice(null);
        setInterruptedSend(null);
        const message = await sendSupportMessage(id, content, current.key, signal);
        signal.throwIfAborted();
        // 송신 순번 사이에 들어온 상담원 답변을 건너뛰지 않도록 조회 커서는 그대로 유지한다.
        const latest = threadRef.current;
        if (latest?.conversation.id !== id) return;
        const received: SupportMessage[] = [message];
        if (message.faqAnswer) {
          const { id: answerId, seq, content: answer } = message.faqAnswer;
          received.push({ id: answerId, seq, authorType: 'AI', content: answer });
          setLatestReply({ seq, authorType: 'AI' });
        }
        updateThread({ ...latest, messages: mergeSupportMessages(latest.messages, received) });
        setDraft('');
        attempt.current = null;
        setReceipt(true);
        if (message.faqNotice && latest.conversation.status === 'AI_ACTIVE') {
          setFaqNotice(message.faqNotice);
        }
        setBusyAction('loading');

        // 분류와 자동 이관은 서버에서 확정된다. 저장 응답에는 대화 상태가 없다.
        statusRevision.current += 1;
        if (live.current) {
          live.current.sync();
          return;
        }
        if (readNotBefore.current > Date.now()) {
          setError('statusUnavailable');
          return;
        }
        try {
          await syncThread(id, signal);
        } catch (cause) {
          signal.throwIfAborted();
          if (isSupportAccessError(cause)) throw cause;
          setError('statusUnavailable');
        }
      },
      { action: 'sending' },
    );
  }

  /** 상담 상태를 바꾸는 쓰기 — 이관 요청 · 취소 · 해결 확인 */
  function changeStatus(
    label: StatusAction,
    trigger: HTMLElement | null,
    request: (id: string, signal: AbortSignal) => Promise<SupportConversation>,
  ) {
    const previous = visibleThread?.conversation;
    if (!previous || writesDisabled) return;
    const id = previous.id;
    preserveDialogFocus(trigger);
    void run(
      async (signal) => {
        // 쓰기보다 먼저 시작한 읽기는 상태 변경의 결과로 간주할 수 없다.
        statusRevision.current += 1;
        let conversation;
        try {
          conversation = await request(id, signal);
        } catch (cause) {
          signal.throwIfAborted();
          if (!isStaleConversation(cause)) throw cause;
          // 이미 상태가 바뀐 상담은 같은 요청을 반복하지 않고 현재 상태와 이력을 읽는다.
          statusRevision.current += 1;
          setStatusRecovery(label === 'resolving' ? 'checkingResolution' : 'checkingHandoff');
          try {
            await syncThread(id, signal, true);
          } catch (readError) {
            signal.throwIfAborted();
            if (isSupportAccessError(readError)) throw readError;
            setStatusRecovery((current) => current && 'unavailable');
          }
          return;
        }
        signal.throwIfAborted();
        const latest = threadRef.current;
        if (latest?.conversation.id !== conversation.id) return;
        // POST 응답을 기다리는 동안 REST로 확인한 상태가 있으면 그 관측을 보존한다.
        if (latest.conversation === previous) {
          statusRevision.current += 1;
          updateThread({ ...latest, conversation });
        }
        live.current?.sync();
      },
      { action: { label, previous } },
    );
  }

  function handoff(cancel: boolean) {
    changeStatus(
      cancel ? 'cancellingAgent' : 'requestingAgent',
      handoffAction.current,
      (id, signal) => changeSupportHandoff(id, cancel, signal),
    );
  }

  function resolve(answerId: string) {
    changeStatus('resolving', resolveAction.current, async (id, signal) => {
      try {
        return await resolveSupportConversation(id, answerId, signal);
      } catch (cause) {
        if (cause instanceof ApiError && cause.code === 'SUPPORT_025') setStaleAnswerId(answerId);
        throw cause;
      }
    });
  }

  const connectionLabels = {
    connecting: labels.reconnecting,
    polling: labels.realtimePolling,
    fallback: labels.realtimeUnavailable,
  };
  const status = visibleThread?.conversation.status;
  const showDeliveryInquiry = showDeliveryGuide && status === 'AI_ACTIVE';
  const busy = busyAction !== null;
  const writesDisabled = busy || cooldown.coolingDown || statusRecovery !== null;
  const readCoolingDown = readRetryAt !== 0;
  const recoveryNotice = readCoolingDown ? 'statusRateLimited' : 'statusUnavailable';
  const alert = statusRecovery === 'unavailable' ? (visibleThread ? recoveryNotice : null) : error;
  const statusChange = typeof busyAction === 'object' ? busyAction : null;
  const actionNotice =
    visibleThread && statusRecovery !== null && statusRecovery !== 'unavailable'
      ? labels[statusRecovery]
      : statusRecovery === null &&
          statusChange &&
          statusChange.previous === visibleThread?.conversation
        ? labels[statusChange.label]
        : undefined;
  const progress =
    busyAction === 'sending' && status === 'AI_ACTIVE' ? 'sendingForAnswer' : busyAction;
  const answerId = resolvableAnswerId(visibleThread);
  const answerIsStale = answerId !== undefined && answerId === staleAnswerId;
  const showNotResolved = answerIsStale && statusRecovery === null;
  // 내용을 바꾸면 새 메시지로 전송되므로 같은 내용이 남아 있을 때만 안내한다.
  const showInterruptedSend =
    visibleThread && interruptedSend !== null && interruptedSend.content === draft.trim();
  return (
    <>
      <button
        type="button"
        className={`fixed right-4 bottom-[calc(6rem+env(safe-area-inset-bottom))] z-20 lg:right-6 lg:bottom-6 ${primaryClass}`}
        aria-controls={dialogId}
        aria-haspopup="dialog"
        onClick={show}
      >
        {labels.title}
      </button>
      <dialog
        ref={dialog}
        id={dialogId}
        onClose={onClose}
        aria-labelledby={`${dialogId}-title`}
        className="m-auto max-h-[calc(100dvh-2rem)] w-[min(28rem,calc(100%-2rem))] border border-border bg-bg text-fg backdrop:bg-fg/40"
      >
        <div className="flex max-h-[calc(100dvh-2rem)] flex-col">
          <header className="flex items-center justify-between gap-2 border-b border-border px-4 py-1">
            <h2 id={`${dialogId}-title`} className="font-medium">
              {labels.title}
            </h2>
            <button
              ref={closeButton}
              type="button"
              className={actionClass}
              onClick={() => dialog.current?.close()}
            >
              {labels.close}
            </button>
          </header>
          <SupportStatus
            status={statusRecovery === 'unavailable' ? undefined : status}
            labels={labels}
            notice={actionNotice}
            hoursNotice={supportHoursNotice(
              visibleThread?.conversation.handoffNotice,
              labels.hours,
              locale,
            )}
          />
          <p role="status" className="sr-only">
            {visibleThread && latestReply !== null && (
              <span key={latestReply.seq}>
                {latestReply.authorType === 'AI' ? labels.newAiReply : labels.newAgentReply}
              </span>
            )}
          </p>
          <p role="status" className={resume ? 'px-4 py-2 text-sm text-muted-fg' : 'sr-only'}>
            {resume && labels.resume[resume]}
          </p>
          {realtime && visibleThread && connection !== 'live' && (
            <p role="status" className="px-4 py-2 text-sm text-muted-fg">
              {connectionLabels[connection]}
            </p>
          )}
          {resume === 'failed' && (
            <button
              ref={resumeRetry}
              type="button"
              className={actionClass}
              onClick={() => live.current?.retryResume()}
            >
              {labels.retry}
            </button>
          )}
          <div ref={messageScroll} className="min-h-0 overflow-y-auto">
            {visibleThread && <SupportMessages messages={visibleThread.messages} labels={labels} />}
            <p role="status" className={receipt && visibleThread ? 'px-4 py-2 text-sm' : 'sr-only'}>
              {receipt && visibleThread ? labels.messageReceived : null}
            </p>
            <p
              role="status"
              className={faqNotice && visibleThread ? 'px-4 py-2 text-sm' : 'sr-only'}
            >
              {visibleThread && faqNotice}
            </p>
            <p role="status" className={showInterruptedSend ? 'px-4 py-2 text-sm' : 'sr-only'}>
              {showInterruptedSend && labels.sendInterrupted}
            </p>
            {typeof progress === 'string' && (
              <p role="status" className="px-4 py-3 text-sm text-muted-fg">
                {labels[progress]}
              </p>
            )}
            {alert && (
              <p role="alert" className="px-4 py-3 text-sm">
                {labels[alert]}
              </p>
            )}
            {error === 'signInAgain' && (
              <Link className="mx-4 mb-4 inline-block underline" href="/login">
                {labels.signIn}
              </Link>
            )}
            {error === 'guestUnavailable' && (
              <GuestSignIn
                className="mx-4 mb-4 inline-block underline"
                onNavigate={() => dialog.current?.close()}
              />
            )}
            {!busy && !thread && canReopen(error) && (
              <button
                type="button"
                className={`mx-4 mb-4 ${actionClass}`}
                disabled={writesDisabled}
                onClick={(event) => {
                  preserveDialogFocus(event.currentTarget);
                  open();
                }}
              >
                {labels.retry}
              </button>
            )}
          </div>
          {visibleThread && (
            <div ref={threadActions} className="border-t border-border px-4 py-3">
              <div className="flex flex-wrap items-center gap-x-2">
                <button
                  type="button"
                  ref={refreshAction}
                  className={actionClass}
                  disabled={busy || readCoolingDown}
                  onClick={refresh}
                >
                  {labels.refresh}
                </button>
                <p role="status" className={showNotResolved ? 'px-2 text-sm' : 'sr-only'}>
                  {showNotResolved && labels.notResolved}
                </p>
                {answerId && !answerIsStale && (
                  <button
                    type="button"
                    ref={resolveAction}
                    className={actionClass}
                    disabled={writesDisabled}
                    onClick={() => resolve(answerId)}
                  >
                    {labels.resolve}
                  </button>
                )}
                {status === 'AI_ACTIVE' && !guest && (
                  <button
                    type="button"
                    ref={handoffAction}
                    className={actionClass}
                    disabled={writesDisabled}
                    onClick={() => handoff(false)}
                  >
                    {labels.requestAgent}
                  </button>
                )}
                {status === 'WAITING_AGENT' && (
                  <button
                    type="button"
                    ref={handoffAction}
                    className={actionClass}
                    disabled={writesDisabled}
                    onClick={() => handoff(true)}
                  >
                    {labels.cancelRequest}
                  </button>
                )}
                {status && isEnded(status) && (
                  <button
                    type="button"
                    className={actionClass}
                    disabled={writesDisabled}
                    onClick={(event) => {
                      preserveDialogFocus(event.currentTarget);
                      open(visibleThread.conversation.id);
                    }}
                  >
                    {labels.startNew}
                  </button>
                )}
                {guest && (
                  <button
                    type="button"
                    className={actionClass}
                    disabled={busy}
                    aria-expanded={showClear}
                    aria-controls={`${dialogId}-clear`}
                    onClick={() => setShowClear((open) => !open)}
                  >
                    {labels.clearGuest}
                  </button>
                )}
              </div>
              {guest && (
                <div id={`${dialogId}-clear`} hidden={!showClear} className="text-sm">
                  <p>{labels.clearGuestNotice}</p>
                  <button
                    type="button"
                    className={actionClass}
                    disabled={busy}
                    onClick={(event) => {
                      preserveDialogFocus(event.currentTarget);
                      clearGuestConversation();
                    }}
                  >
                    {labels.clearGuestConfirm}
                  </button>
                </div>
              )}
              {status && canSend(status) && (
                <div ref={composer}>
                  <div
                    role="group"
                    aria-label={labels.quickTopics}
                    className="flex flex-wrap gap-x-2"
                  >
                    {!guest && (
                      <button
                        type="button"
                        className={actionClass}
                        aria-expanded={showDeliveryGuide}
                        aria-controls={`${dialogId}-delivery`}
                        onClick={() => setShowDeliveryGuide((open) => !open)}
                      >
                        {labels.delivery}
                      </button>
                    )}
                    {(guest ? guestDraftTopics : draftTopics).map((topic) => (
                      <button
                        type="button"
                        key={topic}
                        className={actionClass}
                        disabled={busy || Boolean(draft.trim())}
                        onClick={() => {
                          setDraft(labels[topic].draft);
                          messageInput.current?.focus();
                        }}
                      >
                        {labels[topic].label}
                      </button>
                    ))}
                    <button
                      type="button"
                      className={actionClass}
                      aria-expanded={showExchangeGuide}
                      aria-controls={`${dialogId}-exchange`}
                      onClick={() => setShowExchangeGuide((open) => !open)}
                    >
                      {labels.exchangeGuide}
                    </button>
                    {!guest && (
                      <Link
                        href="/mypage/orders"
                        prefetch={false}
                        target="_blank"
                        rel="noopener noreferrer"
                        className={`inline-flex items-center ${actionClass}`}
                      >
                        {labels.viewOrders} ({labels.viewOrdersNewTab})
                      </Link>
                    )}
                    {customerCareHref && (
                      <Link
                        href={customerCareHref}
                        prefetch={false}
                        target="_blank"
                        rel="noopener noreferrer"
                        className={`inline-flex items-center ${actionClass}`}
                      >
                        {labels.searchGuides} ({labels.viewOrdersNewTab})
                      </Link>
                    )}
                  </div>
                  {!guest && (
                    <div
                      id={`${dialogId}-delivery`}
                      hidden={!showDeliveryGuide}
                      className="text-sm"
                    >
                      {showDeliveryGuide && (
                        <>
                          <p>{labels.deliveryGuide}</p>
                          {showDeliveryInquiry && (
                            <p id={`${dialogId}-delivery-inquiry`}>{labels.deliveryInquiry}</p>
                          )}
                        </>
                      )}
                    </div>
                  )}
                  <div id={`${dialogId}-exchange`} hidden={!showExchangeGuide} className="text-sm">
                    {showExchangeGuide && <SupportExchangeGuide key={locale} locale={locale} />}
                  </div>
                  {guest && (
                    <div className="mt-2 text-sm text-muted-fg">
                      <p>
                        {labels.guestSignIn}{' '}
                        <GuestSignIn
                          className="whitespace-nowrap underline underline-offset-4"
                          onNavigate={() => dialog.current?.close()}
                        />
                      </p>
                      <p id={`${dialogId}-privacy`} className="mt-1">
                        {labels.guestPrivacy}
                      </p>
                    </div>
                  )}
                  <form onSubmit={send} className="mt-2 flex items-end gap-2">
                    <label className="min-w-0 flex-1 text-sm">
                      {labels.message}
                      <textarea
                        ref={messageInput}
                        aria-describedby={
                          guest
                            ? `${dialogId}-privacy`
                            : showDeliveryInquiry
                              ? `${dialogId}-delivery-inquiry`
                              : undefined
                        }
                        className="mt-1 block w-full resize-none border border-border bg-bg p-2 text-base"
                        maxLength={2000}
                        rows={2}
                        value={draft}
                        onChange={(event) => setDraft(event.target.value)}
                        disabled={busy}
                      />
                    </label>
                    <button
                      type="submit"
                      className={primaryClass}
                      disabled={writesDisabled || !draft.trim()}
                    >
                      {labels.send}
                    </button>
                  </form>
                </div>
              )}
            </div>
          )}
        </div>
      </dialog>
    </>
  );
}

/** 로그인하고 지금 화면으로 돌아오는 링크. 창을 연 뒤에만 그려지므로 브라우저 주소를 바로 읽는다 */
function GuestSignIn({ className, onNavigate }: { className: string; onNavigate: () => void }) {
  const { signIn } = useDictionary().support;
  const returnPath = stripLocalePrefix(window.location.pathname, useLocalePrefix());
  return (
    <Link
      href={`/login?next=${encodeURIComponent(returnPath)}`}
      className={className}
      onNavigate={onNavigate}
    >
      {signIn}
    </Link>
  );
}

function accessErrorLabel(error: ApiError, guest: boolean): ErrorLabel {
  if (error.kind === 'unauthorized') return guest ? 'guestEnded' : 'signInAgain';
  // 화면을 연 뒤 비회원 상담이 꺼졌다.
  return guest && error.code === 'BFF_001' ? 'guestUnavailable' : 'noAccess';
}

/** 대화 없이 끝난 요청 가운데 고객이 바로 다시 열 수 있는 것 */
function canReopen(error: ErrorLabel | null) {
  return error === 'tryAgain' || error === 'rateLimited' || error === 'guestEnded';
}

// 이관 상태를 확인하는 동안 일시 오류보다 다른 응답의 권한 상실을 먼저 처리한다.
async function captureReadFailure<T>(request: Promise<T>) {
  try {
    return { ok: true as const, value: await request };
  } catch (error) {
    if (isSupportAccessError(error)) throw error;
    return { ok: false as const, error };
  }
}

/** 이미 다른 상태인 상담(020)이나 마지막 공개 답변이 아닌 답변(025) — 화면이 서버보다 늦다. */
function isStaleConversation(cause: unknown) {
  return (
    cause instanceof ApiError &&
    cause.status === 409 &&
    (cause.code === 'SUPPORT_020' || cause.code === 'SUPPORT_025')
  );
}

/** 고객이 해결을 확인할 수 있는 답변 — 자동 상담의 마지막 메시지가 자동 답변일 때만 */
function resolvableAnswerId(thread: Thread | null) {
  const last = thread?.messages.at(-1);
  return thread?.conversation.status === 'AI_ACTIVE' && last?.authorType === 'AI'
    ? last.id
    : undefined;
}

function canSend(status: string) {
  return status === 'AI_ACTIVE' || status === 'WAITING_AGENT' || status === 'HUMAN_ACTIVE';
}

function isEnded(status: string) {
  return status === 'RESOLVED' || status === 'CLOSED';
}
