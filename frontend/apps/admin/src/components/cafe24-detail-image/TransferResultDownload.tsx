'use client';

import { Button } from '@cf/ui';
import { TRANSFER_RESULT_FILE } from '@/lib/cafe24-detail-image/contract';
import { useResultDownload } from '@/lib/cafe24-preflight/use-result-download';

/** 취득 결과 파일. 가져오지 못한 원본과 상품 아이디를 볼 수 있는 유일한 곳이다 */
export function TransferResultDownload({
  jobId,
  operatorId,
}: {
  jobId: string;
  operatorId: string;
}) {
  const { busy, blocked, issue, download } = useResultDownload({
    jobId,
    operatorId,
    fileName: TRANSFER_RESULT_FILE,
    resultName: '가져오기 결과',
  });
  return (
    <section
      aria-label="가져오기 결과 파일"
      className="flex flex-col items-start gap-3 rounded-md border border-border p-4"
    >
      <h2 className="font-semibold">가져오기 결과 파일</h2>
      <p className="text-sm text-muted-fg">
        상품 아이디와 이미지별 결과, 가져오지 못한 이유가 들어 있습니다. 최대 1시간 동안 보관됩니다.
      </p>
      <Button variant="secondary" disabled={busy || blocked} onClick={() => void download()}>
        {busy ? '준비하는 중…' : '결과 파일 내려받기'}
      </Button>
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
