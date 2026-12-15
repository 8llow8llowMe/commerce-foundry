import Link from 'next/link';
import { RefreshButton } from '@/components/product/RefreshButton';
import { loginHref } from '@/lib/auth/return-path';
import type { HomeTask } from '@/lib/home/tasks';

const TASK_STATUS = {
  forbidden: '조회 권한이 없습니다.',
  unauthorized: '로그인이 만료되었습니다. 다시 로그인해 주세요.',
  notCalculated: '아직 추천이 계산되지 않았습니다.',
  stale: '최근 추천 계산이 오래되었습니다.',
  error: '업무 건수를 불러오지 못했습니다.',
} as const;

const formatCount = new Intl.NumberFormat('ko-KR');
const formatCheckedAt = new Intl.DateTimeFormat('ko-KR', {
  month: 'long',
  day: 'numeric',
  hour: '2-digit',
  minute: '2-digit',
  hourCycle: 'h23',
  timeZone: 'Asia/Seoul',
});

export function HomeTaskCards({
  tasks,
  checkedAt,
}: {
  tasks: readonly HomeTask[];
  /** 건수를 읽은 시각. 서버 컴포넌트 전제로 서버에서 한국 시간 문자열로 정한다(클라이언트로 옮기면 하이드레이션이 어긋난다) */
  checkedAt?: Date;
}) {
  const needsSignIn = tasks.some(({ state }) => state.kind === 'unauthorized');
  const needsRetry = tasks.some(({ state }) => state.kind === 'error');
  const hasCount = tasks.some(({ state }) => state.kind === 'ready');
  return (
    <div className="flex flex-col gap-3">
      <ul className="grid gap-3 sm:grid-cols-2">
        {tasks.map(({ id, title, description, href, unit, state }) => (
          <li
            key={id}
            className="flex flex-col items-start gap-2 rounded-md border border-border bg-bg p-4"
          >
            <div>
              <h3 className="text-sm font-medium">{title}</h3>
              <p className="mt-1 text-xs text-muted-fg">{description}</p>
            </div>
            {state.kind === 'ready' ? (
              <p className="text-2xl font-semibold tabular-nums">
                {`${formatCount.format(state.count)}${unit}`}
              </p>
            ) : (
              <p className="text-sm text-muted-fg">{TASK_STATUS[state.kind]}</p>
            )}
            {href && (
              <Link
                href={href}
                prefetch={false}
                aria-label={`${title} 목록 보기`}
                className="mt-auto inline-flex min-h-10 items-center text-sm text-fg underline underline-offset-4"
              >
                목록 보기
              </Link>
            )}
          </li>
        ))}
      </ul>
      {checkedAt && hasCount && (
        <p className="text-xs text-muted-fg">
          <time dateTime={checkedAt.toISOString()}>{formatCheckedAt.format(checkedAt)}</time> (한국
          시간) 기준 건수입니다.
        </p>
      )}
      {(needsRetry || needsSignIn) && (
        <div className="flex flex-wrap items-center gap-3">
          {needsRetry && <RefreshButton>업무 건수 다시 불러오기</RefreshButton>}
          {needsSignIn && (
            <Link
              href={loginHref('/')}
              prefetch={false}
              className="inline-flex min-h-10 items-center text-sm text-fg underline underline-offset-4"
            >
              다시 로그인
            </Link>
          )}
        </div>
      )}
    </div>
  );
}
