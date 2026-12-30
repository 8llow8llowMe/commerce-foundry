import Link from 'next/link';
import { APPLY_TYPE, DETAIL_IMAGES_HREF, TRANSFER_TYPE } from '@/lib/cafe24-detail-image/contract';
import type { JobItem } from '@/lib/job/types';

const APPLIED =
  '반영 작업이 성공으로 끝났습니다. 바뀐 이미지 수는 이 화면에서 알 수 없습니다(하나도 바뀌지 않았을 수 있습니다). 상품 본문에서 확인해 주세요.';
const APPLY_STOPPED =
  '실패나 취소로 끝나도 일부 이미지는 이미 공개됐거나 본문이 바뀌었을 수 있습니다. 상품 본문을 확인해 주세요. 위 안내에 다른 방법이 없으면 같은 가져오기 작업에서 다시 요청해 주세요. 보관 기간이 지났으면 이미지를 다시 가져와야 합니다.';
const TRANSFER_STOPPED =
  '상품은 바뀌지 않았습니다. 위 안내에 다른 방법이 없으면 이미지를 다시 가져와 주세요.';

/** 끝난 상세 이미지 작업의 다음 행동(#678). 실패 이유는 서버 문장(`JobFields`)이 알리고, 화면은 코드를 모른다 */
export function DetailImageJobNotice({
  job,
  canRegister,
}: {
  job: Pick<JobItem, 'type' | 'status'>;
  canRegister: boolean;
}) {
  const stopped = job.status.code === 'FAILED' || job.status.code === 'CANCELLED';
  if (job.type === APPLY_TYPE && (stopped || job.status.code === 'SUCCEEDED')) {
    return <p className="text-sm">{stopped ? APPLY_STOPPED : APPLIED}</p>;
  }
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
