import { ApiError } from '@cf/api-client';
import { useCallback, useEffect, useRef, useState } from 'react';
import {
  draftTextProblem,
  draftWriteProblem,
  isDraftConflict,
  readDraft,
  saveDraft,
  type DraftSnapshot,
} from '@/app/grid-preview-prototype/grid-preview-draft';
import {
  toDocument,
  toEditorBlocks,
  type EditorBlock,
} from '@/app/grid-preview-prototype/grid-preview-model';
import { previewCooldownSec } from '@/lib/display/errors';

type DraftView =
  | { kind: 'unopened'; message: string }
  | (OpenDraft & ({ kind: 'ready' } | { kind: 'review'; latest: DraftSnapshot | null }));

type OpenDraft = { base: DraftSnapshot; items: EditorBlock[]; message: string };
type Operation = '초안 조회 중…' | '초안 저장 중…' | null;

const READING = '초안 조회 중…';
const READ_ERROR = '최신 초안을 조회하지 못했습니다. 다시 조회해 주세요.';
const REVIEW = '최신 초안을 적용하면 현재 편집 내용이 바뀝니다.';

function openDraft(base: DraftSnapshot, message = ''): DraftView {
  return { kind: 'ready', base, items: toEditorBlocks(base.document), message };
}

async function fetchLatest(
  fetchImpl: typeof fetch,
  signal: AbortSignal,
  base?: DraftSnapshot,
): Promise<DraftSnapshot | null> {
  try {
    const latest = await readDraft(fetchImpl, signal);
    if (
      base &&
      (latest.slug !== base.slug ||
        latest.version < base.version ||
        (latest.version === base.version &&
          (latest.title !== base.title || latest.documentJson !== base.documentJson)))
    ) {
      return null;
    }
    return latest;
  } catch {
    return null;
  }
}

export function useGridPreviewDraft(fetchImpl: typeof fetch) {
  const [view, setView] = useState<DraftView>({ kind: 'unopened', message: '' });
  const [operation, setOperation] = useState<Operation>(READING);
  const [cooldownMessage, setCooldownMessage] = useState<string | null>(null);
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
      const initial = await fetchLatest(fetchImpl, controller.signal);
      complete(
        controller,
        initial ? openDraft(initial) : { kind: 'unopened', message: READ_ERROR },
      );
    });
    return () => {
      pending.current?.abort();
      pending.current = null;
      if (cooldownTimer.current !== null) clearTimeout(cooldownTimer.current);
    };
  }, [fetchImpl, complete]);

  const documentJson = view.kind === 'unopened' ? '' : JSON.stringify(toDocument(view.items));
  const dirty = view.kind !== 'unopened' && documentJson !== JSON.stringify(view.base.document);
  const writeProblem =
    view.kind === 'ready'
      ? (draftTextProblem(view.items) ?? draftWriteProblem(view.base.version, documentJson))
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
    const latest = await fetchLatest(
      fetchImpl,
      controller.signal,
      view.kind === 'unopened' ? undefined : view.base,
    );
    if (view.kind === 'unopened') {
      complete(controller, latest ? openDraft(latest) : { kind: 'unopened', message: READ_ERROR });
    } else if (!latest) {
      complete(controller, { ...view, kind: 'review', latest, message: READ_ERROR });
    } else if (latest.version === view.base.version) {
      complete(controller, {
        kind: 'ready',
        base: latest,
        items: view.items,
        message: '최신 초안을 확인했습니다.',
      });
    } else if (view.kind === 'ready' && !dirty) {
      complete(controller, openDraft(latest, '최신 초안을 불러왔습니다.'));
    } else {
      complete(controller, { ...view, kind: 'review', latest, message: REVIEW });
    }
  }

  async function save() {
    if (view.kind !== 'ready' || !dirty || writeProblem || cooldownTimer.current !== null) return;
    const controller = start('초안 저장 중…');
    if (!controller) return;
    try {
      const base = await saveDraft(fetchImpl, controller.signal, view.base, view.items);
      complete(controller, { ...view, base, message: '초안을 저장했습니다.' });
    } catch (cause) {
      if (controller.signal.aborted) return;
      if (isDraftConflict(cause)) {
        setOperation(READING);
        const latest = await fetchLatest(fetchImpl, controller.signal, view.base);
        if (latest?.version === view.base.version) {
          complete(controller, {
            ...view,
            base: latest,
            message:
              '다른 저장 요청과 충돌했습니다. 최신 버전은 그대로입니다. 현재 편집을 다시 저장할 수 있습니다.',
          });
          return;
        }
        const message = `다른 저장 요청과 충돌했습니다. ${latest ? REVIEW : READ_ERROR}`;
        complete(controller, { ...view, kind: 'review', latest, message });
        return;
      }
      if (cause instanceof ApiError && cause.kind === 'rateLimited') {
        setCooldownMessage(cause.message);
        cooldownTimer.current = setTimeout(
          () => {
            cooldownTimer.current = null;
            setCooldownMessage(null);
          },
          previewCooldownSec(cause.retryAfterSec) * 1000,
        );
        complete(controller, { ...view, message: '' });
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

  function applyLatest() {
    if (pending.current || view.kind !== 'review' || !view.latest) return;
    setView(openDraft(view.latest, '최신 초안을 적용했습니다.'));
  }

  return {
    view,
    operation,
    dirty,
    writeProblem,
    cooldownMessage,
    editItems,
    reread,
    save,
    applyLatest,
  };
}
