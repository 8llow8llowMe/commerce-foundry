/**
 * 병합 진행 · 완료를 장바구니 화면과 나누는 탭 안의 공유 상태(#876).
 *
 * 한 번 쏘고 마는 창 이벤트로는 두 경우를 놓친다.
 * 1. 가입 · 로그인 화면에서 시작한 병합이 `/cart` 로 옮겨 가는 사이에 끝나면, 장바구니 화면은 아직 구독 전이다.
 * 2. 장바구니 화면이 병합과 동시에 읽으면 병합 전(빈) 응답이 병합 뒤 다시 읽은 응답보다 늦게 와 덮을 수 있다.
 *
 * 그래서 완료는 **횟수**로 남기고(마운트 때도 지금 값을 읽는다), 진행 중인 병합은 Promise 로 둔다 — 회원 장바구니는
 * 진행 중인 병합이 끝난 뒤 읽는다(`afterCartMerge`). 응답 순서는 화면이 마지막 요청만 반영해 지킨다.
 */

let mergedCount = 0;
let pending: Promise<unknown> | null = null;
const listeners = new Set<() => void>();

/** 진행 중인 병합을 등록한다. 끝나면(성공 · 실패 모두) 진행 중에서 뺀다 */
export function trackCartMerge<T>(merge: Promise<T>): Promise<T> {
  pending = merge;
  const clear = () => {
    if (pending === merge) pending = null;
  };
  merge.then(clear, clear);
  return merge;
}

/** 회원 장바구니가 바뀌었을 수 있는 병합 결과가 나왔다 — 장바구니 화면이 다시 읽는다 */
export function markCartMerged(): void {
  mergedCount += 1;
  for (const listener of listeners) listener();
}

export function subscribeCartMerged(listener: () => void): () => void {
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
  };
}

/** `useSyncExternalStore` 스냅숏 — 지금까지 끝난 병합 횟수 */
export function cartMergedCount(): number {
  return mergedCount;
}

/** 서버 렌더에는 병합이 없다 */
export function serverCartMergedCount(): number {
  return 0;
}

/** 진행 중인 병합이 있으면 끝난 뒤(결과와 무관하게) `read` 를 부른다 — 병합 전 상태를 읽지 않게 */
export async function afterCartMerge<T>(read: () => Promise<T>): Promise<T> {
  if (pending) await pending.then(noop, noop);
  return read();
}

function noop() {}
