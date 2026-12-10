'use client';

import { Button } from '@cf/ui';
import { useRouter } from 'next/navigation';
import {
  Suspense,
  use,
  useCallback,
  useRef,
  useTransition,
  type ReactNode,
  type RefCallback,
} from 'react';

export type ReportStatusView = {
  message: string;
  canRefresh?: boolean;
  details?: ReactNode;
};

function ReportMessage({ report }: { report: Promise<ReportStatusView> }) {
  return use(report).message;
}

function ReportContents({
  report,
  pending,
  onRefresh,
  retryRef,
}: {
  report: Promise<ReportStatusView>;
  pending: boolean;
  onRefresh: () => void;
  retryRef: RefCallback<HTMLDivElement>;
}) {
  const { details, canRefresh } = use(report);

  return (
    <>
      {!pending && details}
      {canRefresh && (
        <div ref={retryRef}>
          <Button
            variant="secondary"
            aria-disabled={pending || undefined}
            className="aria-disabled:cursor-not-allowed aria-disabled:opacity-50"
            onClick={onRefresh}
          >
            리포트 상태 다시 불러오기
          </Button>
        </div>
      )}
    </>
  );
}

export function HomeAssistantReportStatus({ report }: { report: Promise<ReportStatusView> }) {
  const router = useRouter();
  const [pending, startTransition] = useTransition();
  const status = useRef<HTMLParagraphElement>(null);

  const retryRef = useCallback((retry: HTMLDivElement | null) => {
    if (!retry) return;
    return () => {
      // 권한 철회 등으로 버튼이 사라져도 현재 초점이 이 버튼에 있을 때만 옮긴다.
      if (retry.contains(document.activeElement)) status.current?.focus();
    };
  }, []);

  return (
    <>
      <p ref={status} role="status" tabIndex={-1} className="text-muted-fg">
        {pending ? (
          '정기 매출 리포트 상태를 다시 불러오는 중입니다.'
        ) : (
          <Suspense fallback="정기 매출 리포트 상태를 불러오는 중입니다.">
            <ReportMessage report={report} />
          </Suspense>
        )}
      </p>
      <Suspense>
        <ReportContents
          report={report}
          pending={pending}
          retryRef={retryRef}
          onRefresh={() => {
            if (!pending) startTransition(() => router.refresh());
          }}
        />
      </Suspense>
    </>
  );
}
