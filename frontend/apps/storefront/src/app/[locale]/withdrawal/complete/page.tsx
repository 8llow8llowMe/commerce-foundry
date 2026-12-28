import type { Metadata } from 'next';
import { WithdrawalComplete } from '@/components/account/WithdrawalComplete';
import { hasSession } from '@/lib/auth/session';
import { getI18n } from '@/lib/i18n/server';

export async function generateMetadata(): Promise<Metadata> {
  const { dict } = await getI18n();
  // 주소만 열어도 보이는 제목이라 완료라고 하지 않는다
  return { title: dict.account.withdrawal.complete.neutralTitle, robots: { index: false } };
}

/** 탈퇴 완료 화면(#1935). 탈퇴하면 로그인이 끊기므로 `/mypage` 밖에 두고 로그인을 요구하지 않는다 */
export default async function WithdrawalCompletePage() {
  return (
    <main className="mx-auto flex w-full max-w-sm flex-col gap-6 px-4 py-16 text-center lg:py-24">
      <WithdrawalComplete signedIn={await hasSession()} />
    </main>
  );
}
