import Link from 'next/link';
import { DETAIL_IMAGES_HREF, TRANSFER_TYPE } from '@/lib/cafe24-detail-image/contract';
import type { JobItem } from '@/lib/job/types';

const TRANSFER_STOPPED =
  '상품은 바뀌지 않았습니다. 위 안내에 다른 방법이 없으면 이미지를 다시 가져와 주세요.';

/** 실패 · 취소로 끝난 취득 작업의 다음 행동(#678). 실패 이유는 서버 문장(`JobFields`)이 알리고, 화면은 코드를 모른다 */
export function DetailImageJobNotice({
  job,
  canRegister,
}: {
  job: Pick<JobItem, 'type' | 'status'>;
  canRegister: boolean;
}) {
  const stopped = job.status.code === 'FAILED' || job.status.code === 'CANCELLED';
  if (job.type !== TRANSFER_TYPE || !stopped) return null;
  return (
    <div className="flex flex-col items-start gap-2 text-sm">
      <p>{TRANSFER_STOPPED}</p>
      {canRegister && (
        <Link href={DETAIL_IMAGES_HREF} className="underline underline-offset-4">
          이미지 다시 가져오기
        </Link>
      )}
    </div>
  );
}
