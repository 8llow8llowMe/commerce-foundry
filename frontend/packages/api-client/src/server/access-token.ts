/**
 * access 토큰(JWT) payload 의 `sub` — 회원 아이디(BE `JwtIssuer`, Snowflake 문자열). 읽을 수 없으면 null 이다.
 * 서명을 검증하지 않는다. 쿠키에 있는 토큰이 화면이 아는 회원의 것인지 맞춰 볼 때만 쓰고, 인증 · 인가의 정본은 게이트웨이다.
 */
export function memberIdOfAccessToken(token: string | null): string | null {
  const payload = token?.split('.')[1];
  if (!payload) return null;
  try {
    const base64 = payload.replace(/-/g, '+').replace(/_/g, '/');
    const json = new TextDecoder().decode(Uint8Array.from(atob(base64), (c) => c.charCodeAt(0)));
    const sub = (JSON.parse(json) as { sub?: unknown } | null)?.sub;
    // 숫자로 바꾸면 값이 달라진다 — 서버가 준 글자 그대로 맞춘다
    return typeof sub === 'string' && /^\d{1,19}$/.test(sub) ? sub : null;
  } catch {
    return null;
  }
}
