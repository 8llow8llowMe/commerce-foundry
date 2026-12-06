import { Button } from '@cf/ui';
import { useEffect, useId, useRef, useState, type ReactNode, type RefObject } from 'react';
import { FORBIDDEN_TITLE } from '@/lib/api-errors';
import {
  loadThemeHistory,
  themeRestorationTarget,
  type ThemePreviewDetail,
  type ThemeRestorationTarget,
} from '@/lib/store-theme/preview';

const dateFormat = new Intl.DateTimeFormat('ko-KR', { dateStyle: 'medium', timeStyle: 'short' });
type HistoryLoad = {
  page: number;
  publishedRevision: ThemePreviewDetail['publishedRevision'];
  result: Awaited<ReturnType<typeof loadThemeHistory>> | null;
};

export function StoreThemeHistory({
  panel,
  detail,
  busy,
  needsReload,
  confirmation,
  replacesSelection,
  onSelect,
  onConfirm,
  children,
}: {
  panel: RefObject<HTMLElement | null>;
  detail: ThemePreviewDetail;
  busy: boolean;
  needsReload: boolean;
  confirmation: ThemeRestorationTarget | null;
  replacesSelection: boolean;
  onSelect: (target: ThemeRestorationTarget | null) => void;
  onConfirm: () => void;
  children: ReactNode;
}) {
  const [load, setLoad] = useState<HistoryLoad | null>(null);
  const headingId = useId();
  const confirmationId = useId();
  const request = useRef<AbortController | null>(null);
  const loading = !!load && !load.result;

  useEffect(() => () => request.current?.abort(), []);

  useEffect(() => {
    if (confirmation) {
      panel.current?.querySelector<HTMLButtonElement>('[data-restoration-cancel]')?.focus();
    }
  }, [confirmation, panel]);

  function loadPage(page: number) {
    if (busy || request.current) return;
    panel.current?.focus();
    onSelect(null);
    const controller = new AbortController();
    request.current = controller;
    const pending = { page, publishedRevision: detail.publishedRevision, result: null };
    setLoad(pending);
    void loadThemeHistory(page, controller.signal).then((result) => {
      request.current = null;
      if (!controller.signal.aborted) setLoad({ ...pending, result });
    });
  }

  function cancelRestoration() {
    if (!confirmation) return;
    onSelect(null);
    panel.current
      ?.querySelector<HTMLButtonElement>(`[data-restoration-revision="${confirmation.revision}"]`)
      ?.focus();
  }

  const result = load?.result;
  const historyNeedsRefresh =
    result?.kind === 'ready' && load?.publishedRevision !== detail.publishedRevision;
  const entries =
    result?.kind === 'ready'
      ? result.entries.map((entry) => ({ ...entry, target: themeRestorationTarget(detail, entry) }))
      : [];
  const error =
    result?.kind === 'denied'
      ? result.denied === 'unauthorized'
        ? '로그인이 만료되었습니다. 새 탭에서 어드민에 다시 로그인해 주세요.'
        : FORBIDDEN_TITLE
      : result?.kind === 'invalid'
        ? '게시 이력 응답 형식이 올바르지 않습니다.'
        : result?.kind === 'failed'
          ? '게시 이력을 불러오지 못했습니다.'
          : null;

  return (
    <section
      ref={panel}
      tabIndex={-1}
      aria-labelledby={headingId}
      aria-busy={loading || busy}
      className="grid gap-3 border-t border-border pt-4"
    >
      <h2 id={headingId} className="font-medium">
        게시 이력
      </h2>
      {!load && (
        <Button
          variant="secondary"
          className="justify-self-start"
          disabled={busy}
          onClick={() => loadPage(0)}
        >
          게시 이력 보기
        </Button>
      )}
      {loading && (
        <p role="status" className="text-sm text-muted-fg">
          게시 이력을 불러오는 중입니다.
        </p>
      )}
      {children}
      {error && (
        <p role="alert" className="text-sm text-danger">
          {error}
        </p>
      )}
      {historyNeedsRefresh && (
        <p role="status" className="text-sm text-muted-fg">
          게시 번호가 변경되었습니다. 마지막으로 불러온 이력입니다. 게시 이력 다시 불러오기를 눌러
          최신 목록을 확인해 주세요.
        </p>
      )}
      {load && !loading && (
        <div className="flex flex-wrap items-center gap-2">
          <Button variant="secondary" disabled={busy} onClick={() => loadPage(load.page)}>
            게시 이력 다시 불러오기
          </Button>
          {(load.page > 0 || (result?.kind === 'ready' && result.totalPages > 1)) && (
            <div
              role="group"
              aria-label="게시 이력 페이지"
              className="flex flex-wrap items-center gap-2"
            >
              <Button
                variant="secondary"
                disabled={busy || load.page === 0}
                onClick={() => loadPage(load.page - 1)}
              >
                이전 페이지
              </Button>
              {result?.kind === 'ready' && load.page < result.totalPages && (
                <span className="text-sm text-muted-fg">
                  {load.page + 1} / {result.totalPages}
                </span>
              )}
              <Button
                variant="secondary"
                disabled={busy || result?.kind !== 'ready' || load.page + 1 >= result.totalPages}
                onClick={() => loadPage(load.page + 1)}
              >
                다음 페이지
              </Button>
            </div>
          )}
        </div>
      )}
      {result?.kind === 'ready' && entries.length === 0 && (
        <p role="status" className="text-sm text-muted-fg">
          {result.page === 0 ? '게시 이력이 없습니다.' : '이 페이지에 게시 이력이 없습니다.'}
        </p>
      )}
      {entries.length > 0 && (
        <>
          {!needsReload && entries.some(({ target }) => !target) && (
            <p role="status" className="text-sm text-muted-fg">
              일부 이력을 복원할 초안 버전 또는 게시 번호를 확인할 수 없습니다. 화면을 새로고침해
              주세요.
            </p>
          )}
          <ul className="divide-y divide-border rounded-md border border-border">
            {entries.map(({ revision, publishedAt, target }) => {
              const confirming = confirmation?.revision === revision;
              return (
                <li key={revision} className="grid gap-2 p-3">
                  <div className="flex flex-wrap items-center justify-between gap-2">
                    <div className="grid gap-1 text-sm">
                      <span className="font-medium">게시 번호 {revision}</span>
                      <time dateTime={publishedAt} className="text-muted-fg">
                        {dateFormat.format(new Date(publishedAt))}
                      </time>
                      {revision === detail.publishedRevision && <span>현재 게시 중</span>}
                      {target?.matchesDraft && <span>저장된 초안과 같습니다.</span>}
                    </div>
                    <Button
                      data-restoration-revision={revision}
                      variant="secondary"
                      disabled={busy || needsReload || !target || target.matchesDraft}
                      aria-expanded={confirming}
                      aria-controls={confirming ? confirmationId : undefined}
                      onClick={() => onSelect(target)}
                    >
                      게시 번호 {revision} 초안으로 복원
                    </Button>
                  </div>
                  {confirming && (
                    <fieldset
                      id={confirmationId}
                      disabled={busy}
                      className="grid gap-2 rounded-md border border-border p-3"
                    >
                      <legend className="px-1 text-sm font-medium">
                        게시 번호 {revision} → 초안 버전 {confirmation.expectedVersion} 복원 확인
                      </legend>
                      <p className="text-sm">
                        저장된 초안을 이 게시본의 색상과 글꼴로 교체합니다. 스토어에 반영하려면
                        복원한 초안을 별도로 게시해 주세요.
                      </p>
                      {replacesSelection && (
                        <p className="text-sm font-medium">
                          저장하지 않은 미리보기 선택도 교체됩니다.
                        </p>
                      )}
                      <div className="flex flex-wrap gap-2">
                        <Button
                          data-restoration-cancel
                          variant="secondary"
                          onClick={cancelRestoration}
                        >
                          취소
                        </Button>
                        <Button onClick={onConfirm}>복원 확인</Button>
                      </div>
                    </fieldset>
                  )}
                </li>
              );
            })}
          </ul>
        </>
      )}
    </section>
  );
}
