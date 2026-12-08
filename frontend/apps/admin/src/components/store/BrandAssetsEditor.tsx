'use client';

import { apiFetch, type PageResponse } from '@cf/api-client';
import { Button, cx, FieldError } from '@cf/ui';
import { useCallback, useEffect, useId, useRef, useState, type FormEvent } from 'react';
import { AccessNotice } from '@/components/AccessNotice';
import { StoreSettingsHelp } from '@/components/store/StoreSettingsHelp';
import {
  accessDeniedOf,
  FORBIDDEN_INLINE,
  LOAD_FAILED,
  type AccessDenied,
  type FormErrors,
} from '@/lib/api-errors';
import {
  CHECK_FIELDS,
  PUBLISH_RELOAD_FAILED,
  publishNeedsReload,
  publishOutcome,
  writeFailure,
} from '@/lib/brand-assets/errors';
import {
  brandStateOf,
  changeCount,
  draftBodyOf,
  draftErrors,
  formOf,
  isDirty,
  publicStateText,
  SLOT_KEYS,
  SLOT_KIND,
  SLOTS,
  type BrandForm,
  type SlotKey,
} from '@/lib/brand-assets/form';
import { checkBrandPng, uploadBrandImage, uploadFailure } from '@/lib/brand-assets/upload';
import {
  BRAND_ASSETS_HISTORY_PATH,
  BRAND_ASSETS_PATH,
  BRAND_ASSETS_PUBLISH_PATH,
  LIMITS,
  type BrandAssets,
  type BrandAssetsDetail,
  type BrandPublication,
  type BrandPublishRequest,
} from '@/lib/brand-assets/types';
import {
  BACKDROP_LABELS,
  GuardedButton,
  GUARDED_CLASS,
  PublicationHistory,
  PublishConfirm,
  SlotEditor,
  type Backdrop,
  type SlotUpload,
} from './BrandAssetsParts';
import { leavesScreen } from './StoreNavigationParts';

type Load =
  | { kind: 'loading' }
  | { kind: 'denied'; denied: AccessDenied }
  | { kind: 'loadFailed' }
  /** base — 서버의 최신 상세. 입력(form)은 따로 들고 다시 읽어도 지우지 않는다 */
  | { kind: 'ready'; base: BrandAssetsDetail };

type History =
  | { kind: 'loading' }
  | { kind: 'failed'; message: string }
  | { kind: 'ready'; rows: BrandPublication[]; page: number; totalPages: number };

type Notice = { tone: 'info' | 'error'; text: string };
type Pending = 'save' | 'publish' | 'restore';

export const UNSAVED_LEAVE = '저장하지 않은 브랜드 이미지 변경이 사라집니다. 이 화면을 떠날까요?';

const IDLE: SlotUpload = { uploading: false, error: null };
const IDLE_UPLOADS: Record<SlotKey, SlotUpload> = { logo: IDLE, darkLogo: IDLE, icon: IDLE };

const loadDetail = () => apiFetch<BrandAssetsDetail>(BRAND_ASSETS_PATH);
const loadHistory = (page: number) =>
  apiFetch<PageResponse<BrandPublication>>(
    `${BRAND_ASSETS_HISTORY_PATH}?page=${page}&size=${LIMITS.historyPage}`,
  );

const toggleButton = (active: boolean) =>
  cx(
    'rounded-md border px-3 py-1 text-sm',
    active ? 'border-primary bg-primary text-primary-fg' : 'border-border bg-bg text-fg',
  );

/**
 * 쇼핑몰 설정 > 브랜드 이미지(#601 · BE #598). 메인 로고 · 어두운 배경용 로고 · 사이트 아이콘을 올리고 초안으로 저장한 뒤 게시한다.
 * - 이미지를 고르면 PNG · 1MB 를 먼저 보고 곧바로 올린다(초안은 바뀌지 않는다). 올리는 동안 저장 · 게시를 막는다.
 * - 초안 저장(`PUT`)은 스토어프론트를 바꾸지 않는다. 게시(`POST /publication`)만 공개한다. 되돌리기는 과거 게시본을 다시 게시하고 초안은 그대로 둔다.
 * - 409 · 결과 모름은 자동으로 다시 보내지 않는다. 저장은 입력을 지키고 최신 상세를 다시 읽고, 게시 · 되돌리기는 다시 읽어
 *   공개 상태가 원하던 것이면 성공으로 본다(`publishOutcome`). 흐름 · 문구는 푸터 · 메뉴 편집기와 같다.
 */
export function BrandAssetsEditor() {
  const id = useId();
  const [load, setLoad] = useState<Load>({ kind: 'loading' });
  const [form, setForm] = useState<BrandForm>(formOf(null));
  const [errors, setErrors] = useState<FormErrors>({});
  const [notice, setNotice] = useState<Notice | null>(null);
  const [conflict, setConflict] = useState(false);
  const [publishing, setPublishing] = useState(false);
  const [discarding, setDiscarding] = useState(false);
  const [pending, setPending] = useState<Pending | null>(null);
  const [uploads, setUploads] = useState<Record<SlotKey, SlotUpload>>(IDLE_UPLOADS);
  const [backdrop, setBackdrop] = useState<Backdrop>('checker');
  const [history, setHistory] = useState<History>({ kind: 'loading' });
  const [restoring, setRestoring] = useState<string | null>(null);
  const [restoreErrors, setRestoreErrors] = useState<string[]>([]);
  const [publishErrors, setPublishErrors] = useState<string[]>([]);
  const [loadingMore, setLoadingMore] = useState(false);
  const sending = useRef(false);
  const controllers = useRef<Partial<Record<SlotKey, AbortController>>>({});
  /** 이력 요청 세대 — 새로 읽기를 시작하면 늦게 온 이전 응답(첫 쪽 · 더 보기)을 버린다 */
  const historyGen = useRef(0);
  /** 다음 렌더 뒤 포커스를 보낼 곳(앞에서부터 있는 것) */
  const focusTarget = useRef<string[] | null>(null);

  const refreshHistory = useCallback(() => {
    const generation = ++historyGen.current;
    setLoadingMore(false);
    loadHistory(0).then(
      (page) => {
        if (generation !== historyGen.current) return;
        setHistory({
          kind: 'ready',
          rows: page.contents,
          page: page.page,
          totalPages: page.totalPages,
        });
      },
      (cause: unknown) => {
        if (generation !== historyGen.current) return;
        setHistory({
          kind: 'failed',
          message: accessDeniedOf(cause) === 'forbidden' ? FORBIDDEN_INLINE : LOAD_FAILED,
        });
      },
    );
  }, []);

  const start = useCallback(() => {
    loadDetail().then(
      (base) => {
        setLoad({ kind: 'ready', base });
        setForm(formOf(base.draft));
        refreshHistory();
      },
      (cause: unknown) => {
        const denied = accessDeniedOf(cause);
        setLoad(denied ? { kind: 'denied', denied } : { kind: 'loadFailed' });
      },
    );
  }, [refreshHistory]);

  useEffect(() => {
    start();
  }, [start]);

  // 칸이 사라지면(화면 이탈) 진행 중인 업로드를 취소한다
  useEffect(() => {
    const active = controllers.current;
    return () => {
      for (const controller of Object.values(active)) controller?.abort();
    };
  }, []);

  const base = load.kind === 'ready' ? load.base : null;
  const uploading = SLOT_KEYS.some((key) => uploads[key].uploading);
  const dirty = load.kind === 'ready' && isDirty(form, base);

  // 저장하지 않은 변경 · 올리는 중이면 떠나기 전에 묻는다 — 메뉴 편집기와 같다(브라우저 뒤로 가기는 막지 못한다)
  useEffect(() => {
    if (!dirty && !uploading) return;
    const warn = (event: BeforeUnloadEvent) => event.preventDefault();
    const guard = (event: MouseEvent) => {
      if (event.defaultPrevented || event.button !== 0 || !(event.target instanceof Element))
        return;
      const anchor = event.target.closest('a[href]');
      if (!(anchor instanceof HTMLAnchorElement)) return;
      const modified = event.metaKey || event.ctrlKey || event.shiftKey || event.altKey;
      if (!leavesScreen(anchor, window.location, modified)) return;
      if (!window.confirm(UNSAVED_LEAVE)) event.preventDefault();
    };
    window.addEventListener('beforeunload', warn);
    document.addEventListener('click', guard, true);
    return () => {
      window.removeEventListener('beforeunload', warn);
      document.removeEventListener('click', guard, true);
    };
  }, [dirty, uploading]);

  // 확인 상자가 닫히면 연 버튼으로, 그 버튼이 없어졌으면 다음 후보(화면 · 이력 제목)로 포커스를 돌려준다
  useEffect(() => {
    const wanted = focusTarget.current;
    if (!wanted) return;
    focusTarget.current = null;
    for (const selector of wanted) {
      const element = document.querySelector<HTMLElement>(selector);
      if (element) {
        element.focus();
        return;
      }
    }
  });

  if (load.kind === 'loading') return <p className="text-sm text-muted-fg">불러오는 중…</p>;
  if (load.kind === 'denied') return <AccessNotice denied={load.denied} />;
  if (load.kind === 'loadFailed')
    return (
      <div role="alert" className="flex items-center gap-4">
        <p className="text-sm text-danger">{LOAD_FAILED}</p>
        <Button
          variant="secondary"
          onClick={() => {
            setLoad({ kind: 'loading' });
            start();
          }}
        >
          다시 불러오기
        </Button>
      </div>
    );

  const current = load.base;
  const busy = pending !== null;
  const locked = busy || publishing;

  const setUpload = (key: SlotKey, next: SlotUpload) =>
    setUploads((prev) => ({ ...prev, [key]: next }));

  const cancelUploads = () => {
    // 객체를 바꾸지 않고 비운다 — 화면 이탈 정리(위 effect)가 같은 객체를 본다
    for (const key of SLOT_KEYS) {
      controllers.current[key]?.abort();
      delete controllers.current[key];
    }
    setUploads(IDLE_UPLOADS);
  };

  const edit = (next: BrandForm) => {
    setForm(next);
    setNotice(null);
    setDiscarding(false);
  };

  const pick = async (key: SlotKey, file: File) => {
    controllers.current[key]?.abort();
    const controller = new AbortController();
    controllers.current[key] = controller;
    setUpload(key, { uploading: true, error: null });
    setNotice(null);
    const problem = await checkBrandPng(file);
    if (controller.signal.aborted) return;
    if (problem) {
      delete controllers.current[key];
      setUpload(key, { uploading: false, error: problem });
      return;
    }
    uploadBrandImage(SLOT_KIND[key], file, controller.signal).then(
      (uploaded) => {
        if (controller.signal.aborted) return;
        delete controllers.current[key];
        setForm((prev) => ({
          ...prev,
          [key]: { ...uploaded, altText: prev[key]?.altText ?? '' },
        }));
        setUpload(key, IDLE);
        setDiscarding(false);
        setNotice({
          tone: 'info',
          text: `${SLOTS[key].title} 이미지를 올렸습니다. 초안을 저장하고 게시해야 쇼핑몰에 보입니다.`,
        });
      },
      (cause: unknown) => {
        if (controller.signal.aborted) return;
        delete controllers.current[key];
        setUpload(key, { uploading: false, error: uploadFailure(key, cause) });
      },
    );
  };

  const begin = (kind: Pending) => {
    if (sending.current) return false;
    sending.current = true;
    setPending(kind);
    return true;
  };
  const release = () => {
    sending.current = false;
    setPending(null);
  };

  /** 저장 · 게시 성공 — 화면을 서버 초안으로 맞춘다 */
  const applied = (next: BrandAssetsDetail, message: string) => {
    setLoad({ kind: 'ready', base: next });
    setForm(formOf(next.draft));
    setErrors({});
    setConflict(false);
    setNotice({ tone: 'info', text: message });
  };

  /** 경합 · 결과 모름 — 입력은 두고 기준 상세만 바꾼다(다음 저장은 최신 version 으로) */
  const rebase = (message: string, isConflict: boolean) => {
    setNotice({ tone: 'error', text: message });
    return loadDetail().then(
      (next) => {
        setLoad({ kind: 'ready', base: next });
        setConflict(isConflict);
        refreshHistory();
      },
      (cause: unknown) => {
        const denied = accessDeniedOf(cause);
        if (denied === 'forbidden') setLoad({ kind: 'denied', denied });
        else setNotice({ tone: 'error', text: `${message} ${LOAD_FAILED}` });
      },
    );
  };

  const save = (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    // 저장 버튼은 aria-disabled 라 눌려서 제출될 수 있다 — 같은 조건으로 막는다
    if (locked || uploading || !dirty) return;
    const invalid = draftErrors(form);
    if (Object.keys(invalid).length > 0) {
      setErrors({ ...invalid, form: [CHECK_FIELDS] });
      setNotice(null);
      return;
    }
    if (!begin('save')) return;
    setErrors({});
    setNotice(null);
    apiFetch<BrandAssetsDetail>(BRAND_ASSETS_PATH, {
      method: 'PUT',
      json: draftBodyOf(form, current.version),
    }).then(
      (next) => {
        release();
        applied(next, '초안을 저장했습니다. 게시하기 전까지 쇼핑몰에는 보이지 않습니다.');
      },
      (cause: unknown) => {
        const failure = writeFailure(cause);
        if (failure.kind === 'access') {
          release();
          setLoad({ kind: 'denied', denied: failure.denied });
        } else if (failure.kind === 'reload') {
          void rebase(failure.notice, failure.conflict).finally(release);
        } else {
          release();
          setErrors(failure.errors);
        }
      },
    );
  };

  /**
   * 게시 · 되돌리기 공통. 실패가 다시 읽기 대상이면(409 · 결과 모름) 다시 읽어 공개 상태가 `intended` 이면 성공이다.
   * 되돌리기는 초안을 건드리지 않는다 — 입력이 저장본과 같았을 때만 화면을 다시 읽은 초안으로 맞춘다.
   */
  const publishWith = (
    mode: 'publish' | 'restore',
    body: BrandPublishRequest,
    intended: BrandAssets,
    doneMessage: string,
    showErrors: (messages: string[]) => void,
  ) => {
    if (!begin(mode)) return;
    setRestoreErrors([]);
    setPublishErrors([]);
    setNotice(null);
    const wasClean = !isDirty(form, current);
    const beforeVersion = current.version;
    const restoreVersion = body.restoreVersion;
    /** 확인 상자가 닫힌 뒤 포커스 — 연 버튼, 없으면 이력 · 화면 제목 */
    const closeFocus = () => {
      focusTarget.current =
        mode === 'publish'
          ? ['[data-focus="publish-open"]', '[data-brand-title]']
          : [`[data-restore-open="${restoreVersion}"]`, '[data-history-title]'];
    };
    const done = (next: BrandAssetsDetail) => {
      release();
      setPublishing(false);
      setRestoring(null);
      closeFocus();
      if (mode === 'publish' || wasClean) applied(next, doneMessage);
      else {
        setLoad({ kind: 'ready', base: next });
        setConflict(false);
        setNotice({ tone: 'info', text: doneMessage });
      }
      refreshHistory();
    };
    const failed = (failure: Exclude<ReturnType<typeof writeFailure>, { kind: 'reload' }>) => {
      if (failure.kind === 'access') setLoad({ kind: 'denied', denied: failure.denied });
      else showErrors(failure.errors.form ?? [CHECK_FIELDS]);
    };
    apiFetch<BrandAssetsDetail>(BRAND_ASSETS_PUBLISH_PATH, { method: 'POST', json: body }).then(
      done,
      (cause: unknown) => {
        if (!publishNeedsReload(cause)) {
          release();
          const failure = writeFailure(cause, mode);
          if (failure.kind !== 'reload') failed(failure);
          return;
        }
        setPublishing(false);
        setRestoring(null);
        closeFocus();
        loadDetail().then(
          (next) => {
            const outcome = publishOutcome(cause, next, intended, mode, beforeVersion);
            if (outcome.kind === 'done') {
              done(next);
              return;
            }
            release();
            if (outcome.kind === 'reload') {
              setLoad({ kind: 'ready', base: next });
              if (outcome.resetForm || wasClean) setForm(formOf(next.draft));
              setErrors({});
              setConflict(false);
              setNotice({ tone: 'error', text: outcome.notice });
              refreshHistory();
            } else failed(outcome);
          },
          (loadCause: unknown) => {
            release();
            const denied = accessDeniedOf(loadCause);
            if (denied === 'forbidden') setLoad({ kind: 'denied', denied });
            else setNotice({ tone: 'error', text: `${PUBLISH_RELOAD_FAILED} ${LOAD_FAILED}` });
          },
        );
      },
    );
  };

  const publish = () =>
    publishWith(
      'publish',
      { expectedVersion: current.version },
      current.draft,
      '게시했습니다. 쇼핑몰 헤더와 브라우저 탭 아이콘은 다음에 여는 화면부터 반영됩니다.',
      setPublishErrors,
    );

  const restore = (row: BrandPublication) =>
    publishWith(
      'restore',
      { expectedVersion: current.version, restoreVersion: row.version },
      row.assets,
      '선택한 게시본으로 되돌렸습니다. 다음에 여는 화면부터 반영됩니다. 편집 중인 초안은 그대로입니다.',
      setRestoreErrors,
    );

  /** 이력 더 보기 — 불러오는 동안 막고, 그 사이 새로 읽기가 시작됐으면 늦게 온 응답을 버린다 */
  const loadMore = () => {
    if (history.kind !== 'ready' || loadingMore) return;
    const generation = historyGen.current;
    setLoadingMore(true);
    loadHistory(history.page + 1).then(
      (page) => {
        if (generation !== historyGen.current) return;
        setLoadingMore(false);
        setHistory((prev) => {
          if (prev.kind !== 'ready') return prev;
          const seen = new Set(prev.rows.map((row) => row.version));
          return {
            kind: 'ready',
            rows: [...prev.rows, ...page.contents.filter((row) => !seen.has(row.version))],
            page: page.page,
            totalPages: page.totalPages,
          };
        });
      },
      () => {
        if (generation !== historyGen.current) return;
        setLoadingMore(false);
        setRestoreErrors([LOAD_FAILED]);
      },
    );
  };

  const state = brandStateOf(form, current);
  const changes = dirty ? changeCount(form, current) : 0;

  return (
    <div className="flex max-w-6xl flex-col gap-6">
      <div className="flex flex-col gap-1">
        <h1 data-brand-title tabIndex={-1} className="text-xl font-semibold outline-none">
          브랜드 이미지
        </h1>
        <p className="text-sm text-muted-fg">
          쇼핑몰 맨 위에 보이는 로고와 브라우저 탭 · 휴대폰 홈 화면 아이콘을 바꿉니다. 이미지를
          올리고 초안을 저장해도 고객에게는 보이지 않고, <strong>게시</strong>해야 쇼핑몰이
          바뀝니다.
        </p>
      </div>

      <StoreSettingsHelp screen="brand" />

      <div className="flex flex-wrap items-center gap-x-4 gap-y-2">
        <p role="status" className="text-sm" data-state={state}>
          {publicStateText(state, current)}
          {dirty && ` 바뀐 칸 ${changes}개.`}
        </p>
        {dirty && !discarding && (
          <button
            type="button"
            data-focus="discard-open"
            className={cx('text-sm underline underline-offset-4', GUARDED_CLASS)}
            aria-disabled={locked || undefined}
            onClick={() => {
              if (locked) return;
              setDiscarding(true);
              focusTarget.current = ['[data-focus="discard-cancel"]'];
            }}
          >
            저장하지 않은 변경 버리기
          </button>
        )}
        {dirty && discarding && (
          <span
            role="alertdialog"
            aria-label="변경 버리기 확인"
            className="flex items-center gap-3 text-sm"
          >
            마지막으로 저장한 초안으로 돌아갈까요?
            <button
              type="button"
              className={cx(
                'font-medium text-danger underline-offset-4 hover:underline',
                GUARDED_CLASS,
              )}
              aria-disabled={locked || undefined}
              onClick={() => {
                if (locked) return;
                cancelUploads();
                setForm(formOf(current.draft));
                setErrors({});
                setDiscarding(false);
                setConflict(false);
                setNotice({ tone: 'info', text: '저장하지 않은 변경을 버렸습니다.' });
                // 연 버튼은 변경이 없어져 사라진다 — 화면 제목으로
                focusTarget.current = ['[data-brand-title]'];
              }}
            >
              버리기
            </button>
            <button
              type="button"
              data-focus="discard-cancel"
              className="underline-offset-4 hover:underline"
              onClick={() => {
                setDiscarding(false);
                focusTarget.current = ['[data-focus="discard-open"]', '[data-brand-title]'];
              }}
            >
              취소
            </button>
          </span>
        )}
      </div>

      {notice && (
        <p
          role={notice.tone === 'error' ? 'alert' : 'status'}
          className={cx('text-sm', notice.tone === 'error' ? 'text-danger' : 'text-fg')}
        >
          {notice.text}
        </p>
      )}

      {conflict && (
        <div className="flex flex-wrap items-center gap-3 rounded-md border border-border px-4 py-3 text-sm">
          <span>
            다른 관리자가 저장한 최신 초안을 불러왔습니다. 내 입력을 버리고 최신 초안으로 바꿀 수
            있습니다.
          </span>
          <Button
            variant="secondary"
            onClick={() => {
              cancelUploads();
              setForm(formOf(current.draft));
              setConflict(false);
              setErrors({});
              setNotice({ tone: 'info', text: '최신 초안으로 바꿨습니다.' });
            }}
          >
            최신 값으로 바꾸기
          </Button>
        </div>
      )}

      {state === 'empty' && (
        <p className="rounded-md bg-muted px-4 py-3 text-sm">
          아직 등록한 이미지가 없습니다. 먼저 <strong>메인 로고</strong>를 올려 보세요. 배경이
          투명한 PNG 를 올리면 아래 헤더 미리보기에서 실제 크기로 확인할 수 있습니다.
        </p>
      )}

      <div role="group" aria-label="미리보기 배경" className="flex flex-wrap items-center gap-2">
        <span className="text-sm text-muted-fg">미리보기 배경</span>
        {(['checker', 'light', 'dark'] as const).map((value) => (
          <button
            key={value}
            type="button"
            aria-pressed={backdrop === value}
            className={toggleButton(backdrop === value)}
            onClick={() => setBackdrop(value)}
          >
            {BACKDROP_LABELS[value]}
          </button>
        ))}
      </div>

      <form noValidate onSubmit={save} className="flex flex-col gap-6">
        {SLOT_KEYS.map((key) => (
          <SlotEditor
            key={key}
            slot={key}
            value={form[key]}
            upload={uploads[key]}
            errors={errors}
            locked={locked}
            backdrop={backdrop}
            onPick={(file) => void pick(key, file)}
            onAltText={(altText) => {
              const value = form[key];
              if (!value) return;
              const next = { ...form, [key]: { ...value, altText } };
              edit(next);
              if (errors[`${key}.altText`]) {
                const rest = { ...errors };
                delete rest[`${key}.altText`];
                setErrors(rest);
              }
            }}
            onRemove={() => {
              controllers.current[key]?.abort();
              delete controllers.current[key];
              setUpload(key, IDLE);
              edit({ ...form, [key]: null });
            }}
          />
        ))}

        <FieldError messages={errors.form ?? []} />
        <div className="flex flex-col gap-1">
          <div>
            <Button
              type="submit"
              className={GUARDED_CLASS}
              aria-disabled={locked || uploading || !dirty || undefined}
            >
              {pending === 'save' ? '저장 중…' : '초안 저장 (공개 안 됨)'}
            </Button>
          </div>
          <p className="text-xs text-muted-fg">
            {uploading
              ? '이미지를 올리는 중입니다. 다 올라간 뒤 저장할 수 있습니다.'
              : '저장해도 쇼핑몰은 바뀌지 않습니다. 게시할 때만 바뀝니다.'}
          </p>
        </div>
      </form>

      <section aria-label="게시" className="flex flex-col gap-2 border-t border-border pt-6">
        {state === 'published' && <p className="text-sm">저장한 초안이 이미 공개 중입니다.</p>}
        {state === 'empty' && (
          <p className="text-sm text-muted-fg">
            게시할 초안이 없습니다. 이미지를 올리고 저장해 주세요.
          </p>
        )}
        {state === 'dirty' && (
          <p className="text-sm text-muted-fg">
            저장하지 않은 변경이 있습니다. 게시는 저장한 초안만 할 수 있으니 먼저 초안을 저장해
            주세요.
          </p>
        )}
        {state === 'unpublished' && !publishing && (
          <div>
            <GuardedButton
              data-focus="publish-open"
              blocked={locked || uploading}
              onPress={() => {
                setPublishing(true);
                setPublishErrors([]);
              }}
            >
              저장한 초안 게시하기…
            </GuardedButton>
          </div>
        )}
        {state === 'unpublished' && publishing && (
          <>
            <PublishConfirm
              form={formOf(current.draft)}
              pending={pending === 'publish'}
              onCancel={() => {
                setPublishing(false);
                setPublishErrors([]);
                focusTarget.current = ['[data-focus="publish-open"]', '[data-brand-title]'];
              }}
              onPublish={publish}
            />
            <FieldError messages={publishErrors} />
          </>
        )}
      </section>

      <section
        aria-labelledby={`${id}-history`}
        className="flex flex-col gap-3 border-t border-border pt-6"
      >
        <div className="flex flex-col gap-1">
          <h2
            id={`${id}-history`}
            data-history-title
            tabIndex={-1}
            className="font-semibold outline-none"
          >
            게시 이력
          </h2>
          <p className="text-xs text-muted-fg">
            예전 게시본으로 되돌리면 그 이미지가 다시 게시되어 다음에 여는 화면부터 보입니다. 편집
            중인 초안은 바뀌지 않습니다.
          </p>
        </div>
        <FieldError messages={restoreErrors} />
        {history.kind === 'loading' && <p className="text-sm text-muted-fg">불러오는 중…</p>}
        {history.kind === 'failed' && <p className="text-sm text-danger">{history.message}</p>}
        {history.kind === 'ready' && (
          <>
            <PublicationHistory
              rows={history.rows}
              currentVersion={current.publication?.version ?? null}
              confirming={restoring}
              pending={pending === 'restore'}
              locked={busy}
              onAsk={(version) => {
                setRestoring(version);
                setRestoreErrors([]);
              }}
              onCancel={() => {
                const version = restoring;
                setRestoring(null);
                focusTarget.current = [`[data-restore-open="${version}"]`, '[data-history-title]'];
              }}
              onRestore={restore}
            />
            {history.page + 1 < history.totalPages && (
              <div>
                <GuardedButton variant="secondary" blocked={loadingMore} onPress={loadMore}>
                  {loadingMore ? '불러오는 중…' : '이전 게시본 더 보기'}
                </GuardedButton>
              </div>
            )}
          </>
        )}
      </section>
    </div>
  );
}
