import type { Metadata } from 'next';
import { LoginForm } from '@/components/auth/LoginForm';
import { Link } from '@/components/i18n/Link';
import { PASSWORD_RESET_REQUEST_PAGE } from '@/lib/auth/password-reset';
import { rateLimitText, readLoginRateLimit } from '@/lib/auth/rate-limit';
import { safeReturnPath } from '@/lib/auth/return-path';
import { SOCIAL_LINK_PAGE } from '@/lib/auth/social-link';
import { readUnlinkedProvider } from '@/lib/auth/social-unlink';
import { migratedMemberNoticeEnabled } from '@/lib/env';
import { fill } from '@/lib/i18n/format';
import { getI18n, localeAlternates } from '@/lib/i18n/server';

export async function generateMetadata(): Promise<Metadata> {
  const { dict } = await getI18n();
  return {
    title: dict.auth.login.title,
    alternates: await localeAlternates('/login'),
    // 검색 결과에 로그인 화면을 내지 않는다
    robots: { index: false },
  };
}

/**
 * 고객 로그인(#25). `?next=` 는 로그인 뒤 돌아갈 앱 경로다(언어 접두어 없이). `?signedUp=1` 은 가입 뒤 자동 로그인을 못 했을 때다.
 * `?limited=<초>&reason=<코드>` 는 그 자동 로그인이 요청 제한(429)이었을 때다 — 같은 안내를 보이고 버튼 쿨다운을 잇는다(#184).
 * 이관 회원 안내(#1880)는 플래그가 켜져 있으면 모든 방문자에게 같은 문구다. 간편 로그인 연결 화면으로 돌아갈 때(`next`)는
 * 그 안내를 숨기고(막 재설정하고 온 고객일 수 있다) 비밀번호 로그인을 먼저 하라는 한 줄을 보인다 — 재설정으로 연결이 해제된 소셜을 먼저 누르면 별도 계정이 생긴다.
 * `?unlinked=<provider>` 는 그 화면에서 연결을 해제해 모든 로그인이 끊긴 뒤다(#1896).
 */
export default async function LoginPage({ searchParams }: PageProps<'/[locale]/login'>) {
  const { dict } = await getI18n();
  const params = await searchParams;
  const { next, signedUp } = params;
  const rateLimit = readLoginRateLimit(params, dict.auth);
  const returnPath = safeReturnPath(next);
  const relinking = returnPath === SOCIAL_LINK_PAGE;
  const unlinked = readUnlinkedProvider(params.unlinked, returnPath);

  return (
    <main className="mx-auto flex w-full max-w-sm flex-col gap-10 px-4 py-16 lg:py-24">
      <h1 className="text-center font-serif text-[1.75rem] leading-tight">
        {dict.auth.login.title}
      </h1>
      {signedUp === '1' && (
        <p role="status" className="-mt-4 text-center text-sm text-muted-fg">
          {dict.auth.login.signedUp}
          {rateLimit && ` ${rateLimitText(rateLimit.code, rateLimit.retryAfterSec, dict.auth)}`}
        </p>
      )}
      {unlinked && (
        <p role="status" className="-mt-4 text-center text-sm break-keep">
          {fill(dict.auth.socialLink.unlink.loginNotice, {
            provider: dict.auth.socialLink.providers[unlinked],
          })}
        </p>
      )}
      {migratedMemberNoticeEnabled() && !relinking && (
        <p className="rounded-md bg-muted px-4 py-3 text-sm">
          {dict.auth.passwordReset.migratedNotice}{' '}
          <Link
            href={PASSWORD_RESET_REQUEST_PAGE}
            className="inline-block underline underline-offset-4"
          >
            {dict.auth.passwordReset.migratedLink}
          </Link>
        </p>
      )}
      {relinking && (
        <p className="-mt-4 text-center text-sm break-keep text-muted-fg">
          {dict.auth.passwordReset.loginBeforeLink}
        </p>
      )}
      <LoginForm returnPath={returnPath} rateLimited={rateLimit ?? undefined} />
    </main>
  );
}
