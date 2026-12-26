import { useDictionary } from '@/components/i18n/LocaleProvider';
import { Link } from '@/components/i18n/Link';
import { RELINK_LOGIN_PATH } from '@/lib/auth/social-link';

/**
 * 간편 가입으로 새 계정을 만들기 직전, 기존 회원에게 비밀번호 로그인을 먼저 권한다(#1880). 누구에게나 같은 문구다.
 * 재설정으로 연결이 풀린 회원이 그대로 가입하면 별도 계정이 생기고 그 소셜은 원래 계정에 다시 연결할 수 없다(AUTH_057).
 */
export function MemberLoginNotice({ message }: { message: string }) {
  const t = useDictionary().auth.social;
  return (
    <p className="rounded-md bg-muted px-4 py-3 text-sm">
      {message}{' '}
      <Link
        href={RELINK_LOGIN_PATH}
        className="inline-block font-medium underline underline-offset-4"
      >
        {t.consentMemberLogin}
      </Link>
    </p>
  );
}
