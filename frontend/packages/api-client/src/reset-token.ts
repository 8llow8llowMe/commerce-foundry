/**
 * 비밀번호 재설정 메일 링크의 `#token=…` 을 읽고 주소에서 지운다. 스토어프론트 · 어드민의 재설정 화면이 함께 쓴다(#1880 · #1914).
 * 화면은 ① `RESET_HASH_SCRIPT` 를 폼보다 앞에 싣고 ② 마운트와 `hashchange` 에 `takeResetToken` 으로 읽은 뒤
 * ③ effect 가 끝나면 `syncRouterAddress` 로 라우터가 든 주소까지 맞춘다.
 */

// 서버가 만드는 토큰은 256비트 난수의 base64url 43자다. 모양이 다르면 보내지 않는다
const TOKEN_PATTERN = /^[A-Za-z0-9_-]{43}$/;

/**
 * `#token=…` 을 읽는다. token 이 아예 없으면 null, 있는데 모양이 다르면(잘린 주소) `{ token: null }`.
 * 메일 도구가 링크를 고쳐 써서 이름으로 읽히지 않아도(`#token%3D…`) 토큰이 들어 있을 수 있으므로 모양이 다른 것으로 보고 지우게 한다.
 */
export function readResetHash(hash: string): { token: string | null } | null {
  const token = new URLSearchParams(hash.replace(/^#/, '')).get('token');
  if (token === null) return /token/i.test(hash) ? { token: null } : null;
  return { token: TOKEN_PATTERN.test(token) ? token : null };
}

type ResetWindow = {
  location: Pick<Location, 'hash' | 'pathname' | 'search'>;
  history: Pick<History, 'state' | 'replaceState'>;
  /** `RESET_HASH_SCRIPT` 가 주소에서 떼어 둔 fragment. 화면이 읽는 즉시 지운다 */
  __cfResetHash?: string;
};

/**
 * 문서를 읽는 중에(하이드레이션 전) 토큰을 주소에서 떼는 인라인 스크립트. Next App Router 는 시작할 때의 주소를 fragment 까지
 * 내부 상태(canonicalUrl)와 경로 캐시에 둔다 — 화면이 나중에 주소만 지우면 `router.refresh()` 가 토큰을 주소에 다시 쓰고, 경로 캐시는
 * 이 화면으로 다시 이동할 때 되살린다. 라우터가 시작하기 전에 떼면 둘 다 토큰을 보지 못한다.
 * 값은 화면이 마운트될 때까지만 window 에 두고 `takeResetToken` 이 읽으며 지운다.
 */
export const RESET_HASH_SCRIPT =
  "if(/token/i.test(location.hash)){window.__cfResetHash=location.hash;history.replaceState(null,'',location.pathname+location.search)}";

/** 토큰을 읽고 그 자리에서 지운다 — 주소의 fragment(기록을 늘리지 않는다)가 먼저고, 없으면 스크립트가 떼어 둔 값. 둘 다 없으면 null */
export function takeResetToken(target: ResetWindow): { token: string | null } | null {
  const { location, history } = target;
  const early = readResetHash(target.__cfResetHash ?? '');
  delete target.__cfResetHash;
  const found = readResetHash(location.hash);
  if (!found) return early;
  history.replaceState(history.state, '', location.pathname + location.search);
  return found;
}

/**
 * Next 라우터가 아는 주소를 지운 주소로 맞춘다 — 열린 탭에서 hash 만 바뀌어 토큰이 왔거나 `RESET_HASH_SCRIPT` 가 돌지 못했을 때를 위해서다.
 * 라우터가 감싼 `replaceState` 에 라우터 상태가 아닌 값(null)을 넘겨야 내부 주소까지 바뀐다(history 상태는 라우터가 이어 붙인다).
 * 감싸기는 라우터의 effect 가 하고 화면의 첫 effect 보다 늦으므로, 화면은 effect 가 끝난 뒤에 부른다.
 */
export function syncRouterAddress({
  location,
  history,
}: Pick<ResetWindow, 'location' | 'history'>): void {
  if (readResetHash(location.hash)) return;
  history.replaceState(null, '', location.pathname + location.search + location.hash);
}
