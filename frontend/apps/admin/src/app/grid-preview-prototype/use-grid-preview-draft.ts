import { ApiError, type PageResponse } from '@cf/api-client';
import { useCallback, useEffect, useRef, useState } from 'react';
import {
  DRAFT_PAGE_ID,
  decodeVersionDocument,
  draftContentProblem,
  draftWriteProblem,
  isDraftConflict,
  readDraft,
  readDraftVersion,
  saveDraft,
  type DraftSnapshot,
} from '@/app/grid-preview-prototype/grid-preview-draft';
import {
  REFERENCE_NAMES,
  toDocument,
  toEditorBlocks,
  type EditorBlock,
  type PageDocument,
  type ReferenceType,
} from '@/app/grid-preview-prototype/grid-preview-model';
import { accessDeniedOf, type AccessDenied } from '@/lib/api-errors';
import { previewCooldownSec } from '@/lib/display/errors';
import {
  publishDraft,
  readPublications,
  restoreDraft,
  type PublicationRecord,
} from './grid-publication';
import { pageDocumentWriteRejection } from './page-document-write-errors';

type DraftView =
  | { kind: 'unopened'; message: string; denied?: AccessDenied | null }
  | (OpenDraft & ({ kind: 'ready' } | { kind: 'review'; latest: DraftSnapshot | null }));

/**
 * `generation`은 문서를 새로 열 때(`openDraft`: 최신 초안 조회·적용·복원)마다 바뀐다. 위쪽·하위 블록 키는 문서에서 다시 만들어
 * 이전 문서와 겹칠 수 있으므로, 편집 칸은 이 값으로 다시 마운트해 이전 칸의 상태(확정 실패 뒤 "다시 확인" 등)가 넘어가지 않게 한다.
 */
type OpenDraft = { base: DraftSnapshot; items: EditorBlock[]; message: string; generation: number };
type Operation =
  | '초안 조회 중…'
  | '초안 저장 중…'
  | '게시 이력 조회 중…'
  | '게시본 미리보기 조회 중…'
  | '초안 게시 중…'
  | '게시본 복원 중…'
  | null;

export type RestorationPreview = {
  version: number;
  title: string;
  document: PageDocument;
  documentJson: string;
  baseVersion: number;
};

const READING = '초안 조회 중…';
const READ_ERROR = '최신 초안을 조회하지 못했습니다. 다시 조회해 주세요.';
const REVIEW = '최신 초안을 적용하면 현재 편집 내용이 바뀝니다.';

function draftReadError(denied: AccessDenied | null) {
  if (denied === 'unauthorized') {
    return '로그인이 만료되었습니다. 다시 로그인한 뒤 최신 초안을 조회해 주세요.';
  }
  return denied === 'forbidden' ? '최신 초안을 조회할 권한이 없습니다.' : READ_ERROR;
}

function missingReferenceType(cause: unknown): ReferenceType | null {
  if (!(cause instanceof ApiError) || cause.status !== 400) return null;
  if (cause.code === 'PAGE_DOCUMENT_106') return 'product';
  if (cause.code === 'PAGE_DOCUMENT_107') return 'look';
  return null;
}

let draftGeneration = 0;

function openDraft(base: DraftSnapshot, sampleReferences: boolean, message = ''): DraftView {
  draftGeneration += 1;
  return {
    kind: 'ready',
    base,
    items: toEditorBlocks(base.document, sampleReferences),
    message,
    generation: draftGeneration,
  };
}

async function fetchLatest(
  fetchImpl: typeof fetch,
  signal: AbortSignal,
  pageId: string,
  base?: DraftSnapshot,
): Promise<{ snapshot: DraftSnapshot | null; denied: AccessDenied | null }> {
  try {
    const latest = await readDraft(fetchImpl, signal, pageId);
    if (
      base &&
      (latest.slug !== base.slug ||
        latest.version < base.version ||
        (latest.version === base.version &&
          (latest.title !== base.title || latest.documentJson !== base.documentJson)))
    ) {
      return { snapshot: null, denied: null };
    }
    return { snapshot: latest, denied: null };
  } catch (cause) {
    return { snapshot: null, denied: accessDeniedOf(cause) };
  }
}

export function useGridPreviewDraft(
  fetchImpl: typeof fetch,
  pageId = DRAFT_PAGE_ID,
  sampleReferences = false,
  /** 이미지 편집(FE-2)이 켜진 실제 페이지인지. 거절 안내를 고른다 */
  imageEditing = false,
) {
  const [view, setView] = useState<DraftView>({ kind: 'unopened', message: '' });
  const [operation, setOperation] = useState<Operation>(READING);
  const [cooldownMessage, setCooldownMessage] = useState<string | null>(null);
  const [publications, setPublications] = useState<PageResponse<PublicationRecord> | null>(null);
  const [latestPublication, setLatestPublication] = useState<
    PublicationRecord | null | undefined
  >();
  const [restorationPreview, setRestorationPreview] = useState<RestorationPreview | null>(null);
  const pending = useRef<AbortController | null>(null);
  const cooldownTimer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const complete = useCallback((controller: AbortController, next: DraftView) => {
    if (pending.current !== controller) return;
    pending.current = null;
    setOperation(null);
    setView(next);
  }, []);

  useEffect(() => {
    const controller = new AbortController();
    pending.current = controller;
    // Run the read after the development effect replay has canceled the first setup.
    queueMicrotask(async () => {
      if (controller.signal.aborted) return;
      const { snapshot: initial, denied } = await fetchLatest(fetchImpl, controller.signal, pageId);
      complete(
        controller,
        initial
          ? openDraft(initial, sampleReferences)
          : { kind: 'unopened', message: READ_ERROR, denied },
      );
    });
    return () => {
      pending.current?.abort();
      pending.current = null;
      if (cooldownTimer.current !== null) clearTimeout(cooldownTimer.current);
    };
  }, [fetchImpl, pageId, sampleReferences, complete]);

  // 연 문서가 2면 2를 유지하고, 1이면 이미지 참조가 생길 때만 2로 올린다(`documentSchemaVersion`)
  const edited =
    view.kind === 'unopened' ? null : toDocument(view.items, view.base.document.schemaVersion);
  const schemaVersion = edited?.schemaVersion ?? 1;
  const documentJson = edited ? JSON.stringify(edited) : '';
  const dirty = view.kind !== 'unopened' && documentJson !== JSON.stringify(view.base.document);
  const writeProblem =
    view.kind === 'ready'
      ? (draftContentProblem(view.items) ?? draftWriteProblem(view.base.version, documentJson))
      : null;

  function start(request: Exclude<Operation, null>) {
    if (pending.current) return null;
    const controller = new AbortController();
    pending.current = controller;
    setOperation(request);
    return controller;
  }

  function editItems(edit: (items: EditorBlock[]) => EditorBlock[]) {
    if (pending.current) return;
    setView((current) => {
      if (current.kind !== 'ready') return current;
      const items = edit(current.items);
      return items === current.items ? current : { ...current, items, message: '' };
    });
  }

  async function reread() {
    const controller = start(READING);
    if (!controller) return;
    setRestorationPreview(null);
    const { snapshot: latest, denied } = await fetchLatest(
      fetchImpl,
      controller.signal,
      pageId,
      view.kind === 'unopened' ? undefined : view.base,
    );
    if (view.kind === 'unopened') {
      complete(
        controller,
        latest
          ? openDraft(latest, sampleReferences)
          : { kind: 'unopened', message: READ_ERROR, denied },
      );
    } else if (!latest) {
      complete(controller, { ...view, kind: 'review', latest, message: draftReadError(denied) });
    } else if (latest.version === view.base.version) {
      complete(controller, {
        kind: 'ready',
        base: latest,
        items: view.items,
        message: '최신 초안을 확인했습니다.',
        generation: view.generation,
      });
    } else if (view.kind === 'ready' && !dirty) {
      complete(controller, openDraft(latest, sampleReferences, '최신 초안을 불러왔습니다.'));
    } else {
      complete(controller, { ...view, kind: 'review', latest, message: REVIEW });
    }
  }

  async function save() {
    if (view.kind !== 'ready' || !dirty || writeProblem || cooldownTimer.current !== null) return;
    const controller = start('초안 저장 중…');
    if (!controller) return;
    try {
      const base = await saveDraft(fetchImpl, controller.signal, view.base, view.items, pageId);
      complete(controller, { ...view, base, message: '초안을 저장했습니다.' });
    } catch (cause) {
      if (controller.signal.aborted) return;
      if (isDraftConflict(cause)) {
        await recoverConflict(controller, view, '저장');
        return;
      }
      if (cause instanceof ApiError && cause.kind === 'rateLimited') {
        limitWrites(cause);
        complete(controller, { ...view, message: '' });
        return;
      }
      const missingReference = missingReferenceType(cause);
      if (missingReference) {
        const name = REFERENCE_NAMES[missingReference];
        complete(controller, {
          ...view,
          message: `참조한 ${name}을 찾을 수 없습니다. ${name} ID를 확인한 뒤 다시 저장해 주세요.`,
        });
        return;
      }
      // 서버가 확정 거절한 문서 구조·스키마 2 게이트·이미지 자산 오류는 열린 상태와 입력을 지킨다
      const rejection = pageDocumentWriteRejection(cause, '저장', imageEditing);
      if (rejection) {
        complete(controller, { ...view, message: rejection });
        return;
      }
      let message = '저장 결과를 확인하지 못했습니다. 최신 초안을 조회해 주세요.';
      if (cause instanceof ApiError && cause.status === 401) {
        message = '초안을 저장하려면 로그인해 주세요. 로그인 후 최신 초안을 조회해 주세요.';
      } else if (cause instanceof ApiError && cause.status === 403) {
        message = '초안을 저장할 권한이 없습니다. 권한 확인 후 최신 초안을 조회해 주세요.';
      }
      complete(controller, { ...view, kind: 'review', latest: null, message });
    }
  }

  function limitWrites(cause: ApiError) {
    setCooldownMessage(cause.message);
    cooldownTimer.current = setTimeout(
      () => {
        cooldownTimer.current = null;
        setCooldownMessage(null);
      },
      previewCooldownSec(cause.retryAfterSec) * 1000,
    );
  }

  async function recoverConflict(controller: AbortController, draft: OpenDraft, action: string) {
    setOperation(READING);
    const { snapshot: latest, denied } = await fetchLatest(
      fetchImpl,
      controller.signal,
      pageId,
      draft.base,
    );
    if (latest?.version === draft.base.version) {
      const retry =
        action === '저장' ? '현재 편집을 다시 저장할 수 있습니다.' : '다시 시도할 수 있습니다.';
      complete(controller, {
        ...draft,
        kind: 'ready',
        base: latest,
        message: `다른 ${action} 요청과 충돌했습니다. 최신 버전은 그대로입니다. ${retry}`,
      });
      return;
    }
    complete(controller, {
      ...draft,
      kind: 'review',
      latest,
      message: `다른 ${action} 요청과 충돌했습니다. ${latest ? REVIEW : draftReadError(denied)}`,
    });
  }

  async function loadPublications(page: number) {
    if (view.kind === 'unopened') return;
    const controller = start('게시 이력 조회 중…');
    if (!controller) return;
    setRestorationPreview(null);
    try {
      const result = await readPublications(fetchImpl, controller.signal, pageId, page);
      if (pending.current !== controller) return;
      setPublications(result);
      if (page === 0) setLatestPublication(result.contents[0] ?? null);
      complete(controller, view);
    } catch (cause) {
      publicationReadFailed(controller, cause, view, '게시 이력');
    }
  }

  function publicationReadFailed(
    controller: AbortController,
    cause: unknown,
    draft: Exclude<DraftView, { kind: 'unopened' }>,
    subject: '게시 이력' | '게시본 문서',
  ) {
    if (pending.current !== controller) return;
    const denied = accessDeniedOf(cause);
    if (denied) {
      setPublications(null);
      setLatestPublication(undefined);
      setRestorationPreview(null);
      complete(controller, {
        ...draft,
        kind: 'review',
        latest: null,
        message:
          denied === 'unauthorized'
            ? '로그인이 만료되었습니다. 다시 로그인한 뒤 최신 초안을 조회해 주세요.'
            : subject === '게시 이력'
              ? '게시 이력을 조회할 권한이 없습니다.'
              : '게시본 문서를 조회할 권한이 없습니다.',
      });
    } else {
      complete(controller, {
        ...draft,
        message:
          subject === '게시 이력'
            ? '게시 이력을 조회하지 못했습니다. 다시 시도해 주세요.'
            : '게시본 문서를 조회하지 못했습니다. 다시 시도해 주세요.',
      });
    }
  }

  async function reviewRestoration(version: number) {
    if (view.kind !== 'ready' || !publications?.contents.some((row) => row.version === version))
      return;
    const controller = start('게시본 미리보기 조회 중…');
    if (!controller) return;
    setRestorationPreview(null);
    try {
      const detail = await readDraftVersion(
        fetchImpl,
        controller.signal,
        view.base.slug,
        version,
        pageId,
      );
      if (pending.current !== controller) return;
      const document = decodeVersionDocument(detail);
      if (!document) {
        complete(controller, { ...view, message: '이 게시본은 현재 빌더에서 미리볼 수 없습니다.' });
        return;
      }
      setRestorationPreview({
        version,
        title: detail.title,
        document,
        documentJson: detail.documentJson,
        baseVersion: view.base.version,
      });
      complete(controller, { ...view, message: '' });
    } catch (cause) {
      publicationReadFailed(controller, cause, view, '게시본 문서');
    }
  }

  function cancelRestoration() {
    setRestorationPreview(null);
  }

  async function changePublication(sourceVersion?: number) {
    if (view.kind !== 'ready' || dirty || cooldownTimer.current !== null) return;
    const preview = sourceVersion === undefined ? null : restorationPreview;
    if (
      sourceVersion !== undefined &&
      (!preview ||
        preview.version !== sourceVersion ||
        preview.baseVersion !== view.base.version ||
        !publications?.contents.some(({ version }) => version === sourceVersion))
    )
      return;
    const controller = start(preview ? '게시본 복원 중…' : '초안 게시 중…');
    if (!controller) return;
    setRestorationPreview(null);
    const action = preview ? '복원' : '게시';
    try {
      if (preview) {
        const draft = await restoreDraft(
          fetchImpl,
          controller.signal,
          pageId,
          view.base,
          preview.version,
        );
        if (draft.title !== preview.title || draft.documentJson !== preview.documentJson) {
          throw new ApiError('invalidResponse', null, null, null);
        }
        const message =
          draft.version === view.base.version
            ? '선택한 게시본이 이미 최신 초안입니다.'
            : `${preview.version}번 게시본을 초안 ${draft.version}번으로 복원했습니다. 게시하면 공개본이 바뀝니다.`;
        complete(controller, openDraft(draft, sampleReferences, message));
      } else {
        const published = await publishDraft(
          fetchImpl,
          controller.signal,
          pageId,
          view.base.version,
        );
        if (pending.current !== controller) return;
        setLatestPublication(published);
        setPublications(null);
        complete(controller, { ...view, message: `초안 ${published.version}번을 게시했습니다.` });
      }
    } catch (cause) {
      if (controller.signal.aborted) return;
      if (isDraftConflict(cause)) {
        await recoverConflict(controller, view, action);
        return;
      }
      if (cause instanceof ApiError && cause.kind === 'rateLimited') {
        limitWrites(cause);
        complete(controller, { ...view, message: '' });
        return;
      }
      const missingReference = missingReferenceType(cause);
      if (!preview && missingReference) {
        const name = REFERENCE_NAMES[missingReference];
        complete(controller, {
          ...view,
          message: `참조한 ${name}을 찾을 수 없어 게시하지 못했습니다. ${name} ID를 확인한 뒤 초안을 다시 저장해 주세요.`,
        });
        return;
      }
      // 게시·복원 거절은 직전 공개본과 현재 초안이 그대로다. 게시 이력은 남겨 다른 게시본을 고를 수 있게 한다
      const rejection = pageDocumentWriteRejection(cause, action, imageEditing);
      if (rejection) {
        complete(controller, { ...view, message: rejection });
        return;
      }
      const denied = accessDeniedOf(cause);
      if (!preview || denied || (cause instanceof ApiError && cause.status === 404)) {
        setPublications(null);
        setLatestPublication(undefined);
      }
      const message =
        denied === 'unauthorized'
          ? `로그인이 만료되어 ${action}하지 못했습니다. 다시 로그인한 뒤 최신 초안을 조회해 주세요.`
          : denied === 'forbidden'
            ? `${action}할 권한이 없습니다.`
            : `${action} 결과를 확인하지 못했습니다. 최신 초안과 게시 이력을 다시 조회해 주세요.`;
      complete(controller, { ...view, kind: 'review', latest: null, message });
    }
  }

  function applyLatest() {
    if (pending.current || view.kind !== 'review' || !view.latest) return;
    setView(openDraft(view.latest, sampleReferences, '최신 초안을 적용했습니다.'));
  }

  return {
    view,
    generation: view.kind === 'unopened' ? 0 : view.generation,
    operation,
    schemaVersion,
    dirty,
    writeProblem,
    cooldownMessage,
    editItems,
    reread,
    save,
    applyLatest,
    publications,
    latestPublication,
    loadPublications,
    restorationPreview:
      view.kind === 'ready' && restorationPreview?.baseVersion === view.base.version
        ? restorationPreview
        : null,
    reviewRestoration,
    cancelRestoration,
    changePublication,
  };
}
