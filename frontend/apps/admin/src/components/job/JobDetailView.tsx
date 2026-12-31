'use client';

import { Button } from '@cf/ui';
import Link from 'next/link';
import { Fragment, useEffect, useState, useSyncExternalStore } from 'react';
import { AccessNotice } from '@/components/AccessNotice';
import { ApplyJobResult } from '@/components/cafe24-detail-image/ApplyJobResult';
import { DetailImageJobNotice } from '@/components/cafe24-detail-image/DetailImageJobNotice';
import { TransferResultDownload } from '@/components/cafe24-detail-image/TransferResultDownload';
import { TransferReview } from '@/components/cafe24-detail-image/TransferReview';
import { PreflightJobResult } from '@/components/cafe24-preflight/PreflightJobResult';
import { ContributionMarginJobResult } from '@/components/contribution-margin/ContributionMarginJobResult';
import { SalesReportJobResult } from '@/components/sales-report/SalesReportJobResult';
import { LOAD_FAILED } from '@/lib/api-errors';
import { APPLY_TYPE, TRANSFER_TYPE } from '@/lib/cafe24-detail-image/contract';
import { PREFLIGHT_TYPE } from '@/lib/cafe24-preflight/contract';
import { isActiveJob, JOB_NOT_FOUND_TEXT, POLL_FAILED_NOTICE } from '@/lib/job/detail';
import { createJobDetailController } from '@/lib/job/detail-controller';
import { trackedJobs } from '@/lib/job/tracked-jobs';
import { JobCancelControl } from './JobCancelControl';
import { JobFields } from './JobFields';

/**
 * 어드민 작업 상세(#272) — `GET /api/v1/admin/jobs/{jobId}`.
 * 읽기 · 주기 갱신 · 취소는 `createJobDetailController` 가 하고 이 화면은 그 상태를 그린다
 * (실행 중이면 다시 읽고 끝나면 멈춘다, 숨은 탭에서는 쉬고, 일시 오류는 마지막 상태를 둔 채 간격을 늘려 계속 읽는다).
 * 취소에 성공하면 응답 본문(상태 · 서버 안내 · cancellable)이 곧 결과라 따로 안내하지 않고, 실패만 안내한다.
 * 페이지가 `key={jobId}` 로 붙여 작업마다 새 컨트롤러다. 실행 중인 작업은 상단 바 작업 진행 표시(`JobTray`)에 더한다.
 */
export function JobDetailView({
  jobId,
  preflightReader,
  canRegister = false,
  canViewContributionMargin = false,
}: {
  jobId: string;
  /** 카페24 작업(사전 검증 · 상세 이미지)의 결과를 볼 수 있는 지금 계정. 볼 수 없으면 null */
  preflightReader?: string | null;
  canRegister?: boolean;
  /** 공헌이익 리포트 화면에 들어갈 수 있는 역할인가(`canAccessPath`) — 아니면 리포트 링크를 숨긴다 */
  canViewContributionMargin?: boolean;
}) {
  const [controller] = useState(() => createJobDetailController(jobId));
  const { view, pollFailed, cancelling, cancelError } = useSyncExternalStore(
    controller.subscribe,
    controller.getState,
    controller.getState,
  );
  const [confirming, setConfirming] = useState(false);

  useEffect(() => {
    controller.start();
    return () => controller.stop();
  }, [controller]);

  // 실행 중인 작업을 열면 상단 바 작업 진행 표시가 지켜본다 — 이 화면을 떠나도 진행 · 완료가 보이게(#214)
  const activeJobId = view.kind === 'ready' && isActiveJob(view.job) ? view.job.jobId : null;
  useEffect(() => {
    if (activeJobId) trackedJobs.track(activeJobId);
  }, [activeJobId]);

  const cancel = async () => {
    await controller.cancel();
    setConfirming(false);
  };

  return (
    <div className="flex max-w-4xl flex-col gap-6">
      <div className="flex flex-col gap-1">
        <Link href="/jobs" className="text-sm text-muted-fg underline underline-offset-4">
          작업 목록
        </Link>
        <h1 className="text-xl font-semibold">
          {view.kind === 'ready' ? view.job.typeName : '작업'}
        </h1>
      </div>

      {view.kind === 'loading' && <p className="text-sm text-muted-fg">불러오는 중…</p>}
      {view.kind === 'denied' && <AccessNotice denied={view.denied} />}
      {view.kind === 'notFound' && <p className="text-sm text-muted-fg">{JOB_NOT_FOUND_TEXT}</p>}
      {view.kind === 'failed' && (
        <div role="alert" className="flex items-center gap-4">
          <p className="text-sm text-danger">{LOAD_FAILED}</p>
          <Button variant="secondary" onClick={controller.reload}>
            다시 불러오기
          </Button>
        </div>
      )}

      {/* live region 은 늘 두고 내용만 바꾼다 — 처음 나타날 때도 읽히게. 확인 단계에서는 이전 안내를 숨긴다 */}
      <p role="status" className="text-sm text-danger empty:hidden">
        {view.kind === 'ready' && !(confirming && view.job.cancellable) ? cancelError : ''}
      </p>

      {view.kind === 'ready' && (
        <>
          {pollFailed && <p className="text-sm text-danger">{POLL_FAILED_NOTICE}</p>}
          <JobCancelControl
            job={view.job}
            confirming={confirming}
            cancelling={cancelling}
            onAsk={() => setConfirming(true)}
            onDismiss={() => setConfirming(false)}
            onConfirm={() => void cancel()}
          />
          <JobFields job={view.job} />
          {view.job.jobId === jobId &&
            view.job.type === APPLY_TYPE &&
            ['SUCCEEDED', 'FAILED', 'CANCELLED'].includes(view.job.status.code) && (
              <ApplyJobResult
                key={preflightReader ?? ''}
                jobId={jobId}
                succeeded={view.job.status.code === 'SUCCEEDED'}
                reader={preflightReader ?? null}
              />
            )}
          <SalesReportJobResult jobId={jobId} job={view.job} />
          <ContributionMarginJobResult
            jobId={jobId}
            job={view.job}
            canView={canViewContributionMargin}
          />
          {preflightReader &&
            view.job.jobId === jobId &&
            view.job.type === PREFLIGHT_TYPE &&
            view.job.status.code === 'SUCCEEDED' && (
              <PreflightJobResult
                key={preflightReader}
                jobId={jobId}
                operatorId={preflightReader}
                canRegister={canRegister}
              />
            )}
          <DetailImageJobNotice job={view.job} canRegister={canRegister} />
          {preflightReader &&
            view.job.jobId === jobId &&
            view.job.type === TRANSFER_TYPE &&
            view.job.status.code === 'SUCCEEDED' && (
              <Fragment key={preflightReader}>
                <TransferResultDownload jobId={jobId} operatorId={preflightReader} />
                <TransferReview jobId={jobId} operatorId={preflightReader} canApply={canRegister} />
              </Fragment>
            )}
        </>
      )}
    </div>
  );
}
