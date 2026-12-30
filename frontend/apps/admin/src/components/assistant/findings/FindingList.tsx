'use client';

import { apiFetch, type PageResponse } from '@cf/api-client';
import { Button } from '@cf/ui';
import Link from 'next/link';
import { useEffect, useState } from 'react';
import { AccessNotice } from '@/components/AccessNotice';
import { accessDeniedOf, LOAD_FAILED, type AccessDenied } from '@/lib/api-errors';
import { explainableTypes } from '@/lib/assistant/findings/explanation';
import {
  findingSourceHref,
  findingsApiPath,
  findingsHref,
  hasFindingFilter,
  type FindingQuery,
} from '@/lib/assistant/findings/query';
import type { FindingItem } from '@/lib/assistant/findings/types';
import type { AdminReadPermission, OperatorRole } from '@/lib/auth/permissions';
import { FindingExplanation } from './FindingExplanation';
import { FindingFilters } from './FindingFilters';
import { FindingTable } from './FindingTable';

/** `reload` — 어느 다시 읽기의 응답인지. "다시 불러오기" 뒤 새 응답을 기다리는 중을 가른다 */
type Loaded =
  | { path: string; reload: number; kind: 'ok'; data: PageResponse<FindingItem> }
  | { path: string; reload: number; kind: 'failed' }
  | { path: string; reload: number; kind: 'denied'; denied: AccessDenied };

/**
 * 운영 비서 탐지 결과 목록(#224) — `GET /api/v1/admin/assistant/findings`. 조건은 주소(`query`)가 정본이다.
 * 탐지 결과 행 생성순(최근 생성 먼저)이라 닫혔다 다시 열린 결과는 원래 자리에 남는다 — 이번 회차 첫 탐지 시각을 함께 보인다.
 * 읽기 전용이고 처리는 원천 화면(링크)에서 한다. 자동으로 다시 읽지 않는다.
 * 볼 종류는 서버가 권한으로 거른다 — 모르는 · 권한 밖 · 꺼진 종류는 403 이 아니라 빈 목록이다.
 */
export function FindingList({
  query,
  permissions,
  role,
  explanationOperatorId = null,
}: {
  query: FindingQuery;
  /** 원천 링크를 거를 조회 권한 — 모르면 null(거르지 않는다) */
  permissions: readonly AdminReadPermission[] | null;
  role: OperatorRole | null;
  /** AI 설명을 요청할 수 있는 회원. 역할에 권한이 없거나 회원을 모르면 null 이고 구역을 두지 않는다 */
  explanationOperatorId?: string | null;
}) {
  const path = findingsApiPath(query);
  const [loaded, setLoaded] = useState<Loaded | null>(null);
  const [reload, setReload] = useState(0);

  // 상태는 응답 콜백에서만 바꾼다. 처음 읽는 중은 `loaded.path !== path` 로 그린다(늦게 온 이전 응답은 버린다)
  useEffect(() => {
    let alive = true;
    apiFetch<PageResponse<FindingItem>>(path).then(
      (data) => alive && setLoaded({ path, reload, kind: 'ok', data }),
      (cause: unknown) => {
        if (!alive) return;
        const kind = accessDeniedOf(cause);
        setLoaded(
          kind ? { path, reload, kind: 'denied', denied: kind } : { path, reload, kind: 'failed' },
        );
      },
    );
    return () => {
      alive = false;
    };
  }, [path, reload]);

  const current = loaded?.path === path ? loaded : null;
  const refreshing = current !== null && current.reload !== reload;
  const closed = query.status !== 'OPEN';

  return (
    <div className="flex max-w-6xl flex-col gap-6">
      <div>
        <h1 className="text-xl font-semibold">탐지 결과</h1>
        <p className="mt-1 text-sm text-muted-fg">
          AI 운영 비서가 찾은 확인이 필요한 업무입니다. 조회 권한이 있는 종류만 보입니다. 처리는
          열기를 눌러 해당 업무 화면에서 합니다.
        </p>
        <p className="mt-1 text-sm text-muted-fg">
          탐지 결과가 처음 만들어진 순서(최근 먼저)로 보여 줍니다. 닫혔다 다시 열린 결과는 원래
          자리에 있으니 이번 회차 첫 탐지 시각을 함께 확인하세요. 자동으로 새로 고치지 않습니다.
        </p>
      </div>

      <FindingFilters key={findingsHref(query)} query={query} />

      {explanationOperatorId !== null && (
        // 계정이 바뀌면 앞 계정의 설명과 보관한 시도를 버린다.
        <FindingExplanation
          key={explanationOperatorId}
          operatorId={explanationOperatorId}
          types={explainableTypes(permissions)}
          listType={query.type}
          returnTo={findingsHref(query)}
        />
      )}

      {!current && <p className="text-sm text-muted-fg">불러오는 중…</p>}
      {current?.kind === 'denied' && <AccessNotice denied={current.denied} />}
      {current?.kind === 'failed' && (
        <div role="alert" className="flex items-center gap-4">
          <p className="text-sm text-danger">{LOAD_FAILED}</p>
          <Button variant="secondary" disabled={refreshing} onClick={() => setReload((n) => n + 1)}>
            다시 불러오기
          </Button>
        </div>
      )}
      {current?.kind === 'ok' &&
        current.data.contents.length === 0 &&
        (current.data.totalElements > 0 ? (
          <p className="text-sm text-muted-fg">
            이 페이지에는 탐지 결과가 없습니다.{' '}
            <Link
              href={findingsHref({ ...query, page: 0 })}
              className="text-fg underline underline-offset-4"
            >
              첫 페이지로
            </Link>
          </p>
        ) : (
          <p className="text-sm text-muted-fg">
            {hasFindingFilter(query)
              ? '조건에 맞는 탐지 결과가 없습니다.'
              : '지금 확인할 탐지 결과가 없습니다.'}
          </p>
        ))}
      {current?.kind === 'ok' && current.data.contents.length > 0 && (
        <>
          <p className="text-sm text-muted-fg" aria-live="polite">
            {current.data.totalElements}건
          </p>
          <FindingTable
            closed={closed}
            rows={current.data.contents.map((item) => ({
              item,
              sourceHref: findingSourceHref(item.linkPath, permissions, role),
            }))}
          />
          {current.data.totalPages > 1 && (
            <nav aria-label="페이지" className="flex items-center gap-3 text-sm">
              <PageLink query={query} page={query.page - 1} disabled={query.page === 0}>
                이전
              </PageLink>
              <span>
                {query.page + 1} / {current.data.totalPages}
              </span>
              <PageLink
                query={query}
                page={query.page + 1}
                disabled={query.page + 1 >= current.data.totalPages}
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

function PageLink({
  query,
  page,
  disabled,
  children,
}: {
  query: FindingQuery;
  page: number;
  disabled: boolean;
  children: string;
}) {
  if (disabled) return <span className="text-muted-fg">{children}</span>;
  return (
    <Link
      href={findingsHref({ ...query, page })}
      className="rounded-md bg-accent px-3 py-1.5 text-accent-fg hover:opacity-90"
    >
      {children}
    </Link>
  );
}
