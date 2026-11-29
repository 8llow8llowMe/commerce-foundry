import { apiFetch, ApiError } from '@cf/api-client';
import { adminProductPath } from '@/lib/product/detail';

/**
 * 순위 표의 상품 이름. 순위 API 는 상품 아이디만 주고, 어드민 상품 API 에는 여러 아이디를 한 번에 읽는 것이 없다
 * (목록 `GET /api/v1/admin/products` 는 이름 검색 · 카테고리 · 상태 조건뿐이다). 그래서 상세 `GET /api/v1/admin/products/{id}` 를
 * 동시에 `NAME_CONCURRENCY` 개까지만 부른다. 일괄 조회 API 가 생기면 이 모듈만 바꾼다.
 *
 * - `missing` — 404 · 400(없거나 삭제된 상품). "삭제됐거나 찾을 수 없음" 으로 보인다.
 * - `failed` — 그 밖(연결 · 5xx · 403 · 모양이 다름). 다음에 순위를 다시 읽을 때 다시 부른다.
 */
export type ProductName = { kind: 'ok'; name: string } | { kind: 'missing' } | { kind: 'failed' };

export const NAME_CONCURRENCY = 4;

export async function loadProductName(
  productId: string,
  signal?: AbortSignal,
): Promise<ProductName> {
  try {
    const detail = await apiFetch<unknown>(adminProductPath(productId), { signal });
    const name =
      typeof detail === 'object' && detail !== null ? (detail as { name?: unknown }).name : null;
    return typeof name === 'string' && name.trim() !== ''
      ? { kind: 'ok', name }
      : { kind: 'failed' };
  } catch (cause) {
    if (signal?.aborted) throw cause;
    if (cause instanceof ApiError && (cause.kind === 'notFound' || cause.status === 400)) {
      return { kind: 'missing' };
    }
    return { kind: 'failed' };
  }
}

/**
 * 여러 상품 이름을 동시 `limit` 개씩 읽고, 하나 끝날 때마다 `onLoaded` 로 알린다(표가 차례로 채워진다).
 * 취소되면 남은 요청을 시작하지 않고 취소 reason 을 던진다.
 */
export async function loadProductNames(
  productIds: readonly string[],
  onLoaded: (productId: string, name: ProductName) => void,
  {
    signal,
    limit = NAME_CONCURRENCY,
    loadOne = loadProductName,
  }: {
    signal?: AbortSignal;
    limit?: number;
    loadOne?: (productId: string, signal?: AbortSignal) => Promise<ProductName>;
  } = {},
): Promise<void> {
  let next = 0;
  const worker = async () => {
    while (next < productIds.length) {
      signal?.throwIfAborted();
      const productId = productIds[next++]!;
      const name = await loadOne(productId, signal);
      signal?.throwIfAborted();
      onLoaded(productId, name);
    }
  };
  await Promise.all(Array.from({ length: Math.min(limit, productIds.length) }, worker));
}

/**
 * 표에 보일 이름과 보조 설명. 이름이 없으면(읽는 중 · 없음 · 실패) `상품 {아이디}` 로 부른다 —
 * 링크 글자 · 버튼 이름 · 차트 제목이 "이름 불러오는 중… 일별 추이 보기" 같은 문장이 되지 않게, 상태는 보조 설명에만 둔다.
 */
export function productLabel(
  productId: string,
  name: ProductName | undefined,
): { title: string; note: string | null } {
  if (name?.kind === 'ok') return { title: name.name, note: null };
  const title = `상품 ${productId}`;
  if (name?.kind === 'missing') return { title, note: '삭제됐거나 찾을 수 없음' };
  if (name?.kind === 'failed') return { title, note: '이름을 불러오지 못함' };
  return { title, note: '이름 불러오는 중…' };
}

/** 이름을 읽지 못한(실패) 상품 아이디 — "이름 다시 불러오기" 대상이다. 없음(삭제)은 다시 부르지 않는다 */
export function failedNameIds(
  productIds: readonly string[],
  names: ReadonlyMap<string, ProductName>,
): string[] {
  return productIds.filter((productId) => names.get(productId)?.kind === 'failed');
}
