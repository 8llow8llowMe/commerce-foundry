'use client';

import { Button } from '@cf/ui';
import Link from 'next/link';
import { PREFLIGHT_REGISTRATION_HREF } from '@/lib/cafe24-preflight/contract';
import { PREFLIGHT_RESULT_FILE } from '@/lib/cafe24-preflight/download';
import { useResultDownload } from '@/lib/cafe24-preflight/use-result-download';

export function PreflightJobResult({
  jobId,
  operatorId,
  canRegister = false,
}: {
  jobId: string;
  operatorId: string;
  canRegister?: boolean;
}) {
  const { busy, blocked, issue, download } = useResultDownload({
    jobId,
    operatorId,
    fileName: PREFLIGHT_RESULT_FILE,
  });

  return (
    <section
      aria-label="상품 CSV 사전 검증 결과"
      className="flex flex-col items-start gap-3 rounded-md border border-border p-4"
    >
      <h2 className="font-semibold">사전 검증 결과</h2>
      <p className="text-sm text-muted-fg">
        사전 검증 보고서가 생성되었습니다. 이관 승인에는 별도 판단이 필요합니다. 결과는 최대 1시간
        동안 보관됩니다.
      </p>
      <p className="text-sm text-muted-fg">
        다운로드한 JSON에서 검사·통과·거절과 코드별 집계를 확인하세요. 경고만 있는 상품 행은 통과
        건수에 포함되며, 코드별 집계는 각 코드의 발생 횟수입니다. 이슈의 레코드 번호, 필드, 사유
        코드로 수정할 위치를 찾으세요. 레코드 번호는 파일마다 머리글과 빈 줄을 제외하고 1부터
        셉니다.
      </p>
      <div className="space-y-2 text-sm text-muted-fg">
        <p>상품 CSV와 SKU CSV를 함께 검사했다면 옵션 집계와 이슈가 가리키는 파일도 확인하세요.</p>
        <ul className="list-disc space-y-1 pl-5">
          <li>
            <code>PRODUCT</code>의 <code>OPTION_SKU_MISSING</code>은 유효한 상품에 연결된 SKU 행이
            없다는 뜻입니다.
          </li>
          <li>
            <code>SKU</code>의 <code>OPTION_PRODUCT_NOT_FOUND</code>는 SKU가 참조하는 상품이 상품
            CSV에 없다는 뜻입니다.
          </li>
        </ul>
      </div>
      <Button
        type="button"
        variant="secondary"
        disabled={busy || blocked}
        onClick={() => void download()}
      >
        {busy ? '다운로드 준비 중…' : '검증 결과 다운로드'}
      </Button>
      {canRegister && (
        <div className="flex flex-col items-start gap-2">
          <p className="text-sm text-muted-fg">
            수정한 CSV를 다시 준비한 뒤 발급받은 입력 ID로 새 사전 검증을 등록하세요.
          </p>
          <Link href={PREFLIGHT_REGISTRATION_HREF} className="text-sm underline underline-offset-4">
            새 사전 검증 등록
          </Link>
        </div>
      )}
      <p role="status" className="text-sm text-muted-fg empty:hidden">
        {issue?.kind === 'limited'
          ? '요청이 많습니다. 기다린 뒤 결과를 다시 요청할 수 있습니다.'
          : ''}
      </p>
      <p role="alert" className="text-sm text-danger empty:hidden">
        {issue?.kind !== 'limited' ? issue?.message : ''}
      </p>
    </section>
  );
}
