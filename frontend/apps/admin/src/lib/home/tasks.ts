import { accessDeniedOf } from '@/lib/api-errors';
import {
  DEFAULT_FINDING_QUERY,
  findingsApiPath,
  findingsHref,
} from '@/lib/assistant/findings/query';
import { FINDINGS_ROUTE } from '@/lib/assistant/findings/types';
import { canAccessPath, permissionsOf, type OperatorRole } from '@/lib/auth/permissions';
import { DEFAULT_QUERY, isDate, ordersApiPath, ordersHref } from '@/lib/order/query';
import { DEFAULT_LOW_QUERY, LOW_STOCK_HREF, lowStockApiPath } from '@/lib/stock/low';
import { DEFAULT_REORDER_QUERY, reorderApiPath, reorderHref } from '@/lib/stock/reorder';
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

/** 품절 임박 SKU(BE `StockAlertAdminController#getLowStocks`, `INVENTORY_READ`) */
const LOW_STOCK_API_PATH = lowStockApiPath(DEFAULT_LOW_QUERY);

type TaskDefinition = {
  id: 'paid' | 'preparing' | 'handoff' | 'reorder' | 'lowStock' | 'findings';
  title: string;
  /** 운영자가 왜 확인해야 하는지 알려 주는 한 줄 */
  description: string;
  /** 처리 화면. 없으면 링크 없이 건수만 보인다 */
  href: string | null;
  /** 권한을 가를 화면 경로(`ROUTE_PERMISSIONS`) */
  accessPath: string;
  apiPath: string;
  /** 건수 단위 */
  unit: '건' | '개';
};

const TASKS: readonly TaskDefinition[] = [
  {
    id: 'paid',
    title: '결제 완료 주문',
    href: ordersHref(PAYMENT_QUERY),
    accessPath: '/orders',
    apiPath: ordersApiPath(PAYMENT_QUERY),
    unit: '건',
    description: '결제가 끝나 제작 또는 상품 준비를 시작해야 하는 주문입니다.',
  },
  {
    id: 'preparing',
    title: '상품 준비 중 주문',
    href: ordersHref(PREPARING_QUERY),
    accessPath: '/orders',
    apiPath: ordersApiPath(PREPARING_QUERY),
    unit: '건',
    description: '준비를 마치면 송장을 등록하고 출고해야 하는 주문입니다.',
  },
  {
    id: 'handoff',
    title: '상담 이관 대기',
    href: conversationListHref(HANDOFF_QUERY),
    accessPath: '/support/conversations',
    apiPath: conversationListPath(HANDOFF_QUERY),
    unit: '건',
    description: '고객이 상담원 연결을 기다리고 있는 상담입니다.',
  },
  {
    id: 'reorder',
    title: '지금 주문이 필요한 SKU',
    description: '최근 판매량과 납기로 계산한 재주문 추천입니다.',
    href: reorderHref(REORDER_QUERY),
    accessPath: '/stocks/reorder-suggestions',
    apiPath: reorderApiPath(REORDER_QUERY),
    unit: '개',
  },
  {
    id: 'lowStock',
    title: '품절 임박 SKU',
    description: '기준 수량을 정해 둔 SKU 중 판매 가능 수량이 기준 이하인 SKU 입니다.',
    href: LOW_STOCK_HREF,
    accessPath: '/stocks',
    apiPath: LOW_STOCK_API_PATH,
    unit: '개',
  },
  {
    // 출고 · 주문 · 정산 조회 중 하나면 부른다(any-of). 볼 종류는 서버가 권한으로 거른다 — 보이는 종류가 없으면 0건이다
    id: 'findings',
    title: '확인할 탐지 결과',
    description: 'AI 운영 비서가 찾은 출고 지연 주문 · 미처리 반품 등 확인이 필요한 업무입니다.',
    href: findingsHref(DEFAULT_FINDING_QUERY),
    accessPath: FINDINGS_ROUTE,
    apiPath: findingsApiPath(DEFAULT_FINDING_QUERY),
    unit: '건',
  },
];

type TaskState =
  | { kind: 'ready'; count: number }
  | { kind: 'forbidden' | 'unauthorized' | 'notCalculated' | 'stale' | 'error' };

export type HomeTask = Pick<TaskDefinition, 'id' | 'title' | 'description' | 'unit'> & {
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
        href: state.kind === 'forbidden' || state.kind === 'unauthorized' ? null : task.href,
        state,
      };
    }),
  );
}
