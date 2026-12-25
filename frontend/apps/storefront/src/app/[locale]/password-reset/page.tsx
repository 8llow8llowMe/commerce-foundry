import { brand } from '@cf/brand';
import type { Metadata } from 'next';
import { PasswordResetForm } from '@/components/auth/PasswordResetForm';
import { PASSWORD_RESET_PAGE, RESET_HASH_SCRIPT } from '@/lib/auth/password-reset';
import { CUSTOMER_CARE_PATH, customerCareContact } from '@/lib/customer-care';
import { siteUrl } from '@/lib/env';
import { localeRouting } from '@/lib/i18n/config';
import { getDictionary } from '@/lib/i18n/dictionaries';
import { localeTarget } from '@/lib/i18n/routing';
import { getI18n, localeAlternates } from '@/lib/i18n/server';
import { loadStoreProfile } from '@/lib/store-profile';

export async function generateMetadata(): Promise<Metadata> {
  const { dict } = await getI18n();
  return {
    title: dict.auth.passwordReset.title,
    alternates: await localeAlternates(PASSWORD_RESET_PAGE),
    robots: { index: false },
    // 메일 링크로 여는 화면이다 — 어디로 나가든 이 주소를 알리지 않는다
    referrer: 'no-referrer',
  };
}

/**
 * 새 비밀번호 화면(#1880). 메일 링크(`AUTH_CUSTOMER_PASSWORD_RESET_URL` = 스토어프론트 origin + 이 경로)가 `#token=…` 을 붙여 연다.
 * fragment 는 서버에 오지 않으므로 토큰은 브라우저의 `PasswordResetForm` 만 읽는다. 주소에서는 라우터가 시작하기 전에 스크립트가 먼저 뗀다.
 */
export default async function PasswordResetPage() {
  const { dict, locale } = await getI18n();
  const store = await loadStoreProfile();
  const languages = brand.locales
    .filter((code) => code !== locale)
    .map((code) => ({
      locale: code,
      label: getDictionary(code).auth.passwordReset.viewInThisLanguage,
      target: localeTarget(localeRouting, code, siteUrl),
    }));

  return (
    <main className="mx-auto flex w-full max-w-sm flex-col gap-10 px-4 py-16 lg:py-24">
      <script dangerouslySetInnerHTML={{ __html: RESET_HASH_SCRIPT }} />
      <h1 className="text-center font-serif text-[1.75rem] leading-tight">
        {dict.auth.passwordReset.title}
      </h1>
      <PasswordResetForm
        languages={languages}
        customerCareHref={customerCareContact(store) ? CUSTOMER_CARE_PATH : undefined}
      />
    </main>
  );
}
