/**
 * Server Action CSRF 검사(`experimental.serverActions.allowedOrigins`)에 넣을 이 스토어 자신의 호스트 목록 (#834).
 *
 * Next 는 Server Action 요청의 `Origin` 호스트를 `X-Forwarded-Host`(없으면 `Host`)와 비교해 다르면 500 으로 거절한다.
 * 앞단 프록시가 원래 호스트를 넘기지 않으면(업스트림 주소로 바뀌면) 브라우저가 보낸 정상 요청도 거절된다.
 * 그래서 배포 env 에 이미 있는 이 스토어의 공개 호스트 — `NEXT_PUBLIC_SITE_URL` 과 `LOCALE_HOSTS` 의 호스트 — 를 허용 목록에 둔다.
 * 다른 사이트 origin 은 여전히 거절된다. 도메인 값은 저장소에 쓰지 않고 env 에서만 읽는다.
 *
 * next.config.ts 가 빌드 때 읽는다(standalone 번들에 박힌다) — 두 키는 이미 빌드 시점 키다(turbo.json `build.env`).
 * next.config.ts 에서 불러오므로 `@/` 경로 별칭 · 다른 앱 모듈(@cf/brand 포함)을 쓰지 않는다.
 *
 * 값은 `Origin` 과 같은 `host`(포트가 기본값이 아니면 포트까지) 소문자다.
 * - Next 는 허용 목록의 `*` · `**` 를 와일드카드로 읽는다. 와일드카드 · `null`(샌드박스 iframe 의 Origin) · 점 없는 이름(`localhost` 제외)은 버린다.
 * - `LOCALE_HOSTS` 는 언어 키를 보지 않는다 — 언어 라우팅(`parseLocaleHosts`)이 모르는 언어로 버리는 호스트도 운영자가 이 스토어 호스트로 적은 값이라 허용한다.
 * - `LOCALE_HOSTS` 의 호스트는 https 로 읽는다. `:443` 은 빠지고 `:80` 은 남는다(http 로 여는 언어 호스트에 `:80` 을 적으면 일치하지 않아 거절된다).
 */
export function serverActionAllowedOrigins(
  siteUrl: string | undefined,
  localeHosts: string | undefined,
): string[] {
  const hosts = new Set<string>();
  const site = urlHost(siteUrl);
  if (site) hosts.add(site);
  // 'en=en.example.com,ko=example.com'
  for (const pair of (localeHosts ?? '').split(',')) {
    const host = pair.split('=')[1]?.trim();
    const parsed = host ? urlHost(`https://${host}`) : undefined;
    if (parsed) hosts.add(parsed);
  }
  return [...hosts];
}

function urlHost(value: string | undefined): string | undefined {
  if (!value?.trim()) return undefined;
  let url: URL;
  try {
    url = new URL(value.trim());
  } catch {
    return undefined;
  }
  if (url.protocol !== 'https:' && url.protocol !== 'http:') return undefined;
  const host = url.host.toLowerCase();
  const name = url.hostname.toLowerCase();
  if (!host || host.includes('*')) return undefined;
  if (name !== 'localhost' && !name.includes('.')) return undefined;
  return host;
}
