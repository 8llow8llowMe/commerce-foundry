'use client';

import { apiFetch, type PageResponse } from '@cf/api-client';
import { Button } from '@cf/ui';
import Link from 'next/link';
import { useCallback, useEffect, useRef, useState } from 'react';
import { AccessNotice } from '@/components/AccessNotice';
import { accessDeniedOf, LOAD_FAILED, type AccessDenied } from '@/lib/api-errors';
import {
  lowStockApiPath,
  lowStockHref,
  lowStockOptionLabel,
  parseLowStockList,
  type LowStockItem,
  type LowStockQuery,
} from '@/lib/stock/low';
import { LowStockPolicyPanel } from './LowStockPolicyPanel';
import { LowStockTable, lowStockPolicyButtonId } from './LowStockTable';

const formatCount = new Intl.NumberFormat('ko-KR');

type Loaded =
  | { path: string; tick: number; kind: 'ok'; data: PageResponse<LowStockItem> }
  | { path: string; tick: number; kind: 'failed' }
  | { path: string; tick: number; kind: 'denied'; denied: AccessDenied };

type OpenPolicy = { skuId: string; label: string };

/**
 * 어드민 품절 임박 SKU(#225). 페이지는 주소가 정본이다.
 * 행의 "기준 바꾸기" 로 표 위에 그 옵션의 품절 임박 기준 패널(#229)을 연다. 저장 · 해제하면 목록을 다시 읽는다.
 * 목록에 없는 옵션의 기준은 상품별 재고 화면(`/stocks/{상품}`)의 "품절 임박 기준" 에서 정한다.
 */
export function LowStockList({
  query,
  canManage = true,
}: {
  query: LowStockQuery;
  /** 기준 저장 · 해제(`INVENTORY_MANAGE`) 가능 여부. 역할을 모르면 true — 서버 403 안내에 맡긴다 */
  canManage?: boolean;
}) {
  const path = lowStockApiPath(query);
  const [loaded, setLoaded] = useState<Loaded | null>(null);
  const [tick, setTick] = useState(0);
  const [open, setOpen] = useState<OpenPolicy | null>(null);
  const titleRef = useRef<HTMLHeadingElement>(null);

  useEffect(() => {
    let alive = true;
    apiFetch<unknown>(path).then(
      (raw) => {
        if (!alive) return;
        const data = parseLowStockList(raw);
        setLoaded(data ? { path, tick, kind: 'ok', data } : { path, tick, kind: 'failed' });
      },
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
  const refresh = useCallback(() => setTick((n) => n + 1), []);
  const data = current?.kind === 'ok' ? current.data : null;

  const closePolicy = () => {
    const skuId = open?.skuId;
    setOpen(null);
    // 닫으면 그 행의 버튼으로 포커스를 돌려준다. 저장으로 목록에서 빠져 버튼이 없으면 화면 제목으로 간다
    if (skuId)
      requestAnimationFrame(() =>
        (document.getElementById(lowStockPolicyButtonId(skuId)) ?? titleRef.current)?.focus(),
      );
  };

  return (
    <div className="flex max-w-5xl flex-col gap-6">
      <div className="flex flex-wrap items-end justify-between gap-4">
        <div>
          <h1 ref={titleRef} tabIndex={-1} className="text-xl font-semibold outline-none">
            품절 임박 SKU
          </h1>
          <p className="mt-1 max-w-prose text-sm text-muted-fg">
            기준 수량을 정해 둔 SKU 중 판매 가능 수량이 기준 이하인 SKU 입니다. 판매 속도에 맞춰
            기준을 자동으로 올리도록 한 옵션은 올라간 기준과 비교합니다. 판매 가능 수량이 적은
            순입니다.
          </p>
        </div>
        <Button variant="secondary" disabled={refreshing} onClick={refresh}>
          {refreshing ? '불러오는 중…' : '새로 고침'}
        </Button>
      </div>

      {open && (
        <LowStockPolicyPanel
          key={open.skuId}
          skuId={open.skuId}
          label={open.label}
          canManage={canManage}
          onClose={closePolicy}
          onChanged={refresh}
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
      {data && data.contents.length === 0 && (
        <p className="text-sm text-muted-fg">
          {data.totalElements > 0 ? (
            <>
              이 페이지에는 SKU 가 없습니다.{' '}
              <Link
                href={lowStockHref({ page: 0 })}
                className="text-fg underline underline-offset-4"
              >
                첫 페이지로
              </Link>
            </>
          ) : (
            <>
              지금 기준 이하인 SKU 가 없습니다. 기준을 정하지 않은 옵션은{' '}
              <Link href="/stocks" className="text-fg underline underline-offset-4">
                재고
              </Link>
              에서 상품을 고른 뒤 &quot;품절 임박 기준&quot; 으로 정할 수 있습니다.
            </>
          )}
        </p>
      )}
      {data && data.contents.length > 0 && (
        <>
          <p className="text-sm text-muted-fg">{`${formatCount.format(data.totalElements)}건`}</p>
          <LowStockTable
            rows={data.contents}
            canManage={canManage}
            openSkuId={open?.skuId ?? null}
            onOpenPolicy={(row) =>
              // 열린 행을 다시 누르면 닫는다
              open?.skuId === row.skuId
                ? closePolicy()
                : setOpen({
                    skuId: row.skuId,
                    label: `${row.productName} · ${lowStockOptionLabel(row)}`,
                  })
            }
          />
          {data.totalPages > 1 && (
            <nav aria-label="페이지" className="flex items-center gap-3 text-sm">
              <PageLink page={query.page - 1} disabled={query.page === 0}>
                이전
              </PageLink>
              <span>
                {query.page + 1} / {data.totalPages}
              </span>
              <PageLink page={query.page + 1} disabled={query.page + 1 >= data.totalPages}>
                다음
              </PageLink>
            </nav>
          )}
        </>
      )}
    </div>
  );
}

function PageLink({
  page,
  disabled,
  children,
}: {
  page: number;
  disabled: boolean;
  children: string;
}) {
  if (disabled)
    return (
      <span aria-disabled="true" className="text-muted-fg">
        {children}
      </span>
    );
  return (
    <Link
      href={lowStockHref({ page })}
      className="rounded-md bg-accent px-3 py-1.5 text-accent-fg hover:opacity-90"
    >
      {children}
    </Link>
  );
}
