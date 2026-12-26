import type { PageResponse } from '@cf/api-client';
import { accessDeniedOf } from '@/lib/api-errors';
import { DEFAULT_FINDING_QUERY, findingsHref } from '@/lib/assistant/findings/query';
import { canAccessPath, permissionsOf, type OperatorRole } from '@/lib/auth/permissions';
import { isJobId } from '@/lib/job/detail';
import { consolePathOf } from '@/lib/notification/link';
import {
  ADMIN_NOTIFICATIONS_PATH,
  isNotificationItem,
  type NotificationItem,
} from '@/lib/notification/types';
import { DEFAULT_QUERY as DEFAULT_PAYMENT_QUERY, paymentsHref } from '@/lib/payment/query';
import { REFUND_RECONCILIATIONS_ROUTE } from '@/lib/payment/refund-reconciliation';
import { isLongId } from '@/lib/product/query';

const PAGE_SIZE = 10;
const TIMEOUT_MS = 5_000;
// 홈에서는 이 종류의 시스템 알림을 대표 관리자에게 표시한다.
const REPRESENTATIVE_KINDS = new Set(['ANOMALY', 'LOW_STOCK', 'CS_HANDOFF', 'REPORT_READY']);
const LIST_ROUTES = new Set([
  '/payments',
  REFUND_RECONCILIATIONS_ROUTE,
  '/claims',
  '/jobs',
  '/stocks',
  '/support/conversations',
]);
/**
 * 조건까지 그대로 여는 링크. 홈은 알림이 준 쿼리 · 해시를 떼고 여는데, 여기 적은 주소와 글자까지 같을 때만 남긴다.
 * 셋 다 대상을 거른 목록이 확인 화면이다 — BE `PaymentFailureSpikeFindingProcessor` · `HighValueOrderFindingProcessor` ·
 * `SharedShippingAddressFindingProcessor` 의 `LINK_PATH` 에서 `/admin` 을 뗀 값과 같다.
 */
const FILTERED_LINKS = new Set([
  paymentsHref({ ...DEFAULT_PAYMENT_QUERY, status: 'FAILED' }),
  findingsHref({ ...DEFAULT_FINDING_QUERY, type: 'HIGH_VALUE_ORDER' }),
  findingsHref({ ...DEFAULT_FINDING_QUERY, type: 'SHARED_SHIPPING_ADDRESS' }),
]);
const ISO_TIME = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?(?:Z|[+-]\d{2}:\d{2})$/;

type Label = { code: string; name: string };

export type HomeAlert = {
  id: string;
  title: string;
  kind: Label;
  severity: Label;
  createdAt: string;
  href: string | null;
};

export type HomeAlertsSnapshot =
  | { kind: 'ready'; alerts: HomeAlert[]; canViewAnomalies: boolean }
  | { kind: 'unknownRole' }
  | { kind: 'unauthorized' }
  | { kind: 'forbidden' }
  | { kind: 'error' };

type Load = (path: string, init: RequestInit) => Promise<unknown>;

function validItem(item: unknown): item is NotificationItem {
  return (
    isNotificationItem(item) &&
    isLongId(item.notificationId) &&
    item.title.trim() !== '' &&
    ISO_TIME.test(item.createdAt) &&
    Number.isFinite(Date.parse(item.createdAt))
  );
}

function isCount(value: unknown): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0;
}

function isAlertPage(value: unknown): value is PageResponse<NotificationItem> {
  if (value === null || typeof value !== 'object') return false;
  const { contents, page, size, totalElements, totalPages } = value as Partial<
    PageResponse<unknown>
  >;
  return (
    page === 0 &&
    size === PAGE_SIZE &&
    Array.isArray(contents) &&
    contents.length <= PAGE_SIZE &&
    isCount(totalElements) &&
    totalElements >= contents.length &&
    isCount(totalPages) &&
    contents.every(validItem)
  );
}

const pathnameOf = (path: string) => path.split(/[?#]/, 1)[0] ?? path;

function visibleHref(path: string | null, representative: boolean): string | null {
  if (!path) return null;
  if (FILTERED_LINKS.has(path)) return path;
  const pathname = pathnameOf(path);
  if (LIST_ROUTES.has(pathname)) return pathname;
  const jobId = /^\/jobs\/([^/]+)$/.exec(pathname)?.[1];
  // 작업 종류를 알 수 없어 상세는 대표에게만 연결한다. 조회 가능한 운영자는 목록으로 간다.
  if (jobId && isJobId(jobId)) return representative ? pathname : '/jobs';
  const conversationId = /^\/support\/conversations\/([^/]+)$/.exec(pathname)?.[1];
  return conversationId && isLongId(conversationId) ? pathname : null;
}

export async function loadHomeAlerts(
  role: OperatorRole | null,
  load: Load,
): Promise<HomeAlertsSnapshot> {
  if (role === null) return { kind: 'unknownRole' };

  try {
    const response = await load(`${ADMIN_NOTIFICATIONS_PATH}?page=0&size=${PAGE_SIZE}`, {
      cache: 'no-store',
      signal: AbortSignal.timeout(TIMEOUT_MS),
    });
    if (!isAlertPage(response)) return { kind: 'error' };

    const permissions = permissionsOf(role);
    const representative = role === 'ADMIN' || role === 'OWNER';
    const alerts: HomeAlert[] = [];
    // 수신함이 주는 최신순을 유지한다. 시스템 알림은 현재 역할을 확인해 강등된 운영자의 옛 알림을 가린다.
    for (const item of response.contents) {
      if (!representative && REPRESENTATIVE_KINDS.has(item.kind.code)) continue;
      const path = consolePathOf(item.linkPath);
      if (path && !canAccessPath(permissions, pathnameOf(path), role)) continue;
      alerts.push({
        id: item.notificationId,
        title: item.title,
        kind: { code: item.kind.code, name: item.kind.name },
        severity: { code: item.severity.code, name: item.severity.name },
        createdAt: item.createdAt,
        href: visibleHref(path, representative),
      });
    }
    return { kind: 'ready', alerts, canViewAnomalies: representative };
  } catch (cause) {
    return { kind: accessDeniedOf(cause) ?? 'error' };
  }
}
