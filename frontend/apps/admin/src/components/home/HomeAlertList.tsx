import Link from 'next/link';
import { RefreshButton } from '@/components/product/RefreshButton';
import { loginHref } from '@/lib/auth/return-path';
import type { HomeAlertsSnapshot } from '@/lib/home/alerts';
import { formatJobTime } from '@/lib/job/format';

const LINK_CLASS = 'inline-flex min-h-10 items-center text-sm text-fg underline underline-offset-4';

export function HomeAlertList({ snapshot }: { snapshot: HomeAlertsSnapshot }) {
  if (snapshot.kind === 'unknownRole' || snapshot.kind === 'unauthorized') {
    return (
      <div className="flex flex-col items-start gap-1">
        <p className="text-sm text-muted-fg">
          {snapshot.kind === 'unauthorized'
            ? '로그인이 만료되었습니다.'
            : '운영자 계정을 확인할 수 없습니다.'}
        </p>
        <Link href={loginHref('/')} prefetch={false} className={LINK_CLASS}>
          다시 로그인
        </Link>
      </div>
    );
  }

  if (snapshot.kind === 'forbidden') {
    return <p className="text-sm text-muted-fg">알림을 조회할 권한이 없습니다.</p>;
  }

  if (snapshot.kind === 'error') {
    return (
      <div className="flex flex-col items-start gap-3">
        <p className="text-sm text-muted-fg">최근 알림을 불러오지 못했습니다.</p>
        <RefreshButton>알림 다시 불러오기</RefreshButton>
      </div>
    );
  }

  return (
    <div className="flex flex-col gap-2">
      {!snapshot.canViewAnomalies && (
        <p className="text-sm text-muted-fg">
          홈의 시스템 이상 알림은 대표 관리자만 확인할 수 있습니다.
        </p>
      )}
      {snapshot.alerts.length === 0 ? (
        <p className="text-sm text-muted-fg">표시할 최근 알림이 없습니다.</p>
      ) : (
        <ul className="divide-y divide-border rounded-md border border-border bg-bg">
          {snapshot.alerts.map(({ id, title, kind, severity, createdAt, href }) => (
            <li key={id} className="flex flex-col gap-1 px-4 py-3">
              <div className="flex flex-wrap items-center gap-x-2 gap-y-1 text-xs text-muted-fg">
                <span className={kind.code === 'ANOMALY' ? 'font-semibold text-fg' : undefined}>
                  {kind.code === 'ANOMALY' ? '시스템 이상 알림' : kind.name}
                </span>
                <span
                  className={severity.code === 'CRITICAL' ? 'font-semibold text-danger' : undefined}
                >
                  {severity.name}
                </span>
                <time dateTime={createdAt}>{formatJobTime(createdAt)}</time>
              </div>
              <div className="min-w-0 text-sm font-medium [overflow-wrap:anywhere]">
                {href ? (
                  <Link href={href} prefetch={false} className="underline underline-offset-4">
                    {title}
                  </Link>
                ) : (
                  <p>{title}</p>
                )}
              </div>
              {!href && kind.code === 'ANOMALY' && (
                <p className="text-xs text-muted-fg">이 알림에 연결된 확인 화면이 없습니다.</p>
              )}
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
