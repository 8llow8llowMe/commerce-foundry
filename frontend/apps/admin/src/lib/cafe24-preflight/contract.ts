import { permissionsOf, type OperatorRole } from '@/lib/auth/permissions';
import { isJobId } from '@/lib/job/detail';
import { jobsHref } from '@/lib/job/query';

export const PREFLIGHT_TYPE = 'CAFE24_PRODUCT_PREFLIGHT';
export const PREFLIGHT_REGISTRATION_HREF = '/jobs/cafe24-preflight';
export const PREFLIGHT_JOBS_HREF = jobsHref({ type: PREFLIGHT_TYPE, status: null, page: 0 });
export const PREFLIGHT_REGISTRATION_PATH = '/api/v1/admin/jobs/cafe24-product-preflights';
export const PREFLIGHT_OPERATOR_HEADER = 'x-cf-cafe24-preflight-operator';
export const PREFLIGHT_SESSION_CHANGED = 'BFF_CAFE24_PREFLIGHT_SESSION_CHANGED';

export const PREFLIGHT_ENCODINGS = { UTF_8: 'UTF-8', MS949: 'MS949' } as const;
export type PreflightEncoding = keyof typeof PREFLIGHT_ENCODINGS;

export function isSourceId(value: string): boolean {
  return /^[a-f0-9]{8}-[a-f0-9]{4}-7[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}$/.test(value);
}

export function isPreflightJobId(value: unknown): value is string {
  return typeof value === 'string' && isJobId(value);
}

/** 화면의 버튼만 가린다. 작업 요청자와 API 권한은 서버가 확인한다. */
export function preflightAccess(role: OperatorRole | null, memberId: string | null) {
  const permissions = permissionsOf(role);
  const reader =
    isPreflightJobId(memberId) &&
    permissions?.includes('CATALOG_READ') &&
    permissions.includes('REPORT_READ')
      ? memberId
      : null;
  return {
    reader,
    registrar: role === 'ADMIN' || role === 'OWNER' ? reader : null,
  };
}

export function preflightPostKind(method: string, pathname: string) {
  if (method !== 'POST') return null;
  try {
    const normalized = decodeURIComponent(pathname)
      .replace(/;[^/]*/g, '')
      .replace(/\/{2,}/g, '/')
      .replace(/\/+$/, '');
    if (normalized === PREFLIGHT_REGISTRATION_PATH) return 'registration';
    if (/^\/api\/v1\/admin\/jobs\/[^/]+\/result-download$/.test(normalized)) return 'download';
  } catch {
    return null;
  }
  return null;
}
