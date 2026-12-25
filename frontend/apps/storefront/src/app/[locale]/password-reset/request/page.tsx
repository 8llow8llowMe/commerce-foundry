import type { Metadata } from 'next';
import { PasswordResetRequestForm } from '@/components/auth/PasswordResetRequestForm';
import { PASSWORD_RESET_REQUEST_PAGE } from '@/lib/auth/password-reset';
import { CUSTOMER_CARE_PATH, customerCareContact } from '@/lib/customer-care';
import { getI18n, localeAlternates } from '@/lib/i18n/server';
import { loadStoreProfile } from '@/lib/store-profile';

export async function generateMetadata(): Promise<Metadata> {
  const { dict } = await getI18n();
  return {
    title: dict.auth.passwordReset.requestTitle,
    alternates: await localeAlternates(PASSWORD_RESET_REQUEST_PAGE),
    robots: { index: false },
  };
}

/** 비밀번호 재설정 메일 요청(#1880). 간편 로그인 안내는 요청 전후 모두, 누구에게나 같은 자리에 같은 문구로 보인다 */
export default async function PasswordResetRequestPage() {
  const { dict } = await getI18n();
  const store = await loadStoreProfile();

  return (
    <main className="mx-auto flex w-full max-w-sm flex-col gap-10 px-4 py-16 lg:py-24">
      <h1 className="text-center font-serif text-[1.75rem] leading-tight">
        {dict.auth.passwordReset.requestTitle}
      </h1>
      <PasswordResetRequestForm
        customerCareHref={customerCareContact(store) ? CUSTOMER_CARE_PATH : undefined}
      />
      <p className="text-center text-sm text-muted-fg">{dict.auth.passwordReset.socialNotice}</p>
    </main>
  );
}
