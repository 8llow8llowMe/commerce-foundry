'use client';

import { apiFetch } from '@cf/api-client';
import { Button, cx } from '@cf/ui';
import Link from 'next/link';
import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';
import { AccessNotice } from '@/components/AccessNotice';
import { CatalogContextHelp } from '@/components/catalog-context-help/CatalogContextHelp';
import { accessDeniedOf, LOAD_FAILED, type AccessDenied } from '@/lib/api-errors';
import { documentVisibility } from '@/lib/job/detail-controller';
import { isLongId } from '@/lib/product/query';
import {
  calculationState,
  daysText,
  formatCalculatedAt,
  isReorderCalculatedAt,
  REORDER_STATUSES,
  reorderApiPath,
  reorderHref,
  reorderOptionLabel,
  STATUS_FILTER_LABELS,
  type ReorderQuery,
  type ReorderSuggestion,
  type ReorderSuggestionList,
} from '@/lib/stock/reorder';
import type { ExplanationReceipt } from '@/lib/stock/reorder-explanation-observer';
import { ReorderExplanationAction } from './ReorderExplanationAction';
import { ReorderSettingPanel } from './ReorderSettingPanel';
import { ReorderTable, settingButtonId } from './ReorderTable';

type Loaded =
  | { path: string; tick: number; kind: 'ok'; data: ReorderSuggestionList; refreshFailed?: true }
  | { path: string; tick: number; kind: 'failed' }
  | { path: string; tick: number; kind: 'denied'; denied: AccessDenied };

type ExplanationConflict = {
  operatorId: string;
  path: string;
  tick: number;
  skuIds: string[];
  calculatedAt: string;
  message: string;
};

type ExplanationReceipts = {
  operatorId: string;
  path: string;
  calculatedAt: string;
  jobs: Record<string, ExplanationReceipt>;
};

function receiptsForList(prior: ExplanationReceipts | null, data: ReorderSuggestionList) {
  if (!prior || prior.calculatedAt !== data.calculatedAt) return null;
  const skuIds = new Set(data.suggestions.contents.map(({ skuId }) => skuId));
  const visible = Object.entries(prior.jobs).filter(([skuId]) => skuIds.has(skuId));
  return visible.length === 0 ? null : { ...prior, jobs: Object.fromEntries(visible) };
}

/**
 * 어드민 재주문 추천(#841). 백엔드가 1시간마다 계산해 둔 결과를 보여 주며, 자동으로 주문하지 않는다.
 * 조건(상태 · 페이지)은 주소가 정본이다. 옵션 이름은 추천 목록에서 읽는다.
 * 행의 "재주문 설정" 은 표 위 패널로 연다 — 저장 · 삭제는 대표 관리자만(`canManage`).
 */
export function ReorderSuggestions({
  query,
  canManage,
  explanationOperatorId = null,
}: {
  query: ReorderQuery;
  /** 재주문 설정 저장 · 삭제 — 역할을 모르면 true 로 받는다(서버 403 안내에 맡긴다) */
  canManage: boolean;
  explanationOperatorId?: string | null;
}) {
  const path = reorderApiPath(query);
  const [previousScope, setPreviousScope] = useState({ path, operatorId: explanationOperatorId });
  const [loaded, setLoaded] = useState<Loaded | null>(null);
  const [{ tick, tabHidden }, setRequest] = useState({ tick: 0, tabHidden: false });
  const [receipts, setReceipts] = useState<ExplanationReceipts | null>(null);
  const [conflict, setConflict] = useState<ExplanationConflict | null>(null);
  const [deniedRequest, setDeniedRequest] = useState<{
    operatorId: string;
    message: string;
    sessionChanged: boolean;
  } | null>(null);
  const [open, setOpen] = useState<Pick<
    ReorderSuggestion,
    'skuId' | 'productName' | 'optionName'
  > | null>(null);
  const [pendingSkuId, setPendingSkuId] = useState<string | null>(null);
  const inFlight = useRef<AbortController | null>(null);
  const reconciliation = useRef<{ enqueue: () => void; stop: () => void } | null>(null);

  // 다른 조건을 거쳐 같은 주소로 돌아와도 이전 목록을 다시 보여 주지 않는다.
  if (path !== previousScope.path || explanationOperatorId !== previousScope.operatorId) {
    setPreviousScope({ path, operatorId: explanationOperatorId });
    setLoaded(null);
    setReceipts(null);
    if (explanationOperatorId !== previousScope.operatorId) {
      setConflict(null);
      setDeniedRequest(null);
    }
  }

  const releaseExplanationRequest = useCallback((attempt: AbortController) => {
    if (inFlight.current !== attempt) return;
    inFlight.current = null;
    setPendingSkuId(null);
  }, []);

  const abortExplanationRequest = useCallback(() => {
    const attempt = inFlight.current;
    if (!attempt) return;
    attempt.abort();
    releaseExplanationRequest(attempt);
  }, [releaseExplanationRequest]);

  useEffect(() => {
    function onVisibilityChange() {
      const hidden = document.visibilityState === 'hidden';
      if (hidden) {
        reconciliation.current?.stop();
        abortExplanationRequest();
        setReceipts(null);
      }
      // 탭에 돌아오는 순간 새 조회를 시작해 이전 운영자의 설명이 다시 보이지 않게 한다.
      setRequest((request) => {
        if (request.tabHidden === hidden) return request;
        return { tabHidden: hidden, tick: hidden ? request.tick : request.tick + 1 };
      });
    }
    document.addEventListener('visibilitychange', onVisibilityChange);
    onVisibilityChange();
    return () => document.removeEventListener('visibilitychange', onVisibilityChange);
  }, [abortExplanationRequest]);

  useLayoutEffect(() => {
    let alive = true;
    apiFetch<ReorderSuggestionList>(path).then(
      (data) => {
        if (!alive) return;
        setLoaded({ path, tick, kind: 'ok', data });
        setReceipts((prior) => receiptsForList(prior, data));
      },
      (cause: unknown) => {
        if (!alive) return;
        setReceipts(null);
        const denied = accessDeniedOf(cause);
        setLoaded(denied ? { path, tick, kind: 'denied', denied } : { path, tick, kind: 'failed' });
      },
    );
    return () => {
      alive = false;
    };
  }, [path, tick, explanationOperatorId]);

  const current = loaded?.path === path ? loaded : null;
  const refreshing = current !== null && current.tick !== tick;
  const rows = current?.kind === 'ok' ? current.data.suggestions.contents : [];
  const snapshotAt = current?.kind === 'ok' ? current.data.calculatedAt : null;
  const calculatedAt = isReorderCalculatedAt(snapshotAt) ? snapshotAt : null;
  const denied = deniedRequest?.operatorId === explanationOperatorId ? deniedRequest : null;
  const rejectedSnapshot = conflict?.operatorId === explanationOperatorId ? conflict : null;
  const blockedSkuIds =
    rejectedSnapshot?.calculatedAt === calculatedAt ? rejectedSnapshot?.skuIds : null;
  const conflictNotice =
    rejectedSnapshot &&
    ((rejectedSnapshot.tick === tick && rejectedSnapshot.path === path) ||
      rows.some((row) => blockedSkuIds?.includes(row.skuId)))
      ? rejectedSnapshot.message
      : null;
  const requestNotice =
    denied?.message ??
    conflictNotice ??
    (current?.kind === 'ok' && current.refreshFailed ? LOAD_FAILED : null);
  const showExplanations = !tabHidden && !refreshing && !denied?.sessionChanged;
  const receiptJobs =
    receipts?.operatorId === explanationOperatorId &&
    receipts.path === path &&
    receipts.calculatedAt === calculatedAt
      ? receipts.jobs
      : null;

  useLayoutEffect(() => {
    if (!showExplanations || denied || !explanationOperatorId || !calculatedAt) return;
    const scope = new AbortController();
    const stop = () => scope.abort();
    let queued = false;
    let reading = false;

    // 같은 시점의 결과를 한 번에 읽는다. 이미 시작한 GET 뒤의 결과가 있다면 후속 GET 하나로 합친다.
    async function read() {
      if (!queued || reading || scope.signal.aborted || documentVisibility.hidden()) {
        return;
      }
      queued = false;
      reading = true;
      try {
        const data = await apiFetch<ReorderSuggestionList>(path, { signal: scope.signal });
        if (scope.signal.aborted || documentVisibility.hidden()) return;
        if (data.calculatedAt !== calculatedAt) stop();
        setLoaded({ path, tick, kind: 'ok', data });
        setReceipts((prior) => receiptsForList(prior, data));
      } catch (cause: unknown) {
        if (scope.signal.aborted || documentVisibility.hidden()) return;
        const accessDenied = accessDeniedOf(cause);
        if (accessDenied) {
          stop();
          abortExplanationRequest();
          setReceipts(null);
          setLoaded({ path, tick, kind: 'denied', denied: accessDenied });
        } else {
          setLoaded((prior) => (prior?.kind === 'ok' ? { ...prior, refreshFailed: true } : prior));
        }
      } finally {
        reading = false;
        if (queued) queueMicrotask(read);
      }
    }

    reconciliation.current = {
      enqueue: () => {
        if (queued || scope.signal.aborted) return;
        queued = true;
        queueMicrotask(read);
      },
      stop,
    };
    return () => {
      stop();
      reconciliation.current = null;
    };
  }, [
    abortExplanationRequest,
    calculatedAt,
    denied,
    explanationOperatorId,
    path,
    showExplanations,
    tick,
  ]);

  const settingRow = open && (rows.find((row) => row.skuId === open.skuId) ?? open);
  const refresh = useCallback(() => {
    reconciliation.current?.stop();
    abortExplanationRequest();
    setReceipts(null);
    setRequest((request) => ({ ...request, tick: request.tick + 1 }));
  }, [abortExplanationRequest]);

  function acquireExplanationRequest(skuId: string) {
    if (inFlight.current) return null;
    const attempt = new AbortController();
    inFlight.current = attempt;
    setPendingSkuId(skuId);
    return attempt;
  }

  const closeSetting = () => {
    const skuId = open?.skuId;
    setOpen(null);
    // 닫으면 그 행의 설정 버튼으로 포커스를 돌려준다
    if (skuId)
      requestAnimationFrame(() => document.getElementById(settingButtonId(skuId))?.focus());
  };

  function renderExplanationAction(row: ReorderSuggestion, target: string) {
    if (
      !showExplanations ||
      denied ||
      !explanationOperatorId ||
      !calculatedAt ||
      typeof row.skuId !== 'string' ||
      !isLongId(row.skuId) ||
      blockedSkuIds?.includes(row.skuId)
    ) {
      return null;
    }
    return (
      <ReorderExplanationAction
        key={`${path}:${tick}:${explanationOperatorId}:${calculatedAt}`}
        skuId={row.skuId}
        calculatedAt={calculatedAt}
        operatorId={explanationOperatorId}
        target={target}
        receipt={receiptJobs?.[row.skuId]}
        pending={pendingSkuId === row.skuId}
        locked={pendingSkuId !== null}
        acquire={() => acquireExplanationRequest(row.skuId)}
        release={releaseExplanationRequest}
        onAccepted={(jobId) => {
          setReceipts((prior) => ({
            operatorId: explanationOperatorId,
            path,
            calculatedAt,
            jobs: {
              ...(prior?.operatorId === explanationOperatorId &&
              prior.path === path &&
              prior.calculatedAt === calculatedAt
                ? prior.jobs
                : {}),
              [row.skuId]: { jobId },
            },
          }));
        }}
        onObserved={(jobId, outcome) => {
          const receipt = receiptJobs?.[row.skuId];
          if (receipt?.jobId !== jobId || receipt.outcome) return;
          if (outcome === 'unauthorized') {
            reconciliation.current?.stop();
            abortExplanationRequest();
            setReceipts(null);
            setLoaded({ path, tick, kind: 'denied', denied: 'unauthorized' });
            return;
          }
          setReceipts((prior) =>
            prior?.jobs[row.skuId] === receipt
              ? { ...prior, jobs: { ...prior.jobs, [row.skuId]: { ...receipt, outcome } } }
              : prior,
          );
          if (outcome !== 'unavailable') reconciliation.current?.enqueue();
        }}
        onRefresh={(message) => {
          reconciliation.current?.stop();
          const nextTick = tick + 1;
          setConflict((prior) => ({
            operatorId: explanationOperatorId,
            path,
            tick: nextTick,
            skuIds:
              prior?.operatorId === explanationOperatorId && prior.calculatedAt === calculatedAt
                ? [...prior.skuIds, row.skuId]
                : [row.skuId],
            calculatedAt,
            message,
          }));
          setLoaded(null);
          setRequest((request) =>
            request.tick === tick ? { ...request, tick: nextTick } : request,
          );
        }}
        onDenied={(message, sessionChanged) => {
          reconciliation.current?.stop();
          setReceipts(null);
          setDeniedRequest({ operatorId: explanationOperatorId, message, sessionChanged });
          if (sessionChanged) refresh();
        }}
      />
    );
  }

  return (
    <div className="flex max-w-7xl flex-col gap-6">
      <div className="flex flex-wrap items-end justify-between gap-4">
        <div>
          <h1 className="text-xl font-semibold">재주문 추천</h1>
          <p className="mt-1 max-w-prose text-sm text-muted-fg">
            지금 주문을 검토할 상품 옵션과 추천 수량입니다. 주문은 자동으로 넣지 않습니다. 납기와
            입고 예정 수량을 넣으면 추천이 더 정확해집니다.
          </p>
        </div>
        <Button variant="secondary" disabled={refreshing} onClick={refresh}>
          {refreshing ? '불러오는 중…' : '새로 고침'}
        </Button>
      </div>

      {current?.kind === 'ok' && (
        <>
          <CatalogContextHelp screen="reorder" />
          <CalculationSummary list={current.data} />
        </>
      )}

      <StatusFilter query={query} />

      {!tabHidden && requestNotice && (
        <p role="alert" className="text-sm text-danger">
          {requestNotice}
        </p>
      )}

      {settingRow && (
        <ReorderSettingPanel
          key={settingRow.skuId}
          skuId={settingRow.skuId}
          label={`${settingRow.productName} · ${reorderOptionLabel(settingRow.optionName)}`}
          canManage={canManage}
          onClose={closeSetting}
          onReadAccessDenied={refresh}
        />
      )}

      {!current && <p className="text-sm text-muted-fg">불러오는 중…</p>}
      {current?.kind === 'denied' && <AccessNotice denied={current.denied} />}
      {current?.kind === 'failed' && (
        <div role="alert" className="flex items-center gap-4">
          <p className="text-sm text-danger">{LOAD_FAILED}</p>
          <Button variant="secondary" onClick={refresh}>
            다시 불러오기
          </Button>
        </div>
      )}
      {current?.kind === 'ok' && current.data.calculatedAt !== null && rows.length === 0 && (
        <EmptyRows query={query} total={current.data.suggestions.totalElements} />
      )}
      {current?.kind === 'ok' && rows.length > 0 && (
        <>
          <p className="text-sm text-muted-fg">{current.data.suggestions.totalElements}건</p>
          <ReorderTable
            rows={rows}
            showExplanations={showExplanations}
            explanationAction={renderExplanationAction}
            openSkuId={open?.skuId ?? null}
            onOpenSetting={(row) =>
              // 열린 행을 다시 누르면 닫는다
              open?.skuId === row.skuId
                ? closeSetting()
                : setOpen({
                    skuId: row.skuId,
                    optionName: row.optionName,
                    productName: row.productName,
                  })
            }
          />
          {current.data.suggestions.totalPages > 1 && (
            <nav aria-label="페이지" className="flex items-center gap-3 text-sm">
              <PageLink query={query} page={query.page - 1} disabled={query.page === 0}>
                이전
              </PageLink>
              <span>
                {query.page + 1} / {current.data.suggestions.totalPages}
              </span>
              <PageLink
                query={query}
                page={query.page + 1}
                disabled={query.page + 1 >= current.data.suggestions.totalPages}
              >
                다음
              </PageLink>
            </nav>
          )}
        </>
      )}
    </div>
  );
}

/**
 * 계산 상태(계산 전 · 오래됨 · 최신)와 계산 기준. 계산 전이면 목록 대신 이 안내가 빈 상태다.
 */
export function CalculationSummary({ list }: { list: ReorderSuggestionList }) {
  const state = calculationState(list);
  if (state === 'notCalculated') {
    return (
      <div role="status" className="rounded-md bg-muted/50 p-5">
        <p className="font-medium">아직 계산 전입니다.</p>
        <p className="mt-1 text-sm text-muted-fg">
          첫 정기 계산이 끝나면 이 화면에서 추천 결과를 확인할 수 있습니다. 재주문 설정은 추천
          행에서 엽니다.
        </p>
      </div>
    );
  }
  const calculatedAt = formatCalculatedAt(list.calculatedAt ?? '');
  return (
    <div
      className={cx(
        'flex flex-col gap-3 rounded-md p-5',
        state === 'stale' ? 'border border-danger/40 bg-danger/10' : 'bg-muted/50',
      )}
    >
      <p className="text-sm">
        <span className="font-medium">마지막 계산</span> {calculatedAt ?? '알 수 없음'}
      </p>
      {state === 'stale' && (
        <p role="status" className="text-sm">
          최근 계산이 오래됐습니다. 아래 추천은 지금 재고와 다를 수 있으니 재고 화면에서 수량을 함께
          확인해 주세요.
        </p>
      )}
      <dl className="flex flex-wrap gap-x-8 gap-y-2 text-sm">
        <Basis term="판매 기간" value={daysText(list.salesWindowDays, '없음')} />
        <Basis term="안전 일수" value={daysText(list.safetyDays, '없음')} />
        <Basis term="보충 주기" value={daysText(list.coverDays, '없음')} />
        <Basis term="기본 납기" value={daysText(list.defaultLeadTimeDays, '없음')} />
      </dl>
    </div>
  );
}

function Basis({ term, value }: { term: string; value: string }) {
  return (
    <div className="flex gap-2">
      <dt className="text-muted-fg">{term}</dt>
      <dd className="tabular-nums">{value}</dd>
    </div>
  );
}

const filterClass = (active: boolean) =>
  cx(
    'inline-block rounded-md border px-3 py-1.5',
    active ? 'border-fg font-medium' : 'border-border hover:bg-muted',
  );

/** 상태 고르기 — 전체와 서버 상태 4개. 고르면 첫 페이지로 간다 */
export function StatusFilter({ query }: { query: ReorderQuery }) {
  const items = [
    { label: '전체', status: null },
    ...REORDER_STATUSES.map((status) => ({ label: STATUS_FILTER_LABELS[status], status })),
  ];
  return (
    <ul aria-label="상태" className="flex flex-wrap gap-2 text-sm">
      {items.map((item) => {
        const active = query.status === item.status;
        return (
          <li key={item.label}>
            <Link
              href={reorderHref({ status: item.status, page: 0 })}
              aria-current={active ? 'page' : undefined}
              className={filterClass(active)}
            >
              {item.label}
            </Link>
          </li>
        );
      })}
    </ul>
  );
}

function EmptyRows({ query, total }: { query: ReorderQuery; total: number }) {
  if (total > 0) {
    return (
      <p className="text-sm text-muted-fg">
        이 페이지에는 추천이 없습니다.{' '}
        <Link
          href={reorderHref({ ...query, page: 0 })}
          className="text-fg underline underline-offset-4"
        >
          첫 페이지로
        </Link>
      </p>
    );
  }
  return (
    <p className="text-sm text-muted-fg">
      {query.status
        ? `"${STATUS_FILTER_LABELS[query.status]}" 상태인 상품 옵션이 없습니다.`
        : '추천할 상품 옵션이 없습니다.'}
    </p>
  );
}

function PageLink({
  query,
  page,
  disabled,
  children,
}: {
  query: ReorderQuery;
  page: number;
  disabled: boolean;
  children: string;
}) {
  if (disabled) return <span className="text-muted-fg">{children}</span>;
  return (
    <Link
      href={reorderHref({ ...query, page })}
      className="rounded-md bg-accent px-3 py-1.5 text-accent-fg hover:opacity-90"
    >
      {children}
    </Link>
  );
}
