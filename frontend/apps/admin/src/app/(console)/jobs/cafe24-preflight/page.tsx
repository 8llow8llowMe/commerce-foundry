import type { Metadata } from 'next';
import Link from 'next/link';
import { AccessNotice } from '@/components/AccessNotice';
import { PreflightRegistration } from '@/components/cafe24-preflight/PreflightRegistration';
import { getPreflightAccess } from '@/lib/cafe24-preflight/actor';
import { PREFLIGHT_JOBS_HREF } from '@/lib/cafe24-preflight/contract';

export const metadata: Metadata = { title: '상품 CSV 사전 검증' };

export default async function PreflightPage() {
  const { reader, registrar } = await getPreflightAccess();
  return (
    <div className="flex max-w-xl flex-col gap-6">
      <div>
        <Link href="/jobs" className="text-sm text-muted-fg underline underline-offset-4">
          작업 목록
        </Link>
        <h1 className="mt-1 text-xl font-semibold">상품 CSV 사전 검증</h1>
      </div>
      {registrar ? (
        <PreflightRegistration key={registrar} operatorId={registrar} />
      ) : (
        <AccessNotice denied="forbidden" />
      )}
      {reader && !registrar && (
        <Link href={PREFLIGHT_JOBS_HREF} className="text-sm underline underline-offset-4">
          내 사전 검증 작업
        </Link>
      )}
    </div>
  );
}
