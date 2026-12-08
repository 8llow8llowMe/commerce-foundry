import type { PageResponse } from '@cf/api-client';
import { Button } from '@cf/ui';
import { useId } from 'react';
import type { PublicationRecord } from './grid-publication';

type GridPublicationsProps = {
  draftVersion: number;
  history: PageResponse<PublicationRecord> | null;
  latest: PublicationRecord | null | undefined;
  loading: boolean;
  writeBlocked: boolean;
  onRead: (page: number) => void;
  onPublish: () => void;
  onRestore: (version: number) => void;
};

export function GridPublications({
  draftVersion,
  history,
  latest,
  loading,
  writeBlocked,
  onRead,
  onPublish,
  onRestore,
}: GridPublicationsProps) {
  const headingId = useId();
  return (
    <section aria-labelledby={headingId} className="space-y-3">
      <h2 id={headingId} className="text-lg font-semibold">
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
                aria-label={`${version}번 게시본을 초안으로 복원`}
                disabled={writeBlocked || version > draftVersion}
                onClick={() => onRestore(version)}
              >
                초안으로 복원
              </Button>
            </li>
          ))}
        </ul>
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
