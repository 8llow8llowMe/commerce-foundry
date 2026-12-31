import { ApiError, apiFetch } from '@cf/api-client';
import { FORBIDDEN_INLINE } from '@/lib/api-errors';
import { retryAfter, type LimitedRequest } from '@/lib/cafe24-preflight/request';
import { isJobId } from '@/lib/job/detail';
import {
  APPLY_JOBS_HREF,
  APPLY_PATH,
  applyJobPath,
  DETAIL_IMAGE_OPERATOR_HEADER,
  DETAIL_IMAGES_HREF,
  imageViewsPath,
  readApplyJob,
  readImageViews,
  readTransferJob,
  TRANSFER_JOBS_HREF,
  TRANSFER_PATH,
  transferJobPath,
  type ApplyJob,
  type ImageViews,
} from './contract';

/**
 * 요청 한 번. 다시 보낼 때도 같은 `key` 와 `shas` 를 쓴다. `id` 는 상품 아이디(취득) 또는 취득 작업 아이디(반영)고,
 * `shas` 는 반영할 이미지다(반영만).
 */
export type Attempt = { id: string; key: string; shas?: readonly string[] };

export const registerTransfer = ({ id, key }: Attempt, operatorId: string) =>
  registerJob(TRANSFER_PATH, { productId: id }, key, operatorId);

/** 등록 요청을 보내기 전에 멈췄다. 결과 모름이 아니다 */
class NotSent extends Error {
  constructor(readonly issue: IssueNotice | LimitedRequest) {
    super('not sent');
  }
}

/**
 * 고른 이미지의 반영을 등록한다. 이미지 선택을 모르는 이전 서버는 목록을 버리고 전부 승인한다. 그 서버에는 취득 작업 조회도 없으므로
 * 처음 보낼 때와 다시 보낼 때 모두 직전에 조회가 되는지 본다.
 *
 * @param leaving 화면을 떠나면 끊긴다. 조회 중에 떠났으면 보내지 않는다. 이미 보낸 등록은 끊지 않는다
 */
export async function registerApply(
  { id, key, shas }: Attempt,
  operatorId: string,
  leaving?: AbortSignal,
): Promise<string> {
  if (!shas?.length) {
    throw new NotSent({ kind: 'error', message: '반영할 이미지를 하나 이상 골라 주세요.' });
  }
  try {
    await fetchTransferProduct(id, leaving);
    leaving?.throwIfAborted();
  } catch (cause) {
    throw new NotSent(productIssue(cause));
  }
  return registerJob(
    APPLY_PATH,
    { transferJobId: id, sourceSha256s: shas, privacyReviewed: true },
    key,
    operatorId,
  );
}

async function registerJob(
  path: string,
  json: Record<string, unknown>,
  key: string,
  operatorId: string,
): Promise<string> {
  let status = 0;
  const data = await apiFetch<{ jobId?: unknown } | null>(
    path,
    {
      method: 'POST',
      json,
      idempotencyKey: key,
      headers: { [DETAIL_IMAGE_OPERATOR_HEADER]: operatorId },
    },
    async (input, init) => {
      const response = await fetch(input, init);
      status = response.status;
      return response;
    },
  );
  const jobId = data?.jobId;
  if (status !== 202 || typeof jobId !== 'string' || !isJobId(jobId)) {
    throw new ApiError('invalidResponse', status, null, null);
  }
  return jobId;
}

export async function issueImageViews(
  transferJobId: string,
  operatorId: string,
  signal: AbortSignal,
): Promise<ImageViews> {
  const data = await apiFetch<unknown>(imageViewsPath(transferJobId), {
    method: 'POST',
    headers: { [DETAIL_IMAGE_OPERATOR_HEADER]: operatorId },
    cache: 'no-store',
    signal,
  });
  const views = readImageViews(data, transferJobId, window.location.protocol);
  // 받은 값은 오류에 싣지 않는다. 확인 주소가 들어 있을 수 있다
  if (!views) throw new ApiError('invalidResponse', null, null, null);
  return views;
}

/** 취득 작업의 상품 아이디 */
export async function fetchTransferProduct(
  transferJobId: string,
  signal?: AbortSignal,
): Promise<string> {
  const data = await apiFetch<unknown>(transferJobPath(transferJobId), {
    cache: 'no-store',
    signal,
  });
  const productId = readTransferJob(data, transferJobId);
  if (!productId) throw new ApiError('invalidResponse', null, null, null);
  return productId;
}

export async function fetchApplyJob(applyJobId: string, signal: AbortSignal): Promise<ApplyJob> {
  const data = await apiFetch<unknown>(applyJobPath(applyJobId), { cache: 'no-store', signal });
  const job = readApplyJob(data, applyJobId);
  if (!job) throw new ApiError('invalidResponse', null, null, null);
  return job;
}

export type IssueNotice = {
  /** `error` 는 다시 할 수 있고, `blocked` · `gone`(보관 만료)은 이 화면에서 더 할 수 없다 */
  kind: 'error' | 'blocked' | 'gone';
  message: string;
  link?: { href: string; label: string };
};

const NEW_TRANSFER = { href: DETAIL_IMAGES_HREF, label: '이미지 다시 가져오기' };
const TRANSFER_JOBS = { href: TRANSFER_JOBS_HREF, label: '상세 이미지 가져오기 작업 보기' };
const APPLY_JOBS = { href: APPLY_JOBS_HREF, label: '상세 이미지 반영 작업 보기' };

const INVALID_JOB = {
  status: 400,
  kind: 'blocked',
  message: '가져오기 작업 번호가 올바르지 않습니다. 작업 목록에서 다시 열어 주세요.',
} as const;

/** 코드와 상태가 모두 맞을 때만 쓴다. `message` 가 없으면 서버 문구를 그대로 보인다 */
const KNOWN_ISSUES: Record<
  string,
  { status: number; kind: IssueNotice['kind']; message?: string; link?: IssueNotice['link'] }
> = {
  MIGRATION_017: {
    status: 409,
    kind: 'blocked',
    message:
      '카페24 상세 이미지 이관 기능이 꺼져 있습니다. 켜진 뒤에 가져오기 · 확인 · 반영을 할 수 있습니다. 담당자에게 문의해 주세요.',
  },
  MIGRATION_018: { status: 409, kind: 'error', link: TRANSFER_JOBS },
  MIGRATION_021: {
    status: 404,
    kind: 'blocked',
    message: '성공한 가져오기 작업을 찾을 수 없습니다. 작업 상태를 새로 고쳐 주세요.',
  },
  MIGRATION_022: {
    status: 409,
    kind: 'blocked',
    message:
      '이 작업이 가져온 이미지가 없어 반영할 것이 없습니다. 결과 파일에서 원본별 사유를 확인해 주세요.',
  },
  MIGRATION_023: { status: 409, kind: 'blocked', link: NEW_TRANSFER },
  MIGRATION_024: { status: 409, kind: 'error', link: APPLY_JOBS },
  MIGRATION_030: {
    status: 410,
    kind: 'gone',
    message:
      '가져온 이미지의 보관 기간이 지났습니다. 볼 수도 반영할 수도 없습니다. 이미지를 다시 가져와 주세요.',
    link: NEW_TRANSFER,
  },
  MIGRATION_032: { status: 409, kind: 'error', link: APPLY_JOBS },
  // 고른 이미지가 저장된 목록과 맞지 않는다. 서버 문구대로 화면을 새로 고쳐야 한다
  MIGRATION_033: { status: 409, kind: 'blocked' },
  MIGRATION_034: { status: 404, kind: 'blocked', link: TRANSFER_JOBS },
  MIGRATION_107: INVALID_JOB,
  MIGRATION_109: { status: 400, kind: 'error' },
  MIGRATION_110: { status: 400, kind: 'error' },
  MIGRATION_111: { status: 400, kind: 'blocked' },
  MIGRATION_112: { status: 400, kind: 'blocked' },
  MIGRATION_198: INVALID_JOB,
};

function serviceError(cause: unknown): ApiError | null {
  return cause instanceof ApiError && cause.kind !== 'invalidResponse' ? cause : null;
}

function knownIssue(error: ApiError): IssueNotice | LimitedRequest | null {
  if (error.status === 401) {
    // BFF 는 쿠키가 만료돼 없을 때도 계정이 다를 때와 같은 코드를 준다. 다시 로그인하면 이어서 할 수 있다
    return {
      kind: 'error',
      message:
        '로그인이 만료됐거나 계정이 바뀌었습니다. 새 탭에서 이 화면을 연 계정으로 다시 로그인한 뒤 다시 시도해 주세요.',
    };
  }
  if (error.status === 403) return { kind: 'blocked', message: FORBIDDEN_INLINE };
  if (error.status === 429) return retryAfter(error);
  const known = KNOWN_ISSUES[error.code ?? ''];
  if (known?.status !== error.status) return null;
  return { kind: known.kind, message: known.message ?? error.message, link: known.link };
}

/** 확인 주소 발급 실패. 발급은 다시 해도 안전하다 */
export function viewIssue(cause: unknown): IssueNotice | LimitedRequest {
  const error = serviceError(cause);
  const known = error && knownIssue(error);
  if (known) return known;
  return {
    kind: 'error',
    message:
      error?.status === 503 && error.code === 'MIGRATION_514'
        ? '저장된 이미지를 볼 주소를 만들지 못했습니다. 잠시 뒤 다시 발급해 주세요.'
        : '주소를 받지 못했습니다. 잠시 뒤 다시 시도해 주세요.',
  };
}

/** 취득 작업 조회 실패. 이때는 반영 요청을 보내지 않는다. 읽기라서 결과 모름이 없다 */
export function productIssue(cause: unknown): IssueNotice | LimitedRequest {
  const error = serviceError(cause);
  const known = error && knownIssue(error);
  return (
    known ?? {
      kind: 'error',
      message:
        '이 가져오기 작업의 상품을 확인하지 못해 반영 요청을 보내지 않았습니다. 잠시 뒤 다시 시도해 주세요. 계속되면 담당자에게 문의해 주세요.',
    }
  );
}

/** 끝난 반영 작업의 결과 조회 실패 */
export function resultIssue(cause: unknown): IssueNotice | LimitedRequest {
  const error = serviceError(cause);
  return (
    (error && knownIssue(error)) ?? {
      kind: 'error',
      message: '반영 결과를 불러오지 못했습니다.',
    }
  );
}

export const UNKNOWN_OUTCOME =
  '접수 여부를 확인할 수 없습니다. 작업 목록을 먼저 확인해 주세요. 목록에 있으면 다시 보내지 마세요.';

/** 등록 실패. 서버가 거절한 것이 확실한 응답만 실패로 보고 나머지는 모두 결과 모름이다 */
export function registerIssue(cause: unknown): IssueNotice | LimitedRequest | { kind: 'unknown' } {
  if (cause instanceof NotSent) return cause.issue;
  const error = serviceError(cause);
  if (!error) return { kind: 'unknown' };
  const known = knownIssue(error);
  if (known) return known;
  switch (error.status) {
    case 400:
    case 404:
    case 409:
    case 410:
      return {
        kind: 'error',
        message:
          '요청이 접수되지 않았습니다. 입력한 내용을 확인해 주세요. 계속되면 담당자에게 문의해 주세요.',
      };
    default:
      return { kind: 'unknown' };
  }
}
