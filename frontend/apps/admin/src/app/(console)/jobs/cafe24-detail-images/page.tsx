import type { Metadata } from 'next';
import Link from 'next/link';
import { AccessNotice } from '@/components/AccessNotice';
import { TransferRegistration } from '@/components/cafe24-detail-image/TransferRegistration';
import { APPLY_JOBS_HREF, TRANSFER_JOBS_HREF } from '@/lib/cafe24-detail-image/contract';
import { getPreflightAccess } from '@/lib/cafe24-preflight/actor';

export const metadata: Metadata = { title: '카페24 상세 이미지 가져오기' };

/** 상세 이미지 취득 요청(#678). 권한은 상품 CSV 사전 검증과 같다(등록은 대표, 조회는 매니저까지) */
export default async function DetailImagesPage() {
  const { reader, registrar } = await getPreflightAccess();
  return (
    <div className="flex max-w-xl flex-col gap-6">
      <div>
        <Link href="/jobs" className="text-sm text-muted-fg underline underline-offset-4">
          작업 목록
        </Link>
        <h1 className="mt-1 text-xl font-semibold">카페24 상세 이미지 가져오기</h1>
      </div>
      {registrar ? (
        <TransferRegistration key={registrar} operatorId={registrar} />
      ) : (
        <AccessNotice denied="forbidden" />
      )}
      {reader && (
        <div className="flex flex-wrap gap-4 text-sm">
          <Link href={TRANSFER_JOBS_HREF} className="underline underline-offset-4">
            상세 이미지 가져오기 작업
          </Link>
          <Link href={APPLY_JOBS_HREF} className="underline underline-offset-4">
            상세 이미지 반영 작업
          </Link>
        </div>
      )}
    </div>
  );
}
