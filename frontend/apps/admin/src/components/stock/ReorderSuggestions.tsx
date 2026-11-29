'use client';

import { apiFetch } from '@cf/api-client';
import { Button, cx } from '@cf/ui';
import Link from 'next/link';
import { useEffect, useRef, useState } from 'react';
import { AccessNotice } from '@/components/AccessNotice';
import { accessDeniedOf, LOAD_FAILED, type AccessDenied } from '@/lib/api-errors';
import { loadProductDetail, skuOptionLabels } from '@/lib/product/detail';
import {
  calculationState,
  daysText,
  distinctProductIds,
  formatCalculatedAt,
  OPTION_LOADING,
  OPTION_UNAVAILABLE,
  REORDER_STATUSES,
  reorderApiPath,
  reorderHref,
  STATUS_FILTER_LABELS,
  type ReorderQuery,
  type ReorderSuggestion,
  type ReorderSuggestionList,
} from '@/lib/stock/reorder';
import { ReorderSettingPanel } from './ReorderSettingPanel';
import { ReorderTable, settingButtonId } from './ReorderTable';

type Loaded =
  | { path: string; tick: number; kind: 'ok'; data: ReorderSuggestionList }
  | { path: string; tick: number; kind: 'failed' }
  | { path: string; tick: number; kind: 'denied'; denied: AccessDenied };

/** 상품별 옵션 이름(skuId → 이름). 못 읽은 상품은 'failed' */
type OptionLabels = Record<string, Map<string, string> | 'failed'>;

/**
 * 어드민 재주문 추천(#841). 백엔드가 1시간마다 계산해 둔 결과를 읽기만 하고, 자동으로 주문하지 않는다.
 * 조건(상태 · 페이지)은 주소가 정본이다. 옵션 이름은 응답에 없어(옵션 값 아이디 조합뿐) 그 페이지 상품의 어드민 상세로 읽는다.
 * 행의 "재주문 설정" 은 표 위 패널로 연다 — 저장 · 삭제는 대표 관리자만(`canManage`).
 */
export function ReorderSuggestions({
  query,
  canManage,
}: {
  query: ReorderQuery;
  /** 재주문 설정 저장 · 삭제 — 역할을 모르면 true 로 받는다(서버 403 안내에 맡긴다) */
  canManage: boolean;
}) {
  const path = reorderApiPath(query);
  const [loaded, setLoaded] = useState<Loaded | null>(null);
  const [tick, setTick] = useState(0);
  const [options, setOptions] = useState<OptionLabels>({});
  // 옵션 이름은 늦게 올 수 있어 열 때 문자열로 박지 않고 그릴 때 찾는다
  const [open, setOpen] = useState<{
    skuId: string;
    productId: string;
    productName: string;
  } | null>(null);
  // 요청을 보낸 상품 — 응답 하나가 올 때마다 나머지를 버리고 다시 보내지 않게 effect 밖에 둔다
  const requested = useRef(new Set<string>());

  useEffect(() => {
    let alive = true;
    apiFetch<ReorderSuggestionList>(path).then(
      (data) => alive && setLoaded({ path, tick, kind: 'ok', data }),
      (cause: unknown) => {
        if (!alive) return;
        const denied = accessDeniedOf(cause);
        setLoaded(denied ? { path, tick, kind: 'denied', denied } : { path, tick, kind: 'failed' });
      },
    );
    return () => {
      alive = false;
    };
  }, [path, tick]);

  const current = loaded?.path === path ? loaded : null;
  const refreshing = current !== null && current.tick !== tick;
  const rows = current?.kind === 'ok' ? current.data.suggestions.contents : [];

  // 아직 요청하지 않은 상품만 상세를 한 번씩 읽는다. 상세 권한(CATALOG_READ)은 재고 조회 역할이 모두 갖는다.
  // 결과는 상품 단위로 반영하고 버리지 않는다(페이지를 옮겨도 다시 쓴다). 실패한 상품은 "새로 고침" 때 다시 읽는다
  const productKey = distinctProductIds(rows).join(',');
  useEffect(() => {
    if (productKey === '') return;
    for (const productId of productKey.split(',')) {
      if (requested.current.has(productId)) continue;
      requested.current.add(productId);
      void loadProductDetail(productId, apiFetch).then((result) => {
        if (result.kind !== 'ok') requested.current.delete(productId);
        const labels =
          result.kind === 'ok'
            ? new Map(
                [...skuOptionLabels(result.product)].map(([skuId, label]) => [skuId, label.text]),
              )
            : 'failed';
        setOptions((prev) => ({ ...prev, [productId]: labels }));
      });
    }
  }, [productKey, tick]);

  const refresh = () => {
    // 못 읽은 옵션 이름은 읽는 중으로 되돌려 다시 읽는다
    setOptions((prev) =>
      Object.fromEntries(Object.entries(prev).filter(([, labels]) => labels !== 'failed')),
    );
    setTick((n) => n + 1);
  };

  const optionLabel = (productId: string, skuId: string) => {
    const labels = options[productId];
    if (labels === undefined) return OPTION_LOADING;
    if (labels === 'failed') return OPTION_UNAVAILABLE;
    return labels.get(skuId) ?? OPTION_UNAVAILABLE;
  };
  const optionLabelOf = (row: ReorderSuggestion) => optionLabel(row.productId, row.skuId);

  const closeSetting = () => {
    const skuId = open?.skuId;
    setOpen(null);
    // 닫으면 그 행의 설정 버튼으로 포커스를 돌려준다
    if (skuId)
      requestAnimationFrame(() => document.getElementById(settingButtonId(skuId))?.focus());
  };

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

      {current?.kind === 'ok' && <CalculationSummary list={current.data} />}

      <StatusFilter query={query} />

      {open && (
        <ReorderSettingPanel
          key={open.skuId}
          skuId={open.skuId}
          label={`${open.productName} · ${optionLabel(open.productId, open.skuId)}`}
          canManage={canManage}
          onClose={closeSetting}
        />
      )}

      {!current && <p className="text-sm text-muted-fg">불러오는 중…</p>}
      {current?.kind === 'denied' && <AccessNotice denied={current.denied} />}
      {current?.kind === 'failed' && (
        <div role="alert" className="flex items-center gap-4">
          <p className="text-sm text-danger">{LOAD_FAILED}</p>
          <Button variant="secondary" onClick={() => setTick((n) => n + 1)}>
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
            optionLabelOf={optionLabelOf}
            openSkuId={open?.skuId ?? null}
            onOpenSetting={(row) =>
              // 열린 행을 다시 누르면 닫는다
              open?.skuId === row.skuId
                ? closeSetting()
                : setOpen({
                    skuId: row.skuId,
                    productId: row.productId,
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
          추천은 1시간마다 계산합니다. 첫 계산이 끝나면 이 화면에 상품 옵션별 추천이 보입니다. 그
          전에도 재고 화면에서 상품을 골라 납기 · 입고 예정 수량을 미리 넣을 수 있습니다.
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
