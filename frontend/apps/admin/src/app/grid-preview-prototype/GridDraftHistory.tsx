import { ApiError, type PageResponse } from '@cf/api-client';
import { Button } from '@cf/ui';
import { useEffect, useId, useRef, useState } from 'react';
import { GridPreview } from '@/app/grid-preview-prototype/GridPreview';
import {
  DRAFT_PAGE_ID,
  decodeVersionDocument,
  readDraftVersion,
  readDraftVersions,
  type DraftVersion,
  type DraftVersionSummary,
} from '@/app/grid-preview-prototype/grid-preview-draft';
import { toEditorBlocks } from '@/app/grid-preview-prototype/grid-preview-model';

type GridDraftHistoryProps = { fetchImpl: typeof fetch; slug: string; pageId?: string };

function historyError(cause: unknown) {
  if (cause instanceof ApiError) {
    if (cause.status === 401) return '문서 버전 이력을 조회하려면 로그인해 주세요.';
    if (cause.status === 403) return '문서 버전 이력을 조회할 권한이 없습니다.';
    if (cause.status === 404) return '페이지 또는 요청한 문서 버전을 찾을 수 없습니다.';
  }
  return '문서 버전 이력을 조회하지 못했습니다. 다시 시도해 주세요.';
}

export function GridDraftHistory({
  fetchImpl,
  slug,
  pageId = DRAFT_PAGE_ID,
}: GridDraftHistoryProps) {
  const titleId = useId();
  const pending = useRef<AbortController>(null);
  const [history, setHistory] = useState<PageResponse<DraftVersionSummary> | null>(null);
  const [detail, setDetail] = useState<DraftVersion | null>(null);
  const [loading, setLoading] = useState(false);
  const [message, setMessage] = useState('');
  // 스키마 1·2를 그리드로 보여 준다. 이미지는 편집기의 미리보기 저장소를 함께 쓴다
  const document = detail ? decodeVersionDocument(detail) : null;
  const firstPage = !history || history.page === 0;
  const lastPage = !history || history.page + 1 >= history.totalPages;

  useEffect(() => () => pending.current?.abort(), []);

  async function read(load: (signal: AbortSignal) => Promise<void>) {
    if (pending.current) return;
    const request = new AbortController();
    pending.current = request;
    setLoading(true);
    setDetail(null);
    setMessage('문서 버전 이력을 조회 중입니다.');
    try {
      await load(request.signal);
    } catch (cause) {
      if (request.signal.aborted) return;
      if (cause instanceof ApiError && (cause.status === 401 || cause.status === 403)) {
        setHistory(null);
      }
      setMessage(historyError(cause));
    } finally {
      pending.current = null;
      if (!request.signal.aborted) setLoading(false);
    }
  }

  function loadPage(page: number) {
    return read(async (signal) => {
      const result = await readDraftVersions(fetchImpl, signal, page, pageId);
      if (signal.aborted) return;
      setHistory(result);
      setMessage(
        result.contents.length
          ? '문서 버전 이력을 조회했습니다.'
          : '이 페이지에 문서 버전이 없습니다.',
      );
    });
  }

  function loadVersion(version: number) {
    return read(async (signal) => {
      const result = await readDraftVersion(fetchImpl, signal, slug, version, pageId);
      if (signal.aborted) return;
      setDetail(result);
      setMessage(`${version}번 문서 버전을 조회했습니다.`);
    });
  }

  return (
    <section aria-labelledby={titleId} className="space-y-3">
      <h2 id={titleId} className="text-lg font-semibold">
        문서 버전 이력
      </h2>
      <Button
        variant="secondary"
        aria-disabled={loading}
        className="aria-disabled:opacity-50"
        onClick={() => loadPage(0)}
      >
        버전 이력 조회
      </Button>
      <p role="status" className="text-sm">
        {message}
      </p>
      {history && (
        <>
          <ul className="space-y-2" aria-label="저장된 문서 버전">
            {history.contents.map((row) => (
              <li key={row.version} className="flex flex-wrap items-center gap-3 bg-muted p-3">
                <div className="min-w-0 flex-1 break-words">
                  <p>
                    {row.version}번 버전 · {row.title}
                  </p>
                  <time dateTime={row.createdAt} className="text-sm text-muted-fg">
                    {row.createdAt}
                  </time>
                </div>
                <Button
                  variant="secondary"
                  aria-label={`${row.version}번 버전 문서 보기`}
                  aria-disabled={loading}
                  className="aria-disabled:opacity-50"
                  onClick={() => loadVersion(row.version)}
                >
                  문서 보기
                </Button>
              </li>
            ))}
          </ul>
          {history.totalPages > 1 && (
            <div
              role="group"
              aria-label="버전 이력 페이지"
              className="flex flex-wrap items-center gap-2"
            >
              <Button
                variant="secondary"
                aria-disabled={loading || firstPage}
                className="aria-disabled:opacity-50"
                onClick={() => {
                  if (!firstPage) void loadPage(history.page - 1);
                }}
              >
                이전 페이지
              </Button>
              <span>
                {history.page + 1} / {history.totalPages} 페이지
              </span>
              <Button
                variant="secondary"
                aria-disabled={loading || lastPage}
                className="aria-disabled:opacity-50"
                onClick={() => {
                  if (!lastPage) void loadPage(history.page + 1);
                }}
              >
                다음 페이지
              </Button>
            </div>
          )}
        </>
      )}
      {detail && (
        <div className="space-y-2">
          <h3 className="font-medium">
            {detail.version}번 버전 문서 · {detail.title}
          </h3>
          {document && <GridPreview items={toEditorBlocks(document)} width={null} />}
          <details>
            <summary className="cursor-pointer">저장된 문서 원문</summary>
            <pre className="mt-2 bg-muted p-3 text-xs break-all whitespace-pre-wrap">
              {detail.documentJson}
            </pre>
          </details>
        </div>
      )}
    </section>
  );
}
