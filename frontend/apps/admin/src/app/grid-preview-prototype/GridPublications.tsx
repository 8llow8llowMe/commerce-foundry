import type { PageResponse } from '@cf/api-client';
import { Button } from '@cf/ui';
import { useEffect, useId, useRef, useState } from 'react';
import { GridPreview } from './GridPreview';
import { toEditorBlocks } from './grid-preview-model';
import type { PublicationRecord } from './grid-publication';
import type { RestorationPreview } from './use-grid-preview-draft';

type GridPublicationsProps = {
  draftVersion: number;
  preview: RestorationPreview | null;
  history: PageResponse<PublicationRecord> | null;
  latest: PublicationRecord | null | undefined;
  loading: boolean;
  reviewBlocked: boolean;
  writeBlocked: boolean;
  onRead: (page: number) => void;
  onPublish: () => void;
  onReview: (version: number) => void;
  onCancel: () => void;
  onRestore: (version: number) => void;
};

export function GridPublications({
  draftVersion,
  preview,
  history,
  latest,
  loading,
  reviewBlocked,
  writeBlocked,
  onRead,
  onPublish,
  onReview,
  onCancel,
  onRestore,
}: GridPublicationsProps) {
  const headingId = useId();
  const heading = useRef<HTMLHeadingElement>(null);
  const reviewTrigger = useRef<HTMLButtonElement>(null);
  return (
    <section aria-labelledby={headingId} className="space-y-3">
      <h2 id={headingId} ref={heading} tabIndex={-1} className="text-lg font-semibold">
        게시 및 복원
      </h2>
      <div className="flex flex-wrap gap-2">
        <Button disabled={writeBlocked} onClick={onPublish}>
          초안 {draftVersion}번 게시
        </Button>
        <Button variant="secondary" disabled={loading} onClick={() => onRead(0)}>
          게시 이력 조회
        </Button>
      </div>
      {latest === null && <p className="text-sm">게시 이력이 없습니다.</p>}
      {latest && <p className="text-sm">최근 확인한 게시본 {latest.version}번</p>}
      {history && history.contents.length > 0 && (
        <ul aria-label="게시된 문서 버전" className="space-y-2">
          {history.contents.map(({ version, publishedAt }) => (
            <li key={version} className="flex flex-wrap items-center gap-3 bg-muted p-3">
              <div className="min-w-0 flex-1">
                <p>{version}번 게시본</p>
                <time dateTime={publishedAt} className="text-sm text-muted-fg">
                  {publishedAt}
                </time>
              </div>
              <Button
                variant="secondary"
                aria-label={`${version}번 게시본 복원 검토`}
                aria-expanded={preview?.version === version}
                disabled={reviewBlocked || version > draftVersion}
                onClick={(event) => {
                  if (preview?.version === version) return;
                  reviewTrigger.current = event.currentTarget;
                  heading.current?.focus();
                  onReview(version);
                }}
              >
                복원 검토
              </Button>
            </li>
          ))}
        </ul>
      )}
      {preview && (
        <RestorationReview
          key={preview.version}
          preview={preview}
          writeBlocked={writeBlocked}
          onCancel={() => {
            const trigger = reviewTrigger.current;
            if (trigger?.isConnected && !trigger.disabled) trigger.focus();
            else heading.current?.focus();
            onCancel();
          }}
          onConfirm={() => {
            heading.current?.focus();
            onRestore(preview.version);
          }}
        />
      )}
      {history && history.totalPages > 1 && (
        <div
          role="group"
          aria-label="게시 이력 페이지"
          className="flex flex-wrap items-center gap-2"
        >
          <Button
            variant="secondary"
            disabled={loading || history.page === 0}
            onClick={() => onRead(history.page - 1)}
          >
            이전 게시 이력
          </Button>
          <span>
            {history.page + 1} / {history.totalPages} 페이지
          </span>
          <Button
            variant="secondary"
            disabled={loading || history.page + 1 >= history.totalPages}
            onClick={() => onRead(history.page + 1)}
          >
            다음 게시 이력
          </Button>
        </div>
      )}
    </section>
  );
}

function RestorationReview({
  preview,
  writeBlocked,
  onCancel,
  onConfirm,
}: {
  preview: RestorationPreview;
  writeBlocked: boolean;
  onCancel: () => void;
  onConfirm: () => void;
}) {
  const headingId = useId();
  const heading = useRef<HTMLHeadingElement>(null);
  const [layout, setLayout] = useState<'desktop' | 'mobile'>('desktop');

  useEffect(() => heading.current?.focus(), []);

  return (
    <section aria-labelledby={headingId} className="min-w-0 space-y-3 border border-border p-3">
      <h3 id={headingId} ref={heading} tabIndex={-1} className="font-medium">
        {preview.version}번 게시본 복원 검토 · {preview.title}
      </h3>
      <p className="text-sm">
        저장된 초안 {preview.baseVersion}번을 기준으로 복원합니다. 별도로 게시하기 전까지 공개본은
        그대로입니다.
      </p>
      <div role="group" aria-label="복원 미리보기 배치" className="flex flex-wrap gap-2">
        <Button
          variant={layout === 'desktop' ? 'primary' : 'secondary'}
          aria-pressed={layout === 'desktop'}
          onClick={() => setLayout('desktop')}
        >
          PC
        </Button>
        <Button
          variant={layout === 'mobile' ? 'primary' : 'secondary'}
          aria-pressed={layout === 'mobile'}
          onClick={() => setLayout('mobile')}
        >
          모바일
        </Button>
      </div>
      <GridPreview
        items={toEditorBlocks(preview.document)}
        width={layout === 'mobile' ? 390 : null}
        layout={layout}
      />
      <div className="flex flex-wrap gap-2">
        <Button variant="secondary" onClick={onCancel}>
          복원 취소
        </Button>
        <Button
          disabled={writeBlocked}
          aria-label={`${preview.version}번 게시본을 초안으로 복원`}
          onClick={onConfirm}
        >
          초안으로 복원
        </Button>
      </div>
    </section>
  );
}
