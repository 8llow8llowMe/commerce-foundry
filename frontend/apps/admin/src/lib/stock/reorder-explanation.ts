import { ApiError, apiFetch } from '@cf/api-client';
import { FORBIDDEN_INLINE } from '@/lib/api-errors';
import { canManageInventory, permissionsOf, type OperatorRole } from '@/lib/auth/permissions';
import { isJobId } from '@/lib/job/detail';
import { isLongId } from '@/lib/product/query';
import { REORDER_SUGGESTIONS_PATH } from './reorder';

export const REORDER_EXPLANATION_PATH = `${REORDER_SUGGESTIONS_PATH}/explanations`;
export const REORDER_EXPLANATION_OPERATOR_HEADER = 'x-cf-reorder-explanation-operator';
export const REORDER_EXPLANATION_SESSION_CHANGED = 'BFF_REORDER_EXPLANATION_SESSION_CHANGED';

export function reorderExplanationOperator(role: OperatorRole | null, operatorId: string | null) {
  return operatorId &&
    isLongId(operatorId) &&
    canManageInventory(role) === true &&
    permissionsOf(role)?.includes('INVENTORY_READ')
    ? operatorId
    : null;
}

export type ReorderExplanationRequest = { skuId: string; calculatedAt: string };

export async function requestReorderExplanation(
  { skuId, calculatedAt }: ReorderExplanationRequest,
  operatorId: string,
  signal: AbortSignal,
): Promise<string> {
  let status = 0;
  const receipt = await apiFetch<{ jobId?: unknown } | null>(
    REORDER_EXPLANATION_PATH,
    {
      method: 'POST',
      json: { skuId, calculatedAt },
      headers: { [REORDER_EXPLANATION_OPERATOR_HEADER]: operatorId },
      signal,
    },
    async (input, init) => {
      const response = await fetch(input, init);
      status = response.status;
      return response;
    },
  );
  if (status === 202 && typeof receipt?.jobId === 'string' && isJobId(receipt.jobId)) {
    return receipt.jobId;
  }
  throw new ApiError('invalidResponse', status, null, null);
}

type ExplanationFailure = {
  kind: 'refresh' | 'session' | 'blocked' | 'retry' | 'unknown';
  message: string;
};

export function reorderExplanationFailure(cause: unknown): ExplanationFailure {
  if (cause instanceof ApiError) {
    if (cause.status === 409 && cause.code === 'STOCK_REORDER_006') {
      return {
        kind: 'refresh',
        message: '이 추천으로 설명을 요청할 수 없습니다. 최신 추천을 확인한 뒤 다시 요청해 주세요.',
      };
    }
    if (cause.status === 404 && cause.code === 'STOCK_REORDER_004') {
      return { kind: 'refresh', message: '추천을 찾을 수 없습니다. 최신 목록을 확인해 주세요.' };
    }
    if (cause.status === 401) {
      return {
        kind: 'session',
        message: '현재 로그인 계정을 확인한 뒤 재주문 추천 화면을 다시 열어 주세요.',
      };
    }
    if (cause.status === 403) return { kind: 'blocked', message: FORBIDDEN_INLINE };
    if (cause.status === 503 && cause.code === 'STOCK_REORDER_007') {
      return {
        kind: 'retry',
        message: '지금은 설명을 요청할 수 없습니다. 잠시 후 다시 시도해 주세요.',
      };
    }
  }
  return {
    kind: 'unknown',
    message: '요청 접수 여부를 확인할 수 없습니다. 작업 목록에서 확인해 주세요.',
  };
}
