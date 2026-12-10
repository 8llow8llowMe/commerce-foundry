'use client';

import { Button, cx } from '@cf/ui';
import { useEffect, useId, useRef, useState } from 'react';
import { AccessNotice } from '@/components/AccessNotice';
import { FORBIDDEN_TITLE } from '@/lib/api-errors';
import { PREVIEW_WIDTHS, type PreviewDevice } from '@/lib/display/preview';
import {
  FONT_KEYS,
  isNextThemePublication,
  loadThemePreview,
  publishThemeDraft,
  restoreThemeDraft,
  sameThemeTokens,
  saveThemeDraft,
  themeContrastWarnings,
  themeDraftRequest,
  themeDraftVersion,
  themePublicationStateKnown,
  themePublicationTarget,
  type ContrastColor,
  type FontKey,
  type ThemePalette,
  type ThemePreviewDetail,
  type ThemePublicationTarget,
  type ThemeRestorationTarget,
  type ThemeTokens,
} from '@/lib/store-theme/preview';
import { StoreThemeHistory } from './StoreThemeHistory';
import { StoreThemeSample } from './StoreThemeSample';

const DEVICE_LABELS = {
  mobile: `모바일 ${PREVIEW_WIDTHS.mobile}px`,
  desktop: `PC ${PREVIEW_WIDTHS.desktop}px`,
} satisfies Record<PreviewDevice, string>;
const FONT_LABELS: Record<FontKey, string> = {
  '--cf-font-sans': '본문 글꼴',
  '--cf-font-display': '영문 제목 글꼴',
  '--cf-font-serif': '한글 문구 글꼴',
};
const COLOR_LABELS: Record<ContrastColor, string> = {
  fg: '본문',
  bg: '기본 배경',
  'muted-fg': '보조 글자',
  muted: '보조 배경',
  'primary-fg': '주요 버튼 글자',
  primary: '주요 색상',
  'accent-fg': '강조 글자',
  accent: '강조 배경',
  danger: '경고 글자',
};
const SWATCHES = [
  '--cf-color-bg',
  '--cf-color-fg',
  '--cf-color-muted',
  '--cf-color-primary',
  '--cf-color-accent',
  '--cf-color-danger',
] as const;

function revisionText(value: ThemePreviewDetail['version'], empty: string) {
  if (value === undefined) return '정보 없음';
  return value ?? empty;
}

function PaletteCard({
  label,
  colors,
  selected,
  onSelect,
}: {
  label: string;
  colors: ThemePalette;
  selected: boolean;
  onSelect: () => void;
}) {
  return (
    <button
      type="button"
      aria-pressed={selected}
      className={cx(
        'flex min-w-0 flex-col gap-2 rounded-md border px-3 py-2 text-left text-sm hover:bg-muted',
        selected ? 'border-primary bg-muted font-semibold' : 'border-border',
      )}
      onClick={onSelect}
    >
      <span>{label}</span>
      <span aria-hidden="true" className="flex">
        {SWATCHES.map((key) => (
          <span
            key={key}
            className="h-4 min-w-0 flex-1 border border-border"
            style={{ backgroundColor: colors[key] }}
          />
        ))}
      </span>
    </button>
  );
}

function ContrastNotice({ palette }: { palette: ThemePalette }) {
  const warnings = themeContrastWarnings(palette);
  return (
    <div role="status" className="rounded-md bg-muted p-3 text-sm">
      {warnings.length === 0 ? (
        <p>일반 텍스트 대비 조합 11개가 WCAG AA 4.5:1 기준을 충족합니다.</p>
      ) : (
        <>
          <p className="font-medium text-danger">WCAG AA 4.5:1에 미달하는 색상 조합이 있습니다.</p>
          <ul className="mt-1 list-disc space-y-1 pl-5">
            {warnings.map(({ foreground, background, ratio }) => (
              <li key={`${foreground}/${background}`}>
                {COLOR_LABELS[foreground]} / {COLOR_LABELS[background]}{' '}
                {(Math.floor(ratio * 100) / 100).toFixed(2)}:1
              </li>
            ))}
          </ul>
        </>
      )}
    </div>
  );
}

type ReloadContext = {
  action: 'save' | 'publish' | 'restore';
  reason: 'conflict' | 'unknownOutcome';
  publication?: ThemePublicationTarget;
};
type Confirmation =
  | { kind: 'publication'; detail: ThemePreviewDetail }
  | { kind: 'restoration'; detail: ThemePreviewDetail; target: ThemeRestorationTarget };
type WriteFeedback =
  | { kind: 'saved' }
  | { kind: 'published' | 'unchanged' }
  | { kind: 'restored'; revision: number }
  | ({ kind: 'updated' } & ReloadContext)
  | ({ kind: 'reload'; message: string } & ReloadContext)
  | { kind: 'error'; action: ReloadContext['action']; message: string };

const RELOAD_NOTICES = {
  save: {
    conflict: '다른 변경으로 초안 버전이 달라졌습니다.',
    unknownOutcome: '초안 저장 결과를 확인하지 못했습니다.',
  },
  publish: {
    conflict: '게시할 초안 상태가 변경되었습니다.',
    unknownOutcome: '테마 게시 결과를 확인하지 못했습니다.',
  },
  restore: {
    conflict: '복원할 초안 상태가 변경되었습니다.',
    unknownOutcome: '초안 복원 결과를 확인하지 못했습니다.',
  },
};

function PreviewControls({
  initialDetail,
  canSaveDraft,
}: {
  initialDetail: ThemePreviewDetail;
  canSaveDraft: boolean;
}) {
  const [detail, setDetail] = useState(initialDetail);
  // 충돌 후 서버 버전만 갱신하고, 선택이 참조하던 팔레트와 글꼴은 그대로 둔다.
  const [selectionDetail, setSelectionDetail] = useState(initialDetail);
  const { draft, colorPresets, fontPresets } = selectionDetail;
  const [colorId, setColorId] = useState<string | null>(
    draft ? null : (colorPresets[0]?.id ?? null),
  );
  const [fonts, setFonts] = useState<Partial<Record<FontKey, string>>>({});
  const [device, setDevice] = useState<PreviewDevice>('mobile');
  const [feedback, setFeedback] = useState<WriteFeedback | null>(null);
  const [busy, setBusy] = useState(false);
  const [confirmation, setConfirmation] = useState<Confirmation | null>(null);
  const [confirmedPublication, setConfirmedPublication] = useState<ThemePreviewDetail | null>(null);
  const confirmationId = useId();
  const activeRequest = useRef<AbortController | null>(null);
  const publicationPanel = useRef<HTMLElement>(null);
  const historyPanel = useRef<HTMLElement>(null);

  useEffect(() => () => activeRequest.current?.abort(), []);

  const active = colorId === null ? draft : colorPresets.find(({ id }) => id === colorId)?.colors;
  const tokens: ThemeTokens | null = active ? { ...active } : null;
  if (tokens) {
    for (const key of FONT_KEYS) {
      const selectedId = fonts[key];
      const stack = selectedId
        ? fontPresets[key].find(({ id }) => id === selectedId)?.stack
        : draft?.[key];
      if (stack) tokens[key] = stack;
      else delete tokens[key];
    }
  }

  const candidate = canSaveDraft && tokens ? themeDraftRequest(detail, tokens) : null;
  const needsReload = feedback?.kind === 'reload';
  const currentDraftMatches = !!(tokens && detail.draft && sameThemeTokens(tokens, detail.draft));
  const earlierDraft = draft && (!detail.draft || !sameThemeTokens(draft, detail.draft));
  const canPreviewLatest =
    detail.draft &&
    !currentDraftMatches &&
    (earlierDraft || !draft || feedback?.kind === 'updated');
  const alreadyPublished =
    detail.draft &&
    confirmedPublication?.draft &&
    detail.version === confirmedPublication.version &&
    detail.publishedRevision === confirmedPublication.publishedRevision &&
    sameThemeTokens(detail.draft, confirmedPublication.draft);
  const publication =
    canSaveDraft && !needsReload && !alreadyPublished
      ? themePublicationTarget(detail, tokens)
      : null;
  const awaitingConfirmation =
    publication !== null && confirmation?.kind === 'publication' && confirmation.detail === detail;
  const restoration =
    !needsReload && confirmation?.kind === 'restoration' && confirmation.detail === detail
      ? confirmation.target
      : null;
  const restoreFeedback =
    feedback?.kind === 'restored' ||
    (feedback && 'action' in feedback && feedback.action === 'restore');

  useEffect(() => {
    if (awaitingConfirmation) {
      publicationPanel.current
        ?.querySelector<HTMLButtonElement>('[data-publication-cancel]')
        ?.focus();
    }
  }, [awaitingConfirmation]);

  function selectPalette(id: string | null) {
    if (id === colorId) return;
    setColorId(id);
    setConfirmation(null);
    if (feedback?.kind === 'saved') setFeedback(null);
  }

  function previewLatestDraft() {
    if (activeRequest.current || !detail.draft) return;
    (restoreFeedback ? historyPanel : publicationPanel).current?.focus();
    setSelectionDetail(detail);
    setColorId(null);
    setFonts({});
    setConfirmation(null);
  }

  async function runThemeAction(action: (signal: AbortSignal) => Promise<void>) {
    if (!canSaveDraft || activeRequest.current) return;
    const controller = new AbortController();
    activeRequest.current = controller;
    setBusy(true);
    try {
      await action(controller.signal);
    } finally {
      activeRequest.current = null;
      if (!controller.signal.aborted) setBusy(false);
    }
  }

  async function loadLatestDraft(context: ReloadContext, signal: AbortSignal) {
    const { action, reason, publication: attemptedPublication } = context;
    const result = await loadThemePreview(signal);
    if (signal.aborted) return;
    if (
      result.kind === 'ready' &&
      (action === 'save'
        ? themeDraftVersion(result.detail) !== undefined
        : themePublicationStateKnown(result.detail))
    ) {
      setDetail(result.detail);
      if (attemptedPublication && isNextThemePublication(attemptedPublication, result.detail)) {
        setConfirmedPublication(result.detail);
      }
      setFeedback({ kind: 'updated', action, reason });
      return;
    }
    const message =
      result.kind === 'denied'
        ? result.denied === 'unauthorized'
          ? '로그인이 만료되었습니다. 새 탭에서 어드민에 다시 로그인해 주세요.'
          : FORBIDDEN_TITLE
        : '최신 초안을 불러오지 못했습니다.';
    setFeedback({ ...context, kind: 'reload', message });
  }

  function saveSelection() {
    if (candidate?.kind !== 'ready' || needsReload) return;
    void runThemeAction(async (signal) => {
      setConfirmation(null);
      setFeedback(null);
      const result = await saveThemeDraft(candidate, signal);
      if (signal.aborted) return;
      if (result.kind === 'saved') {
        setDetail(result.detail);
        setSelectionDetail(result.detail);
        setColorId(null);
        setFonts({});
        setFeedback({ kind: 'saved' });
      } else if (result.kind === 'conflict') {
        await loadLatestDraft({ action: 'save', reason: 'conflict' }, signal);
      } else if (result.kind === 'unknownOutcome') {
        setFeedback({
          kind: 'reload',
          action: 'save',
          reason: 'unknownOutcome',
          message: '최신 초안을 불러와 현재 선택과 비교해 주세요.',
        });
      } else if (result.kind === 'error') {
        setFeedback({ kind: 'error', action: 'save', message: result.message });
      }
    });
  }

  function confirmPublication() {
    if (!publication || !awaitingConfirmation) return;
    void runThemeAction(async (signal) => {
      publicationPanel.current?.focus();
      setConfirmation(null);
      setFeedback(null);
      const result = await publishThemeDraft(publication, signal);
      if (signal.aborted) return;
      if (result.kind === 'published' || result.kind === 'unchanged') {
        setDetail(result.detail);
        setConfirmedPublication(result.detail);
        setFeedback({ kind: result.kind });
      } else if (result.kind === 'conflict') {
        await loadLatestDraft({ action: 'publish', reason: 'conflict' }, signal);
      } else if (result.kind === 'unknownOutcome') {
        setFeedback({
          kind: 'reload',
          action: 'publish',
          reason: 'unknownOutcome',
          publication,
          message: '최신 초안과 게시 번호를 다시 불러와 확인해 주세요.',
        });
      } else if (result.kind === 'error') {
        setFeedback({ kind: 'error', action: 'publish', message: result.message });
      }
    });
  }

  function cancelPublication() {
    setConfirmation(null);
    publicationPanel.current
      ?.querySelector<HTMLButtonElement>('[data-publication-trigger]')
      ?.focus();
  }

  function selectRestoration(target: ThemeRestorationTarget | null) {
    if (activeRequest.current) return;
    if (!target) {
      setConfirmation((current) => (current?.kind === 'restoration' ? null : current));
    } else if (!needsReload && !target.matchesDraft) {
      setConfirmation({ kind: 'restoration', detail, target });
    }
  }

  function confirmRestoration() {
    if (!restoration || restoration.matchesDraft) return;
    void runThemeAction(async (signal) => {
      historyPanel.current?.focus();
      setConfirmation(null);
      setFeedback(null);
      const result = await restoreThemeDraft(restoration, signal);
      if (signal.aborted) return;
      if (result.kind === 'restored') {
        setDetail(result.detail);
        setSelectionDetail(result.detail);
        setColorId(null);
        setFonts({});
        setFeedback({ kind: 'restored', revision: restoration.revision });
      } else if (result.kind === 'conflict') {
        await loadLatestDraft({ action: 'restore', reason: 'conflict' }, signal);
      } else if (result.kind === 'unknownOutcome') {
        setFeedback({
          kind: 'reload',
          action: 'restore',
          reason: 'unknownOutcome',
          message: '최신 초안과 게시 번호를 다시 불러와 확인해 주세요.',
        });
      } else if (result.kind === 'error') {
        setFeedback({ kind: 'error', action: 'restore', message: result.message });
      }
    });
  }

  const writeFeedback = (
    <>
      {feedback?.kind === 'saved' && (
        <p role="status" className="text-sm text-muted-fg">
          초안을 저장했습니다.
        </p>
      )}
      {feedback?.kind === 'updated' && (
        <div role="status" className="text-sm text-muted-fg">
          <p>{RELOAD_NOTICES[feedback.action][feedback.reason]} 최신 상태를 불러왔습니다.</p>
          <p>
            {detail.draft === null
              ? '서버에 저장된 초안이 없습니다.'
              : currentDraftMatches
                ? '현재 선택과 최신 초안이 같습니다.'
                : feedback.action === 'save'
                  ? '현재 선택과 최신 초안이 다릅니다. 확인 후 필요하면 다시 저장해 주세요.'
                  : '현재 선택과 최신 초안이 다릅니다. 최신 초안으로 미리보기를 바꿔 확인해 주세요.'}
          </p>
        </div>
      )}
      {feedback?.kind === 'published' && (
        <p role="status" className="text-sm text-muted-fg">
          테마를 게시했습니다.
        </p>
      )}
      {feedback?.kind === 'unchanged' && (
        <p role="status" className="text-sm text-muted-fg">
          저장된 초안이 현재 게시본과 같아 게시 상태가 유지되었습니다.
        </p>
      )}
      {feedback?.kind === 'restored' && (
        <p role="status" className="text-sm text-muted-fg">
          게시 번호 {feedback.revision}의 테마를 초안으로 복원했습니다.
        </p>
      )}
      {feedback?.kind === 'error' && (
        <p role="alert" className="text-sm text-danger">
          {feedback.message}
        </p>
      )}
      {feedback?.kind === 'reload' && (
        <>
          <p role="alert" className="text-sm text-danger">
            {RELOAD_NOTICES[feedback.action][feedback.reason]} {feedback.message}
          </p>
          <Button
            variant="secondary"
            className="justify-self-start"
            disabled={busy}
            onClick={() =>
              void runThemeAction((signal) => {
                if (feedback.action === 'publish') publicationPanel.current?.focus();
                if (feedback.action === 'restore') historyPanel.current?.focus();
                return loadLatestDraft(feedback, signal);
              })
            }
          >
            최신 초안 다시 불러오기
          </Button>
        </>
      )}
    </>
  );

  return (
    <>
      {needsReload && feedback.action !== 'save' && (
        <p className="text-sm text-muted-fg">
          아래 버전과 게시 번호는 마지막으로 확인한 상태입니다.
        </p>
      )}
      <dl className="flex flex-wrap gap-x-8 gap-y-2 border-y border-border py-3 text-sm">
        <div className="flex items-baseline gap-2">
          <dt className="text-muted-fg">초안 버전</dt>
          <dd>{revisionText(detail.version, '미등록')}</dd>
        </div>
        <div className="flex items-baseline gap-2">
          <dt className="text-muted-fg">게시 번호</dt>
          <dd>{revisionText(detail.publishedRevision, '미게시')}</dd>
        </div>
      </dl>
      {!detail.draft && <p className="text-sm text-muted-fg">저장된 초안이 없습니다.</p>}
      {tokens ? (
        <div className="grid gap-6 xl:grid-cols-[minmax(15rem,20rem)_minmax(0,1fr)]">
          <div className="flex min-w-0 flex-col gap-5">
            <fieldset disabled={busy} className="min-w-0">
              <legend className="mb-2 font-medium">색상 프리셋</legend>
              <div className="grid grid-cols-2 gap-2">
                {draft && (
                  <PaletteCard
                    label={earlierDraft ? '이전 초안' : '저장된 초안'}
                    colors={draft}
                    selected={colorId === null}
                    onSelect={() => selectPalette(null)}
                  />
                )}
                {colorPresets.map(({ id, colors }) => (
                  <PaletteCard
                    key={id}
                    label={id === 'neutral' ? '중립' : id === 'navy' ? '네이비' : id}
                    colors={colors}
                    selected={id === colorId}
                    onSelect={() => selectPalette(id)}
                  />
                ))}
              </div>
            </fieldset>
            {canPreviewLatest && (
              <Button
                variant="secondary"
                disabled={busy || needsReload}
                onClick={previewLatestDraft}
              >
                최신 초안으로 미리보기
              </Button>
            )}
            <fieldset disabled={busy} className="grid min-w-0 gap-3">
              <legend className="mb-2 font-medium">글꼴 프리셋</legend>
              {FONT_KEYS.map((key) => (
                <label key={key} className="grid gap-1 text-sm">
                  {FONT_LABELS[key]}
                  <select
                    className="w-full rounded-md border border-border bg-bg px-2 py-2 text-fg"
                    value={fonts[key] ?? ''}
                    onChange={(event) => {
                      const id = event.currentTarget.value;
                      setFonts((current) => ({ ...current, [key]: id }));
                      setConfirmation(null);
                      if (feedback?.kind === 'saved') setFeedback(null);
                    }}
                  >
                    <option value="">
                      {draft?.[key] ? `초안 · ${draft[key]}` : '샘플 기본 글꼴'}
                    </option>
                    {draft?.[key] && <option value="default">샘플 기본 글꼴</option>}
                    {fontPresets[key].map(({ id, stack }) => (
                      <option key={id} value={id}>
                        {stack}
                      </option>
                    ))}
                  </select>
                </label>
              ))}
            </fieldset>
            <ContrastNotice palette={tokens} />
            {canSaveDraft && (
              <div className="flex flex-col items-start gap-2" aria-busy={busy}>
                <Button
                  disabled={busy || candidate?.kind !== 'ready' || needsReload}
                  onClick={saveSelection}
                >
                  초안 저장
                </Button>
                {candidate?.kind === 'version' && (
                  <p role="alert" className="text-sm text-danger">
                    초안 버전을 확인할 수 없습니다.
                  </p>
                )}
                {(candidate?.kind === 'font' || candidate?.kind === 'tokens') && (
                  <p role="alert" className="text-sm text-danger">
                    저장할 수 있는 색상과 글꼴을 다시 선택해 주세요.
                  </p>
                )}
                {!restoreFeedback && writeFeedback}
              </div>
            )}
            {canSaveDraft && (
              <section
                ref={publicationPanel}
                tabIndex={-1}
                aria-label="테마 게시"
                className="grid justify-items-start gap-2 border-t border-border pt-4"
                aria-busy={busy}
              >
                <p className="text-sm text-muted-fg">
                  {currentDraftMatches
                    ? '현재 미리보기는 저장된 초안과 같습니다.'
                    : '현재 미리보기를 게시하려면 먼저 초안으로 저장해 주세요.'}
                </p>
                {!needsReload && !themePublicationStateKnown(detail) && (
                  <p className="text-sm text-danger">
                    게시할 초안 버전과 게시 번호를 확인할 수 없습니다.
                  </p>
                )}
                {alreadyPublished && feedback?.kind !== 'unchanged' && (
                  <p className="text-sm text-muted-fg">저장된 초안이 현재 게시본과 같습니다.</p>
                )}
                <Button
                  data-publication-trigger
                  disabled={busy || !publication}
                  aria-expanded={awaitingConfirmation}
                  aria-controls={awaitingConfirmation ? confirmationId : undefined}
                  onClick={() => {
                    if (publication && !activeRequest.current) {
                      setConfirmation({ kind: 'publication', detail });
                    }
                  }}
                >
                  테마 게시
                </Button>
                {awaitingConfirmation && (
                  <fieldset
                    id={confirmationId}
                    disabled={busy}
                    className="grid gap-2 rounded-md border border-border p-3"
                  >
                    <legend className="px-1 text-sm font-medium">
                      초안 버전 {publication.expectedVersion} 게시 확인
                    </legend>
                    <p className="text-sm">이 버전의 저장된 색상과 글꼴을 스토어에 공개합니다.</p>
                    <div className="flex flex-wrap gap-2">
                      <Button
                        data-publication-cancel
                        variant="secondary"
                        onClick={cancelPublication}
                      >
                        취소
                      </Button>
                      <Button onClick={confirmPublication}>게시 확인</Button>
                    </div>
                  </fieldset>
                )}
              </section>
            )}
          </div>
          <section aria-labelledby="store-theme-sample" className="flex min-w-0 flex-col gap-3">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <h2 id="store-theme-sample" className="font-medium">
                샘플 미리보기
              </h2>
              <div role="group" aria-label="미리보기 화면 폭" className="flex flex-wrap gap-1">
                {(Object.keys(PREVIEW_WIDTHS) as PreviewDevice[]).map((key) => (
                  <Button
                    key={key}
                    variant={device === key ? 'primary' : 'secondary'}
                    aria-pressed={device === key}
                    onClick={() => setDevice(key)}
                  >
                    {DEVICE_LABELS[key]}
                  </Button>
                ))}
              </div>
            </div>
            <StoreThemeSample tokens={tokens} device={device} label={DEVICE_LABELS[device]} />
          </section>
        </div>
      ) : (
        <p role="status" className="text-sm text-muted-fg">
          미리 볼 수 있는 색상 프리셋이 없습니다.
        </p>
      )}
      {canSaveDraft && (
        <StoreThemeHistory
          panel={historyPanel}
          detail={detail}
          busy={busy}
          needsReload={needsReload}
          confirmation={restoration}
          replacesSelection={
            !!restoration &&
            !!tokens &&
            !currentDraftMatches &&
            !sameThemeTokens(tokens, restoration.tokens)
          }
          onSelect={selectRestoration}
          onConfirm={confirmRestoration}
        >
          {restoreFeedback && writeFeedback}
        </StoreThemeHistory>
      )}
    </>
  );
}

type Loaded = Awaited<ReturnType<typeof loadThemePreview>>;

export function StoreThemePreview({ canSaveDraft = false }: { canSaveDraft?: boolean }) {
  const [loaded, setLoaded] = useState<Loaded | null>(null);
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    const controller = new AbortController();
    void loadThemePreview(controller.signal).then((result) => {
      if (!controller.signal.aborted) setLoaded(result);
    });
    return () => controller.abort();
  }, [attempt]);

  return (
    <div className="flex flex-col gap-5">
      <div>
        <h1 className="text-xl font-semibold">스토어 테마 미리보기</h1>
        <p className="mt-1 text-sm text-muted-fg">
          {canSaveDraft
            ? '색상과 글꼴을 내부 샘플에서 확인하고, 초안을 저장하거나 게시할 수 있습니다.'
            : '색상과 글꼴을 내부 샘플에서 확인합니다. 선택은 이 화면에서만 적용됩니다.'}
        </p>
      </div>
      {!loaded && (
        <p role="status" className="text-sm text-muted-fg">
          테마를 불러오는 중입니다.
        </p>
      )}
      {loaded?.kind === 'denied' && <AccessNotice denied={loaded.denied} />}
      {(loaded?.kind === 'failed' || loaded?.kind === 'invalid') && (
        <div className="flex flex-wrap items-center gap-3">
          <p role="alert" className="text-sm text-danger">
            {loaded.kind === 'invalid'
              ? '테마 응답 형식이 올바르지 않습니다.'
              : '테마를 불러오지 못했습니다.'}
          </p>
          <Button
            variant="secondary"
            onClick={() => {
              setLoaded(null);
              setAttempt((current) => current + 1);
            }}
          >
            다시 시도
          </Button>
        </div>
      )}
      {loaded?.kind === 'ready' && (
        <PreviewControls initialDetail={loaded.detail} canSaveDraft={canSaveDraft} />
      )}
    </div>
  );
}
