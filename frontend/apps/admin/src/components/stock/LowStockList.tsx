'use client';

import { apiFetch, type PageResponse } from '@cf/api-client';
import { Button } from '@cf/ui';
import Link from 'next/link';
import { useEffect, useState } from 'react';
import { AccessNotice } from '@/components/AccessNotice';
import { accessDeniedOf, LOAD_FAILED, type AccessDenied } from '@/lib/api-errors';
import {
  lowStockApiPath,
  lowStockHref,
  parseLowStockList,
  type LowStockItem,
  type LowStockQuery,
} from '@/lib/stock/low';
import { LowStockTable } from './LowStockTable';

const formatCount = new Intl.NumberFormat('ko-KR');

type Loaded =
  | { path: string; tick: number; kind: 'ok'; data: PageResponse<LowStockItem> }
  | { path: string; tick: number; kind: 'failed' }
  | { path: string; tick: number; kind: 'denied'; denied: AccessDenied };

/**
 * 어드민 품절 임박 SKU(#225). 읽기 전용이다. 페이지는 주소가 정본이다.
 * 기준 수량을 정하는 화면은 아직 없어 빈 목록 안내에도 그 방법은 적지 않는다.
 */
export function LowStockList({ query }: { query: LowStockQuery }) {
  const path = lowStockApiPath(query);
  const [loaded, setLoaded] = useState<Loaded | null>(null);
  const [tick, setTick] = useState(0);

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
  const refresh = () => setTick((n) => n + 1);
  const data = current?.kind === 'ok' ? current.data : null;

  return (
    <div className="flex max-w-5xl flex-col gap-6">
      <div className="flex flex-wrap items-end justify-between gap-4">
        <div>
          <h1 className="text-xl font-semibold">품절 임박 SKU</h1>
          <p className="mt-1 max-w-prose text-sm text-muted-fg">
            기준 수량을 정해 둔 SKU 중 판매 가능 수량이 기준 이하인 SKU 입니다. 판매 가능 수량이
            적은 순입니다.
          </p>
        </div>
        <Button variant="secondary" disabled={refreshing} onClick={refresh}>
          {refreshing ? '불러오는 중…' : '새로 고침'}
        </Button>
      </div>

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
            '지금 기준 이하인 SKU 가 없습니다.'
          )}
        </p>
      )}
      {data && data.contents.length > 0 && (
        <>
          <p className="text-sm text-muted-fg">{`${formatCount.format(data.totalElements)}건`}</p>
          <LowStockTable rows={data.contents} />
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
