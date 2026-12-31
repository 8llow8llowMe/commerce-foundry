'use client';

import { Button, Checkbox } from '@cf/ui';
import { useCallback, useEffect, useRef, useState, useSyncExternalStore } from 'react';
import { issueImageViews, viewIssue } from '@/lib/cafe24-detail-image/request';
import {
  checkImage,
  imageFailed,
  imageLoaded,
  mergeViews,
  nextDeadline,
  reissueCount,
  type Review,
  type ReviewItem,
} from '@/lib/cafe24-detail-image/review';
import { ApplyRequest } from './ApplyRequest';
import { IssueMessage } from './RequestNotice';

/**
 * 다시 발급할 이미지 수. 타이머는 불러오는 중인 이미지의 다음 마감에만 묶는다.
 * 숨은 탭의 늦은 타이머와 뒤로 가기 캐시의 멈춘 타이머는 다시 보일 때 시각을 새로 읽어 맞춘다.
 */
function useReissueCount(review: Review | null): number {
  const subscribe = useCallback(
    (onChange: () => void) => {
      let timer: number | undefined;
      const arm = () => {
        window.clearTimeout(timer);
        const now = Date.now();
        const deadline = review && nextDeadline(review, now);
        if (deadline !== null) timer = window.setTimeout(check, deadline - now);
      };
      const check = () => {
        arm();
        onChange();
      };
      arm();
      document.addEventListener('visibilitychange', check);
      window.addEventListener('pageshow', check);
      return () => {
        window.clearTimeout(timer);
        document.removeEventListener('visibilitychange', check);
        window.removeEventListener('pageshow', check);
      };
    },
    [review],
  );
  return useSyncExternalStore(
    subscribe,
    () => (review ? reissueCount(review, Date.now()) : 0),
    () => 0,
  );
}

type Status = { kind: 'issuing' } | ReturnType<typeof viewIssue>;

/**
 * 취득 작업이 저장한 비공개 이미지를 보고 반영할 것을 고른다(#678). 확인 주소는 이 컴포넌트의 메모리에만 있고 누를 때만 발급한다.
 * 브라우저가 저장소에서 바로 읽는다 — `next/image` 를 쓰면 서명 주소가 이 사이트의 주소와 서버 캐시에 남는다.
 */
export function TransferReview({
  jobId,
  operatorId,
  canApply,
}: {
  jobId: string;
  operatorId: string;
  /** 고르기와 반영은 대표 역할만 한다. 나머지는 보기만 한다 */
  canApply: boolean;
}) {
  const pending = useRef<AbortController | null>(null);
  const [review, setReview] = useState<Review | null>(null);
  const [status, setStatus] = useState<Status | null>(null);
  const missing = useReissueCount(review);
  const closed = status?.kind === 'blocked' || status?.kind === 'gone';
  const busy = status?.kind === 'issuing';

  useEffect(() => () => pending.current?.abort(), []);
  useEffect(() => {
    if (status?.kind !== 'limited') return;
    const timer = window.setTimeout(() => setStatus(null), status.waitMs);
    return () => window.clearTimeout(timer);
  }, [status]);

  function settle(issue: Status) {
    if (issue.kind === 'blocked' || issue.kind === 'gone') {
      pending.current?.abort();
      setReview(null);
    }
    setStatus(issue);
  }

  async function issue() {
    if (pending.current || closed || status?.kind === 'limited') return;
    const controller = new AbortController();
    pending.current = controller;
    const startedAt = Date.now();
    setStatus({ kind: 'issuing' });
    try {
      const views = await issueImageViews(jobId, operatorId, controller.signal);
      if (controller.signal.aborted) return;
      setReview((current) => mergeViews(current, views, startedAt));
      setStatus(null);
    } catch (cause) {
      if (!controller.signal.aborted) settle(viewIssue(cause));
    } finally {
      pending.current = null;
    }
  }

  const change = (next: (current: Review) => Review) =>
    setReview((current) => current && next(current));
  const failed = review?.items.some((item) => item.state === 'failed') ?? false;

  return (
    <section
      aria-label="저장된 이미지 확인"
      className="flex flex-col items-start gap-4 rounded-md border border-border p-4"
    >
      <h2 className="font-semibold">저장된 이미지 확인</h2>
      <p className="text-sm text-muted-fg">
        가져온 이미지는 비공개로 보관됩니다. 이미지를 새 탭으로 열거나 저장하지 마세요.
      </p>
      {canApply && (
        <p className="text-sm text-muted-fg">
          반영할 이미지만 골라 주세요. 고객 이름 · 연락처 · 주소 · 얼굴 같은 개인정보가 없는지 한
          장씩 확인하고, 없는 이미지만 체크합니다. 고르지 않은 이미지는 비공개로 남고 상품 본문도
          그대로입니다. 다만 앞서 반영한 이미지는 목록에 다시 나와도 이미 공개돼 있고, 고른 이미지와
          내용이 같은 이미지도 함께 공개됩니다. 남긴 이미지는 보관 기간 안에 이 화면에서 나중에 따로
          반영할 수 있습니다.
        </p>
      )}

      {review && (
        <ol className="flex w-full flex-col gap-8">
          {review.items.map((item, index) => (
            <li key={item.sha} className="flex flex-col gap-3">
              <p className="text-sm font-medium">
                {index + 1} / {review.items.length}
              </p>
              <ReviewImage item={item} number={index + 1} onChange={change} />
              {canApply && (
                <Checkbox
                  label={`${index + 1}번 이미지에 고객 개인정보가 없음을 확인했고, 이 이미지를 반영합니다.`}
                  checked={item.checked}
                  disabled={item.state !== 'loaded'}
                  onChange={({ currentTarget: { checked } }) =>
                    change((current) => checkImage(current, item.sha, item.generation, checked))
                  }
                />
              )}
            </li>
          ))}
        </ol>
      )}

      <p role="status" className="text-sm text-muted-fg empty:hidden">
        {status?.kind === 'limited'
          ? '요청이 많습니다. 기다린 뒤 다시 요청할 수 있습니다.'
          : missing > 0 && !failed
            ? '주소의 유효 시간이 지났습니다. 기다려도 나오지 않는 이미지는 다시 불러와 주세요.'
            : ''}
      </p>
      {failed && (
        <p role="alert" className="text-sm text-danger">
          이미지를 불러오지 못했습니다. 이유는 화면에서 알 수 없습니다. 주소는 발급 뒤 최대 60초만
          유효합니다. 다시 발급해도 안 되면 이미지를 다시 가져와 주세요.
          {canApply &&
            ' 불러오지 못한 이미지는 고를 수 없고, 골라 두었다면 선택이 풀립니다. 나머지 이미지는 골라서 반영할 수 있습니다.'}
        </p>
      )}
      {status && 'message' in status && <IssueMessage issue={status} showLink={canApply} />}
      {!closed && (!review || missing > 0) && (
        <Button
          variant="secondary"
          disabled={busy || status?.kind === 'limited'}
          onClick={() => void issue()}
        >
          {busy
            ? '불러오는 중…'
            : review
              ? `못 불러온 이미지 ${missing}장 다시 발급`
              : '저장된 이미지 보기'}
        </Button>
      )}
      {canApply && (
        <ApplyRequest
          transferJobId={jobId}
          operatorId={operatorId}
          review={review}
          onClosed={settle}
        />
      )}
    </section>
  );
}

function ReviewImage({
  item,
  number,
  onChange,
}: {
  item: ReviewItem;
  number: number;
  onChange: (next: (current: Review) => Review) => void;
}) {
  if (item.state === 'failed') {
    return <p className="text-sm text-danger">이미지를 불러오지 못했습니다.</p>;
  }
  const { sha, generation } = item;
  return (
    <>
      {item.state === 'loading' && <p className="text-sm text-muted-fg">불러오는 중…</p>}
      {/* eslint-disable-next-line @next/next/no-img-element */}
      <img
        key={`${sha}:${generation}`}
        referrerPolicy="no-referrer"
        draggable={false}
        src={item.url}
        alt={`가져온 이미지 ${number}`}
        className="max-w-full self-start"
        onLoad={({ currentTarget: { naturalWidth } }) =>
          onChange((current) => imageLoaded(current, sha, generation, naturalWidth))
        }
        onError={() => onChange((current) => imageFailed(current, sha, generation))}
      />
    </>
  );
}
