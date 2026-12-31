import { isJobId } from '@/lib/job/detail';
import { jobsHref } from '@/lib/job/query';
import { ADMIN_JOBS_PATH } from '@/lib/job/types';

/** 서버 `Cafe24DetailImageTransferJobProcessor` · `Cafe24DetailImageApplyJobProcessor` 의 종류 코드 */
export const TRANSFER_TYPE = 'CAFE24_DETAIL_IMAGE_TRANSFER';
export const APPLY_TYPE = 'CAFE24_DETAIL_IMAGE_APPLY';
export const TRANSFER_RESULT_FILE = 'cafe24-detail-image-transfer.json';

export const DETAIL_IMAGES_HREF = '/jobs/cafe24-detail-images';
export const TRANSFER_JOBS_HREF = jobsHref({ type: TRANSFER_TYPE, status: null, page: 0 });
export const APPLY_JOBS_HREF = jobsHref({ type: APPLY_TYPE, status: null, page: 0 });

export const TRANSFER_PATH = `${ADMIN_JOBS_PATH}/cafe24-detail-image-transfers`;
export const APPLY_PATH = `${ADMIN_JOBS_PATH}/cafe24-detail-image-applications`;
export const transferJobPath = (transferJobId: string) =>
  `${TRANSFER_PATH}/${encodeURIComponent(transferJobId)}`;
export const applyJobPath = (applyJobId: string) =>
  `${APPLY_PATH}/${encodeURIComponent(applyJobId)}`;
export const imageViewsPath = (transferJobId: string) =>
  `${transferJobPath(transferJobId)}/image-views`;

export const DETAIL_IMAGE_OPERATOR_HEADER = 'x-cf-cafe24-detail-image-operator';
export const DETAIL_IMAGE_SESSION_CHANGED = 'BFF_CAFE24_DETAIL_IMAGE_SESSION_CHANGED';

/** 취득 등록 · 확인 주소 발급 · 반영 등록과 그 아래 경로 전부. `path` 는 BFF 가 표기를 정리한 경로다 */
export function isDetailImagePost(method: string, path: string | null): boolean {
  return (
    method === 'POST' &&
    path !== null &&
    [TRANSFER_PATH, APPLY_PATH].some((base) => path === base || path.startsWith(`${base}/`))
  );
}

export type ImageView = { sha: string; url: string };
export type ImageViews = { expiresAt: number; images: ImageView[] };

const IMAGE_TYPES: readonly unknown[] = ['image/jpeg', 'image/png', 'image/webp'];

/**
 * 확인 주소 응답을 읽는다. 하나라도 계약과 다르면 null 이다 — 일부만 보여 주면 빠진 이미지가 있는 것을 알 수 없다.
 * 이미 지난 `expiresAt` 은 거절하지 않는다(운영자 PC 시계가 빠를 수 있다).
 */
export function readImageViews(
  value: unknown,
  transferJobId: string,
  pageProtocol: string,
): ImageViews | null {
  if (typeof value !== 'object' || value === null) return null;
  const body = value as Record<string, unknown>;
  if (
    body.transferJobId !== transferJobId ||
    typeof body.expiresAt !== 'string' ||
    !/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?Z$/.test(body.expiresAt) ||
    !Array.isArray(body.images) ||
    body.images.length === 0
  ) {
    return null;
  }
  const expiresAt = Date.parse(body.expiresAt);
  if (Number.isNaN(expiresAt)) return null;

  const images: ImageView[] = [];
  const seen = new Set<string>();
  for (const image of body.images as unknown[]) {
    if (typeof image !== 'object' || image === null) return null;
    const { sourceSha256: sha, contentType, url } = image as Record<string, unknown>;
    const href = imageUrl(url, pageProtocol);
    if (
      typeof sha !== 'string' ||
      !/^[0-9a-f]{64}$/.test(sha) ||
      seen.has(sha) ||
      !IMAGE_TYPES.includes(contentType) ||
      href === null
    ) {
      return null;
    }
    seen.add(sha);
    images.push({ sha, url: href });
  }
  return { expiresAt, images };
}

/** 로컬 저장소(http)는 http 로 연 화면에서만 받는다. 파싱 오류 문구에는 주소가 실릴 수 있어 던지지 않는다 */
function imageUrl(value: unknown, pageProtocol: string): string | null {
  if (typeof value !== 'string' || !/^https?:\/\//.test(value)) return null;
  try {
    const url = new URL(value);
    if (url.username || url.password || url.hash) return null;
    return url.protocol === 'https:' || pageProtocol === 'http:' ? url.href : null;
  } catch {
    return null;
  }
}

const fields = (value: unknown) =>
  typeof value === 'object' && value !== null ? (value as Record<string, unknown>) : {};
const idOf = (value: unknown) => (typeof value === 'string' && isJobId(value) ? value : null);
const countOf = (value: unknown) =>
  typeof value === 'number' && Number.isSafeInteger(value) && value >= 0 ? value : null;

/** 취득 작업 조회에서 상품 아이디를 읽는다. 다른 작업이거나 상품을 모르면 null 이다 */
export function readTransferJob(value: unknown, transferJobId: string): string | null {
  const { jobId, productId } = fields(value);
  return jobId === transferJobId ? idOf(productId) : null;
}

/** 반영 작업 조회 값. 서버가 모르는 칸은 생략하므로 칸마다 따로 null 이 된다 */
export type ApplyJob = {
  productId: string | null;
  transferJobId: string | null;
  approvedImages: number | null;
  /** 서버 문구. 화면은 코드로 나누지 않는다 */
  outcome: { name: string; description: string } | null;
  replacedImages: number | null;
};

export function readApplyJob(value: unknown, applyJobId: string): ApplyJob | null {
  const body = fields(value);
  if (body.jobId !== applyJobId) return null;
  const { name, description } = fields(body.outcome);
  return {
    productId: idOf(body.productId),
    transferJobId: idOf(body.transferJobId),
    approvedImages: countOf(body.approvedImages),
    outcome:
      typeof name === 'string' && name !== '' && typeof description === 'string'
        ? { name, description }
        : null,
    replacedImages: countOf(body.replacedImages),
  };
}
