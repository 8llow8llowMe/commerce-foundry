/**
 * 홈 대시보드(#225) 조회 공통. 홈은 목록을 보이지 않고 건수 · 요약만 보이므로
 * 페이지 크기를 1 로 줄여 `totalElements` 만 읽고, 캐시 없이 5초에 끊는다.
 */

/** 서버 컴포넌트의 `serverFetch` 와 같은 모양 — 테스트는 가짜 함수를 넣는다 */
export type HomeLoad = (path: string, init: RequestInit) => Promise<unknown>;

const HOME_TIMEOUT_MS = 5_000;

/** 홈 조회 한 번의 옵션. 호출마다 새 타임아웃 신호를 만든다 */
export function homeRequestInit(): RequestInit {
  return { cache: 'no-store', signal: AbortSignal.timeout(HOME_TIMEOUT_MS) };
}

/** 목록 경로의 `size` 를 바꾼다(다른 조건은 그대로) */
export function pageSizePath(apiPath: string, size: number): string {
  const [pathname, search] = apiPath.split('?');
  const params = new URLSearchParams(search);
  params.set('size', String(size));
  return `${pathname}?${params}`;
}

/** 목록 경로의 `size` 를 1 로 바꾼다 — 건수(`totalElements`)만 읽을 때 */
export function sizeOnePath(apiPath: string): string {
  return pageSizePath(apiPath, 1);
}

/** `PageResponse` 의 `totalElements`. 0 이상의 안전한 정수가 아니면 null(모르는 값) */
export function totalElementsOf(value: unknown): number | null {
  if (value === null || typeof value !== 'object' || !('totalElements' in value)) return null;
  const count = value.totalElements;
  return typeof count === 'number' && Number.isSafeInteger(count) && count >= 0 ? count : null;
}
