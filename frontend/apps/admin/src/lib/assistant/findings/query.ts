import { canAccessPath, type AdminReadPermission, type OperatorRole } from '@/lib/auth/permissions';
import { consolePathOf } from '@/lib/notification/link';
import {
  ADMIN_FINDINGS_PATH,
  FINDING_STATUSES,
  FINDING_TYPES,
  FINDINGS_ROUTE,
  type FindingStatusCode,
  type FindingTypeCode,
} from './types';

/** 서버 기본값과 같다(1~100) */
export const PAGE_SIZE = 20;

/** 화면 조건. 상태는 늘 하나(기본 OPEN), 종류 null 은 "전체"(서버에 보내지 않는다) */
export type FindingQuery = {
  status: FindingStatusCode;
  type: FindingTypeCode | null;
  page: number;
};

export const DEFAULT_FINDING_QUERY: FindingQuery = { status: 'OPEN', type: null, page: 0 };

type SearchParams = Record<string, string | string[] | undefined>;

const first = (value: string | string[] | undefined) => (Array.isArray(value) ? value[0] : value);

/**
 * 주소(query string) → 조건. 허용 값만 받고 나머지는 기본값으로 본다 — 손으로 고친 주소가 400 이 되지 않게.
 * 페이지는 숫자 글자 6자리까지만 받는다(page × 20 이 서버 상한 `ASSISTANT_FINDING_101` 을 넘지 않는다).
 */
export function parseFindingQuery(params: SearchParams): FindingQuery {
  const status = first(params.status);
  const type = first(params.type);
  const page = first(params.page);
  return {
    status: FINDING_STATUSES.find((item) => item === status) ?? 'OPEN',
    type: FINDING_TYPES.find((item) => item === type) ?? null,
    page: page && /^\d{1,6}$/.test(page) ? Number(page) : 0,
  };
}

/** 조건 → 주소 파라미터. 기본값(OPEN · 전체 · 첫 페이지)은 빼서 주소를 짧게 둔다 */
function queryParams(query: FindingQuery): URLSearchParams {
  const params = new URLSearchParams();
  if (query.status !== 'OPEN') params.set('status', query.status);
  if (query.type) params.set('type', query.type);
  if (query.page > 0) params.set('page', String(query.page));
  return params;
}

/** 화면 주소 */
export function findingsHref(query: FindingQuery): string {
  const search = queryParams(query).toString();
  return search ? `${FINDINGS_ROUTE}?${search}` : FINDINGS_ROUTE;
}

/** BFF 경로. 상태 · 페이지 · 크기는 늘 보낸다(서버 기본값에 기대지 않는다) */
export function findingsApiPath(query: FindingQuery): string {
  const params = new URLSearchParams({ status: query.status });
  if (query.type) params.set('type', query.type);
  params.set('page', String(query.page));
  params.set('size', String(PAGE_SIZE));
  return `${ADMIN_FINDINGS_PATH}?${params.toString()}`;
}

/** 기본값이 아닌 조건(페이지 제외)이 있는지 — "조건 초기화" 를 보일지 */
export function hasFindingFilter(query: FindingQuery): boolean {
  return query.status !== 'OPEN' || query.type !== null;
}

/**
 * 원천 링크 — 서버 `linkPath`(`/admin/...`, 쿼리 허용)를 콘솔 경로로 바꾼다(`consolePathOf`). 쓸 수 없거나 null 이면 null.
 * 지금 역할로 그 화면에 들어갈 수 없으면(예: 결제 목록 — SETTLEMENT_READ) 링크를 두지 않는다. 권한을 모르면(null) 그대로 둔다.
 */
export function findingSourceHref(
  linkPath: string | null,
  permissions: readonly AdminReadPermission[] | null,
  role: OperatorRole | null,
): string | null {
  const path = consolePathOf(linkPath);
  if (path === null) return null;
  const pathname = path.split(/[?#]/, 1)[0] ?? path;
  return canAccessPath(permissions, pathname, role) ? path : null;
}
