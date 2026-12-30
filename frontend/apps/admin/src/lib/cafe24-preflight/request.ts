import { ApiError, apiFetch } from '@cf/api-client';
import { FORBIDDEN_INLINE } from '@/lib/api-errors';
import {
  isPreflightJobId,
  PREFLIGHT_OPERATOR_HEADER,
  PREFLIGHT_REGISTRATION_PATH,
  PREFLIGHT_SESSION_CHANGED,
  type PreflightEncoding,
} from './contract';

type PreflightInput = (
  | { sourceId: string; files?: never }
  | { sourceId?: never; files: { productSourceId: string; skuSourceId: string } }
) & { encoding: PreflightEncoding };

export type PreflightAttempt = { input: PreflightInput; key: string };

export async function registerPreflight(
  { input, key }: PreflightAttempt,
  operatorId: string,
): Promise<string> {
  let status = 0;
  const data = await apiFetch<{ jobId?: unknown } | null>(
    PREFLIGHT_REGISTRATION_PATH,
    {
      method: 'POST',
      json: input,
      idempotencyKey: key,
      headers: { [PREFLIGHT_OPERATOR_HEADER]: operatorId },
    },
    async (input, init) => {
      const response = await fetch(input, init);
      status = response.status;
      return response;
    },
  );
  if (status !== 202 || !isPreflightJobId(data?.jobId)) {
    throw new ApiError('invalidResponse', status, null, null);
  }
  return data.jobId;
}

function isServiceError(cause: unknown): cause is ApiError {
  return cause instanceof ApiError && cause.kind !== 'invalidResponse';
}

function accessIssue(cause: ApiError): string | undefined {
  if (cause.status === 401) {
    return cause.code === PREFLIGHT_SESSION_CHANGED
      ? '로그인 계정이 바뀌었습니다. 현재 계정에서 화면을 다시 열어 주세요.'
      : '로그인이 만료되었습니다. 다시 로그인해 주세요.';
  }
  if (cause.status === 403) return FORBIDDEN_INLINE;
}

export type LimitedRequest =
  { kind: 'limited'; waitMs: number } | { kind: 'blocked'; message: string };

export function retryAfter(cause: ApiError): LimitedRequest {
  const waitMs = Math.max(1, cause.retryAfterSec ?? 3) * 1000;
  return waitMs <= 2_147_483_647
    ? { kind: 'limited', waitMs }
    : { kind: 'blocked', message: '요청 한도가 풀린 뒤 이 화면을 다시 열어 주세요.' };
}

type RegistrationIssue = { kind: 'error' | 'unknown'; message: string } | LimitedRequest;

export const UNKNOWN_REGISTRATION = '사전 검증 작업의 접수 여부를 확인할 수 없습니다.';

export function registrationIssue(cause: unknown): RegistrationIssue {
  if (isServiceError(cause)) {
    const access = accessIssue(cause);
    if (access) return { kind: 'blocked', message: access };
    switch (cause.status) {
      case 400:
        return {
          kind: 'error',
          message:
            cause.code === 'MIGRATION_007'
              ? '준비된 CSV 파일의 크기는 1바이트 이상 1 MiB 이하여야 합니다.'
              : '입력 ID와 CSV 인코딩을 확인해 주세요.',
        };
      case 404:
        return { kind: 'error', message: '준비된 입력 파일을 찾을 수 없습니다.' };
      case 409:
        return {
          kind: 'error',
          message: '등록 요청이 충돌했습니다. 사전 검증 작업 목록을 확인해 주세요.',
        };
      case 410:
        return { kind: 'error', message: '준비된 입력 파일의 사용 기간이 지났습니다.' };
      case 429:
        return retryAfter(cause);
      case 503:
        return {
          kind: 'unknown',
          message: `사전 검증 서비스에 일시적인 문제가 있습니다. ${UNKNOWN_REGISTRATION}`,
        };
    }
  }
  return { kind: 'unknown', message: UNKNOWN_REGISTRATION };
}

export function downloadIssue(
  cause: unknown,
  resultName = '사전 검증 결과',
): { kind: 'error' | 'expired'; message: string } | LimitedRequest {
  if (isServiceError(cause)) {
    const access = accessIssue(cause);
    if (access) return { kind: 'blocked', message: access };
    if (cause.status === 404) {
      return { kind: 'error', message: `다운로드할 ${resultName}를 찾을 수 없습니다.` };
    }
    if (cause.status === 410 && cause.code === 'JOB_023') {
      return { kind: 'expired', message: `${resultName}의 보관 기간이 지났습니다.` };
    }
    if (cause.status === 429) return retryAfter(cause);
  }
  return { kind: 'error', message: '결과를 다운로드하지 못했습니다. 잠시 후 다시 시도해 주세요.' };
}
