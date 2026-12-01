import { accessDeniedOf } from '@/lib/api-errors';
import { canAccessPath, permissionsOf, type OperatorRole } from '@/lib/auth/permissions';
import { DEFAULT_QUERY, isDate, ordersApiPath, ordersHref } from '@/lib/order/query';
import { DEFAULT_REORDER_QUERY, reorderApiPath, reorderHref } from '@/lib/stock/reorder';
import {
  conversationListHref,
  conversationListPath,
  type ConversationQuery,
} from '@/lib/support/conversations';

const PAYMENT_QUERY = { ...DEFAULT_QUERY, status: 'PAID' } as const;
const PREPARING_QUERY = { ...DEFAULT_QUERY, status: 'PREPARING' } as const;
const HANDOFF_QUERY: ConversationQuery = { status: 'WAITING_AGENT', mine: false, page: 0 };
const REORDER_QUERY = { ...DEFAULT_REORDER_QUERY, status: 'REORDER_NOW' } as const;

const TASKS = [
  {
    id: 'paid',
    title: '결제 완료 주문',
    href: ordersHref(PAYMENT_QUERY),
    apiPath: ordersApiPath(PAYMENT_QUERY),
  },
  {
    id: 'preparing',
    title: '상품 준비 중 주문',
    href: ordersHref(PREPARING_QUERY),
    apiPath: ordersApiPath(PREPARING_QUERY),
  },
  {
    id: 'handoff',
    title: '상담 이관 대기',
    href: conversationListHref(HANDOFF_QUERY),
    apiPath: conversationListPath(HANDOFF_QUERY),
  },
  {
    id: 'reorder',
    title: '지금 주문이 필요한 SKU',
    href: reorderHref(REORDER_QUERY),
    apiPath: reorderApiPath(REORDER_QUERY),
  },
] as const;

type Task = (typeof TASKS)[number];
type TaskState =
  | { kind: 'ready'; count: number }
  | { kind: 'forbidden' | 'unauthorized' | 'notCalculated' | 'stale' | 'error' };

export type HomeTask = {
  id: Task['id'];
  title: string;
  href: string | null;
  state: TaskState;
};

type Load = (path: string, init: RequestInit) => Promise<unknown>;

const COUNT_TIMEOUT_MS = 5_000;
const ISO_OFFSET = /(?:Z|[+-]\d{2}:\d{2})$/;

function countPath(apiPath: string): string {
  const [pathname, search] = apiPath.split('?');
  const params = new URLSearchParams(search);
  params.set('size', '1');
  return `${pathname}?${params}`;
}

function pageCount(value: unknown): TaskState {
  if (value === null || typeof value !== 'object' || !('totalElements' in value)) {
    return { kind: 'error' };
  }
  const count = value.totalElements;
  if (typeof count !== 'number' || !Number.isSafeInteger(count) || count < 0) {
    return { kind: 'error' };
  }
  return { kind: 'ready', count };
}

function reorderCount(value: unknown): TaskState {
  if (
    value === null ||
    typeof value !== 'object' ||
    !('calculatedAt' in value) ||
    !('stale' in value) ||
    typeof value.stale !== 'boolean'
  ) {
    return { kind: 'error' };
  }

  const at = value.calculatedAt;
  if (at === null) return { kind: 'notCalculated' };
  if (
    typeof at !== 'string' ||
    at[10] !== 'T' ||
    !ISO_OFFSET.test(at) ||
    !isDate(at.slice(0, 10)) ||
    Number.isNaN(Date.parse(at))
  ) {
    return { kind: 'error' };
  }
  if (value.stale) return { kind: 'stale' };
  return pageCount('suggestions' in value ? value.suggestions : null);
}

async function loadCount(task: Task, load: Load): Promise<TaskState> {
  try {
    const data = await load(countPath(task.apiPath), {
      cache: 'no-store',
      signal: AbortSignal.timeout(COUNT_TIMEOUT_MS),
    });
    return task.id === 'reorder' ? reorderCount(data) : pageCount(data);
  } catch (cause) {
    return { kind: accessDeniedOf(cause) ?? 'error' };
  }
}

/** 권한이 있는 업무를 병렬로 읽고, 목록 대신 대시보드에 표시할 건수와 상태만 돌려준다. */
export async function loadHomeTasks(role: OperatorRole | null, load: Load): Promise<HomeTask[]> {
  const permissions = permissionsOf(role);
  return Promise.all(
    TASKS.map(async (task): Promise<HomeTask> => {
      const pathname = task.href.replace(/\?.*$/, '');
      const state = canAccessPath(permissions, pathname, role)
        ? await loadCount(task, load)
        : { kind: 'forbidden' as const };
      return {
        id: task.id,
        title: task.title,
        href: state.kind === 'forbidden' || state.kind === 'unauthorized' ? null : task.href,
        state,
      };
    }),
  );
}
