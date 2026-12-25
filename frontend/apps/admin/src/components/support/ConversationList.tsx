'use client';

import { apiFetch, type PageResponse } from '@cf/api-client';
import { Button, cx } from '@cf/ui';
import Link from 'next/link';
import { useRouter } from 'next/navigation';
import {
  useEffect,
  useOptimistic,
  useRef,
  useState,
  useTransition,
  type ComponentProps,
} from 'react';
import { AccessNotice } from '@/components/AccessNotice';
import { AreaGuide } from '@/components/member-support-guide/AreaGuide';
import { SUPPORT_INBOX_TOUR } from '@/components/member-support-guide/guides';
import { accessDeniedOf, LOAD_FAILED, type AccessDenied } from '@/lib/api-errors';
import { formatDateTime } from '@/lib/display/text';
import { SUPPORT_QUALITY_HREF } from '@/lib/support/ai-feedback';
import { SUPPORT_METRICS_HREF } from '@/lib/support/daily-metrics';
import {
  CONVERSATION_CATEGORIES,
  CONVERSATION_HANDOFF_REOPENED,
  CONVERSATION_URGENCIES,
  CONVERSATION_WAIT_PRESETS,
  conversationHref,
  conversationListHref,
  conversationListPath,
  isConversationCategory,
  isConversationUrgency,
  isConversationWaitPreset,
  type ConversationQuery,
  type ConversationSummary,
} from '@/lib/support/conversations';
import { onHandoffReceived } from '@/lib/support/handoff-events';

type LoadResult =
  | { kind: 'ready'; data: PageResponse<ConversationSummary>; loadedAt: number }
  | { kind: 'denied'; denied: AccessDenied }
  | { kind: 'failed' };

const WAIT_DISPLAY_INTERVAL_MS = 30_000;
/** 새 이관 알림을 받은 뒤 목록을 다시 읽기까지 기다리는 시간. 그 사이 온 알림은 한 번에 묶는다 */
export const HANDOFF_REFRESH_DELAY_MS = 1_000;

/** background: 알림으로 다시 읽는 중에는 이전 행을 그대로 두고, 실패해도 지우지 않는다 */
type Refresh = { count: number; background: boolean };

export function ConversationList({ query }: { query: ConversationQuery }) {
  const router = useRouter();
  const path = conversationListPath(query);
  const [result, setResult] = useState<{ path: string; refresh: number; value: LoadResult } | null>(
    null,
  );
  const [refresh, setRefresh] = useState<Refresh>({ count: 0, background: false });
  const [navigating, startNavigation] = useTransition();
  // 이동이 끝나기 전에 다른 필터를 이어서 골라도 앞 선택을 잃지 않는다
  const [chosen, setChosen] = useOptimistic(query);
  /** 대기 시간 필터가 걸린 목록에서 새 이관 알림을 받은 조회 경로. 그 경로를 보는 동안 새로고침을 권한다 */
  const [handoffNoticePath, setHandoffNoticePath] = useState<string | null>(null);
  const heading = useRef<HTMLHeadingElement>(null);
  const focusBeforeReload = useRef<Element>(null);

  useEffect(() => {
    const reopen = () => setRefresh(({ count }) => ({ count: count + 1, background: false }));
    window.addEventListener(CONVERSATION_HANDOFF_REOPENED, reopen);
    return () => window.removeEventListener(CONVERSATION_HANDOFF_REOPENED, reopen);
  }, []);

  // 새 이관 알림은 대기 목록에만 영향이 있다. 짧은 사이 몰려온 알림은 첫 알림부터 잠시 기다려 한 번만 다시 읽는다.
  // 화면 URL(대기 시간 기준 시각 · 페이지)은 바꾸지 않는다 — 기준 시각 갱신은 새로고침 버튼의 몫이다.
  // 대기 시간 필터가 있으면 고정된 기준 시각 때문에 다시 읽어도 새 이관이 보이지 않으므로, 읽지 않고 새로고침을 권한다.
  const waitingQueue = query.status === 'WAITING_AGENT';
  const waitFiltered = waitingQueue && query.wait !== undefined;
  useEffect(() => {
    if (!waitingQueue) return;
    let timer: ReturnType<typeof setTimeout> | undefined;
    const stop = onHandoffReceived(() => {
      if (waitFiltered) {
        setHandoffNoticePath(path);
        return;
      }
      if (timer !== undefined) return;
      timer = setTimeout(() => {
        timer = undefined;
        setRefresh(({ count }) => ({ count: count + 1, background: true }));
      }, HANDOFF_REFRESH_DELAY_MS);
    });
    return () => {
      stop();
      clearTimeout(timer);
    };
  }, [waitingQueue, waitFiltered, path]);

  // 알림으로 다시 읽어 초점이 있던 행이 사라지면 목록 제목으로 옮긴다
  useEffect(() => {
    const focused = focusBeforeReload.current;
    focusBeforeReload.current = null;
    if (focused && focused !== document.body && !focused.isConnected) heading.current?.focus();
  }, [result]);

  useEffect(() => {
    const request = new AbortController();
    const { count, background } = refresh;
    const save = (value: LoadResult) => {
      if (request.signal.aborted) return;
      if (background) focusBeforeReload.current = document.activeElement;
      setResult((previous) =>
        background &&
        value.kind === 'failed' &&
        previous?.path === path &&
        previous.value.kind === 'ready'
          ? { ...previous, refresh: count }
          : { path, refresh: count, value },
      );
    };
    void apiFetch<PageResponse<ConversationSummary>>(path, {
      signal: request.signal,
      cache: 'no-store',
    }).then(
      (data) => save({ kind: 'ready', data, loadedAt: Date.now() }),
      (cause: unknown) => {
        const denied = accessDeniedOf(cause);
        save(denied ? { kind: 'denied', denied } : { kind: 'failed' });
      },
    );
    return () => request.abort();
  }, [path, refresh]);

  const matchingResult =
    result?.path === path &&
    (result.refresh === refresh.count || (refresh.background && result.value.kind === 'ready'))
      ? result.value
      : null;
  // 브라우저 뒤로가기로 돌아온 조건도 새 조회가 끝날 때까지 이전 결과를 쓰지 않는다.
  if (result && !matchingResult) setResult(null);
  // 새 조회 URL이 확정되기 전에는 이전 행을 숨기고 새로고침을 막는다.
  const current = navigating ? null : matchingResult;
  const active = query.status === 'HUMAN_ACTIVE';
  const wait = active ? undefined : query.wait;
  const { category, urgency } = chosen;
  const handoffNotice =
    waitFiltered && handoffNoticePath === path
      ? '새 이관 상담이 있습니다. 새로고침하면 지금 시각 기준으로 다시 조회합니다.'
      : '';

  function navigate(href: string) {
    startNavigation(() => router.push(href));
  }

  function select(filter: Pick<ConversationQuery, 'wait' | 'category' | 'urgency'>) {
    const next = { ...chosen, ...filter, page: 0 };
    startNavigation(() => {
      setChosen(next);
      router.push(conversationListHref(next));
    });
  }

  function refreshList() {
    if (!current) return;
    if (wait) {
      const asOf = new Date().toISOString();
      if (asOf !== wait.asOf || query.page !== 0) {
        const href = conversationListHref({ ...query, page: 0, wait: { ...wait, asOf } });
        startNavigation(() => router.replace(href));
        return;
      }
    }
    setHandoffNoticePath(null);
    setRefresh(({ count }) => ({ count: count + 1, background: false }));
  }

  return (
    <div className="flex max-w-6xl flex-col gap-6">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <h1 ref={heading} tabIndex={-1} className="text-xl font-semibold">
          상담 인박스
        </h1>
        <div className="flex flex-wrap items-center gap-3">
          <Link href={SUPPORT_METRICS_HREF} className="text-sm underline underline-offset-4">
            일별 지표
          </Link>
          <Link href={SUPPORT_QUALITY_HREF} className="text-sm underline underline-offset-4">
            AI 답변 품질
          </Link>
          <Button variant="secondary" disabled={!current} onClick={refreshList}>
            새로고침
          </Button>
        </div>
      </div>

      {current?.kind === 'ready' && <AreaGuide tour={SUPPORT_INBOX_TOUR} />}

      <nav data-tour="support-inbox-status" aria-label="상담 상태" className="flex flex-wrap gap-2">
        <FilterLink
          selected={!active}
          query={{
            status: 'WAITING_AGENT',
            mine: false,
            page: 0,
            wait: active ? undefined : chosen.wait,
            category,
            urgency,
          }}
          navigate={navigate}
        >
          수락 대기
        </FilterLink>
        <FilterLink
          selected={active}
          query={{ status: 'HUMAN_ACTIVE', mine: false, page: 0, category, urgency }}
          navigate={navigate}
        >
          상담 진행
        </FilterLink>
      </nav>
      {active && (
        <nav aria-label="상담 담당자" className="flex flex-wrap gap-2">
          <FilterLink
            selected={!query.mine}
            query={{ ...chosen, mine: false, page: 0 }}
            navigate={navigate}
          >
            전체 담당
          </FilterLink>
          <FilterLink
            selected={query.mine}
            query={{ ...chosen, mine: true, page: 0 }}
            navigate={navigate}
          >
            내 담당
          </FilterLink>
        </nav>
      )}
      <div className="flex flex-wrap items-center gap-3 text-sm">
        {!active && (
          <FilterSelect
            label="대기 시간"
            value={chosen.wait?.preset}
            options={Object.entries(CONVERSATION_WAIT_PRESETS).map(([value, { label }]) => [
              value,
              label,
            ])}
            onSelect={(value) =>
              select({
                wait: isConversationWaitPreset(value)
                  ? { preset: value, asOf: new Date().toISOString() }
                  : undefined,
              })
            }
          />
        )}
        <FilterSelect
          label="분류"
          value={category}
          options={Object.entries(CONVERSATION_CATEGORIES)}
          onSelect={(value) =>
            select({ category: isConversationCategory(value) ? value : undefined })
          }
        />
        <FilterSelect
          label="긴급도"
          value={urgency}
          options={Object.entries(CONVERSATION_URGENCIES)}
          onSelect={(value) =>
            select({ urgency: isConversationUrgency(value) ? value : undefined })
          }
        />
        {wait && current?.kind === 'ready' && (
          <p className="text-muted-fg">
            조회 기준 <time dateTime={wait.asOf}>{formatDateTime(wait.asOf)}</time>
          </p>
        )}
      </div>
      {/* 늘 두는 알림 영역 — 문구를 넣을 때 읽힌다. 비어 있으면 자리를 차지하지 않는다 */}
      <p role="status" data-handoff-notice className="text-sm font-medium empty:sr-only">
        {handoffNotice}
      </p>

      {!current && (
        <p role="status" className="text-sm text-muted-fg">
          불러오는 중…
        </p>
      )}
      {current?.kind === 'denied' && <AccessNotice denied={current.denied} />}
      {current?.kind === 'failed' && (
        <p role="alert" className="text-sm text-danger">
          {LOAD_FAILED}
        </p>
      )}
      {current?.kind === 'ready' && (
        <ConversationResults query={query} navigate={navigate} {...current} />
      )}
    </div>
  );
}

function FilterSelect({
  label,
  value,
  options,
  onSelect,
}: {
  label: string;
  value: string | undefined;
  options: string[][];
  onSelect: (value: string) => void;
}) {
  return (
    <label className="flex items-center gap-2 font-medium">
      {label}
      <select
        value={value ?? ''}
        onChange={(event) => onSelect(event.currentTarget.value)}
        className="h-10 rounded-md border border-border bg-bg px-3"
      >
        <option value="">전체</option>
        {options.map(([option, text]) => (
          <option key={option} value={option}>
            {text}
          </option>
        ))}
      </select>
    </label>
  );
}

function FilterLink({
  selected,
  query,
  navigate,
  children,
}: {
  selected: boolean;
  query: ConversationQuery;
  navigate: (href: string) => void;
  children: string;
}) {
  return (
    <QueueLink
      href={conversationListHref(query)}
      navigate={navigate}
      aria-current={selected ? 'page' : undefined}
      className={cx(
        'rounded-md border px-4 py-2 text-sm font-medium',
        selected ? 'border-primary bg-primary text-primary-fg' : 'border-border hover:bg-muted',
      )}
    >
      {children}
    </QueueLink>
  );
}

function QueueLink({
  navigate,
  href,
  ...props
}: Pick<ComponentProps<'a'>, 'aria-current' | 'className' | 'children'> & {
  href: string;
  navigate: (href: string) => void;
}) {
  return (
    <Link
      {...props}
      href={href}
      onNavigate={(event) => {
        event.preventDefault();
        navigate(href);
      }}
    />
  );
}

function ConversationResults({
  data,
  loadedAt,
  query,
  navigate,
}: {
  data: PageResponse<ConversationSummary>;
  loadedAt: number;
  query: ConversationQuery;
  navigate: (href: string) => void;
}) {
  const [tick, setTick] = useState(loadedAt);
  // 알림으로 다시 읽은 행은 이 표를 다시 그리지 않고 들어오므로 읽은 시각보다 이른 시계를 쓰지 않는다
  const now = Math.max(tick, loadedAt);
  const hasWaitingTime = data.contents.some(
    (item) => item.status.code === 'WAITING_AGENT' && item.handoffRequestedAt,
  );

  useEffect(() => {
    if (!hasWaitingTime) return;
    const timer = window.setInterval(() => setTick(Date.now()), WAIT_DISPLAY_INTERVAL_MS);
    return () => window.clearInterval(timer);
  }, [hasWaitingTime]);

  if (data.contents.length === 0) {
    return (
      <p className="text-sm text-muted-fg">
        {data.page > 0
          ? '이 페이지에는 상담이 없습니다. '
          : query.wait && !query.category && !query.urgency
            ? '선택한 대기 시간에 해당하는 상담이 없습니다.'
            : '조건에 맞는 상담이 없습니다.'}
        {data.page > 0 && (
          <QueueLink
            href={conversationListHref({ ...query, page: 0 })}
            navigate={navigate}
            className="underline"
          >
            첫 페이지로
          </QueueLink>
        )}
      </p>
    );
  }

  return (
    <>
      <p className="text-sm text-muted-fg">{data.totalElements}건</p>
      <div className="overflow-x-auto rounded-md border border-border">
        <table className="w-full min-w-[52rem] text-left text-sm">
          <thead className="border-b border-border bg-muted text-muted-fg">
            <tr>
              {['상담', '상태', '분류', '긴급도', '고객 구분', '담당자', '이관 요청', '메시지'].map(
                (heading) => (
                  <th key={heading} scope="col" className="px-4 py-3 font-medium">
                    {heading}
                  </th>
                ),
              )}
            </tr>
          </thead>
          <tbody className="divide-y divide-border">
            {data.contents.map((item) => (
              <tr key={item.id}>
                <th scope="row" className="px-4 py-3 text-fg">
                  <Link
                    href={conversationHref(item.id, query)}
                    className="font-medium underline underline-offset-4"
                  >
                    #{item.id}
                  </Link>
                </th>
                <td className="px-4 py-3">{item.status.name}</td>
                <td className="px-4 py-3">{item.category?.name ?? '—'}</td>
                <td className="px-4 py-3">{item.urgency?.name ?? '—'}</td>
                <td className="px-4 py-3">{item.customerType.name}</td>
                <td className="px-4 py-3">{item.assigneeMemberId ?? '미지정'}</td>
                <td className="px-4 py-3">
                  <HandoffTime
                    requestedAt={item.handoffRequestedAt}
                    waiting={item.status.code === 'WAITING_AGENT'}
                    now={now}
                  />
                </td>
                <td className="px-4 py-3">{item.messageCount}건</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>

      {data.totalPages > 1 && (
        <nav aria-label="상담 목록 페이지" className="flex items-center gap-4 text-sm">
          {data.page > 0 && (
            <QueueLink
              className="underline"
              href={conversationListHref({ ...query, page: data.page - 1 })}
              navigate={navigate}
            >
              이전
            </QueueLink>
          )}
          <span>
            {data.page + 1} / {data.totalPages}
          </span>
          {data.page + 1 < data.totalPages && (
            <QueueLink
              className="underline"
              href={conversationListHref({ ...query, page: data.page + 1 })}
              navigate={navigate}
            >
              다음
            </QueueLink>
          )}
        </nav>
      )}
    </>
  );
}

function HandoffTime({
  requestedAt,
  waiting,
  now,
}: {
  requestedAt: string | null;
  waiting: boolean;
  now: number;
}) {
  if (!requestedAt) return '—';
  const requestedMs = Date.parse(requestedAt);
  if (!Number.isFinite(requestedMs)) return '—';
  return (
    <>
      <time dateTime={requestedAt}>{formatDateTime(requestedAt)}</time>
      {waiting && <p className="text-muted-fg">{waitingLabel(now - requestedMs)}</p>}
    </>
  );
}

function waitingLabel(elapsedMs: number): string {
  const minutes = Math.max(0, Math.floor(elapsedMs / 60_000));
  if (minutes === 0) return '1분 미만 대기';
  if (minutes < 60) return `${minutes}분 대기`;
  return `${Math.floor(minutes / 60)}시간 ${minutes % 60}분 대기`;
}
