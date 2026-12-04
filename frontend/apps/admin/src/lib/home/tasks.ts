import { accessDeniedOf } from '@/lib/api-errors';
import { canAccessPath, permissionsOf, type OperatorRole } from '@/lib/auth/permissions';
import { DEFAULT_QUERY, isDate, ordersApiPath, ordersHref } from '@/lib/order/query';
import { DEFAULT_REORDER_QUERY, reorderApiPath, reorderHref } from '@/lib/stock/reorder';
import { STOCKS_PATH } from '@/lib/stock/types';
import {
  conversationListHref,
  conversationListPath,
  type ConversationQuery,
} from '@/lib/support/conversations';
import { homeRequestInit, sizeOnePath, totalElementsOf, type HomeLoad } from './request';

const PAYMENT_QUERY = { ...DEFAULT_QUERY, status: 'PAID' } as const;
const PREPARING_QUERY = { ...DEFAULT_QUERY, status: 'PREPARING' } as const;
const HANDOFF_QUERY: ConversationQuery = { status: 'WAITING_AGENT', mine: false, page: 0 };
const REORDER_QUERY = { ...DEFAULT_REORDER_QUERY, status: 'REORDER_NOW' } as const;

/** 품절 임박 SKU(BE `StockAlertAdminController#getLowStocks`, `INVENTORY_READ`) — 어드민에 이 목록 화면은 아직 없다 */
const LOW_STOCK_API_PATH = `${STOCKS_PATH}/low?page=0&size=1`;

type TaskDefinition = {
  id: 'paid' | 'preparing' | 'handoff' | 'reorder' | 'lowStock';
  title: string;
  /** 제목만으로 다른 카드와 헷갈릴 때 붙이는 한 줄 */
  description: string | null;
  /** 처리 화면. 없으면 링크 없이 건수만 보인다 */
  href: string | null;
  /** 권한을 가를 화면 경로(`ROUTE_PERMISSIONS`) */
  accessPath: string;
  apiPath: string;
  /** 건수 단위 */
  unit: '건' | '개';
  /** 링크가 없는 이유처럼 건수 아래에 늘 붙이는 안내 */
  note: string | null;
};

const TASKS: readonly TaskDefinition[] = [
  {
    id: 'paid',
    title: '결제 완료 주문',
    href: ordersHref(PAYMENT_QUERY),
    accessPath: '/orders',
    apiPath: ordersApiPath(PAYMENT_QUERY),
    unit: '건',
    description: null,
    note: null,
  },
  {
    id: 'preparing',
    title: '상품 준비 중 주문',
    href: ordersHref(PREPARING_QUERY),
    accessPath: '/orders',
    apiPath: ordersApiPath(PREPARING_QUERY),
    unit: '건',
    description: null,
    note: null,
  },
  {
    id: 'handoff',
    title: '상담 이관 대기',
    href: conversationListHref(HANDOFF_QUERY),
    accessPath: '/support/conversations',
    apiPath: conversationListPath(HANDOFF_QUERY),
    unit: '건',
    description: null,
    note: null,
  },
  {
    id: 'reorder',
    title: '지금 주문이 필요한 SKU',
    description: '최근 판매량과 납기로 계산한 재주문 추천입니다.',
    href: reorderHref(REORDER_QUERY),
    accessPath: '/stocks/reorder-suggestions',
    apiPath: reorderApiPath(REORDER_QUERY),
    unit: '개',
    note: null,
  },
  {
    id: 'lowStock',
    title: '품절 임박 SKU',
    description: '기준 수량을 정해 둔 SKU 중 판매 가능 수량이 기준 이하인 SKU 입니다.',
    href: null,
    accessPath: '/stocks',
    apiPath: LOW_STOCK_API_PATH,
    unit: '개',
    note: '어느 SKU 인지 보여 주는 목록 화면은 아직 없습니다.',
  },
];

type TaskState =
  | { kind: 'ready'; count: number }
  | { kind: 'forbidden' | 'unauthorized' | 'notCalculated' | 'stale' | 'error' };

export type HomeTask = Pick<TaskDefinition, 'id' | 'title' | 'description' | 'unit' | 'note'> & {
  href: string | null;
  state: TaskState;
};

const ISO_OFFSET = /(?:Z|[+-]\d{2}:\d{2})$/;

function pageCount(value: unknown): TaskState {
  const count = totalElementsOf(value);
  return count === null ? { kind: 'error' } : { kind: 'ready', count };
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

async function loadCount(task: TaskDefinition, load: HomeLoad): Promise<TaskState> {
  try {
    const data = await load(sizeOnePath(task.apiPath), homeRequestInit());
    return task.id === 'reorder' ? reorderCount(data) : pageCount(data);
  } catch (cause) {
    return { kind: accessDeniedOf(cause) ?? 'error' };
  }
}

/** 권한이 있는 업무를 병렬로 읽고, 목록 대신 대시보드에 표시할 건수와 상태만 돌려준다. */
export async function loadHomeTasks(
  role: OperatorRole | null,
  load: HomeLoad,
): Promise<HomeTask[]> {
  const permissions = permissionsOf(role);
  return Promise.all(
    TASKS.map(async (task): Promise<HomeTask> => {
      const state = canAccessPath(permissions, task.accessPath, role)
        ? await loadCount(task, load)
        : { kind: 'forbidden' as const };
      return {
        id: task.id,
        title: task.title,
        description: task.description,
        unit: task.unit,
        note: task.note,
        href: state.kind === 'forbidden' || state.kind === 'unauthorized' ? null : task.href,
        state,
      };
    }),
  );
}
