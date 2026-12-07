'use client';

import { Button, FieldError, TextField } from '@cf/ui';
import {
  useCallback,
  useEffect,
  useId,
  useRef,
  useState,
  useSyncExternalStore,
  type MouseEvent,
} from 'react';
import { DisplayImageUploadButton } from '@/components/upload/DisplayImageUploadButton';
import { FORBIDDEN_INLINE } from '@/lib/api-errors';
import { DESCRIPTION_MAX } from '@/lib/product/create';
import {
  confirmedDescriptionImageUrl,
  descriptionEditorHtml,
  descriptionResourceUrl,
  type ResourceKind,
} from '@/lib/product/description-editor';
import { formatBytes, IMAGE_MAX_BYTES } from '@/lib/upload/image-upload';

const FORMAT_BUTTONS: { label: string; command: string; argument?: string }[] = [
  { label: '문단', command: 'formatBlock', argument: 'p' },
  { label: '제목 2', command: 'formatBlock', argument: 'h2' },
  { label: '제목 3', command: 'formatBlock', argument: 'h3' },
  { label: '굵게', command: 'bold' },
  { label: '글머리 기호', command: 'insertUnorderedList' },
  { label: '번호 목록', command: 'insertOrderedList' },
  { label: '줄바꿈', command: 'insertLineBreak' },
];

const IMAGE_UPLOAD_HINT = `JPG · PNG · WebP, ${formatBytes(IMAGE_MAX_BYTES)} 이하. 확정된 파일은 상품 저장과 별개로 공개됩니다. 주소를 확인하고 삽입을 눌러 주세요.`;

const subscribeNothing = () => () => {};
const clientReady = () => true;
const serverReady = () => false;

type ResourceDraft = { kind: ResourceKind; url: string; alt: string; error?: string };

function containsRange(editor: HTMLElement, range: Range | null): range is Range {
  return range !== null && editor.contains(range.commonAncestorContainer);
}

function editorRange(editor: HTMLElement): Range | null {
  const selection = editor.ownerDocument.getSelection();
  if (!selection || selection.rangeCount === 0) return null;
  const range = selection.getRangeAt(0);
  return containsRange(editor, range) ? range : null;
}

function preventLinkNavigation(event: MouseEvent<HTMLDivElement>) {
  if (event.target instanceof Element && event.target.closest('a')) event.preventDefault();
}

export function ProductDescriptionEditor({
  initialHtml = '',
  value,
  onChange,
  onImageUploadingChange,
  errors,
  disabled = false,
}: {
  /** 서버에서 정제한 편집 시작 값. 최신 내용으로 바꿀 때 편집기를 다시 마운트한다. */
  initialHtml?: string;
  value: string;
  onChange: (html: string) => void;
  onImageUploadingChange?: (uploading: boolean) => void;
  errors: readonly string[];
  disabled?: boolean;
}) {
  const id = useId();
  const editor = useRef<HTMLDivElement>(null);
  const resourcePanel = useRef<HTMLDivElement>(null);
  const selection = useRef<Range | null>(null);
  const lastPublished = useRef(value);
  // 화면의 정제·직렬화된 HTML과 폼의 원래 HTML은 다를 수 있다.
  const initial = useRef({ html: '', value });
  const attachEditor = useCallback((node: HTMLDivElement | null) => {
    editor.current = node;
    if (node) initial.current.html = node.innerHTML;
  }, []);
  // 이후 본문은 브라우저가 관리한다. 다시 그릴 때 초기 HTML로 덮으면 커서와 실행 취소 기록을 잃는다.
  const [initialContent] = useState(() => ({ __html: initialHtml }));
  const [draft, setDraft] = useState<ResourceDraft | null>(null);
  const [commandError, setCommandError] = useState('');
  const [uploadError, setUploadError] = useState('');
  const [imageUploading, setImageUploading] = useState(false);
  const hydrated = useSyncExternalStore(subscribeNothing, clientReady, serverReady);
  const invalid = errors.length > 0;
  const resourceKind = draft?.kind;

  useEffect(() => {
    const node = editor.current;
    if (!node) return;
    const remember = () => {
      const range = editorRange(node);
      if (range) selection.current = range.cloneRange();
    };
    node.ownerDocument.addEventListener('selectionchange', remember);
    return () => node.ownerDocument.removeEventListener('selectionchange', remember);
  }, []);

  useEffect(() => {
    if (resourceKind) resourcePanel.current?.querySelector('input')?.focus();
  }, [resourceKind]);

  function focusEditor(node: HTMLDivElement) {
    const lastRange = editorRange(node) ?? selection.current;
    node.focus();
    const current = node.ownerDocument.getSelection();
    if (!current) return;
    current.removeAllRanges();
    if (containsRange(node, lastRange)) current.addRange(lastRange);
    else current.collapse(node, node.childNodes.length);
  }

  function publish(node: HTMLDivElement) {
    const html =
      node.innerHTML === initial.current.html ? initial.current.value : descriptionEditorHtml(node);
    if (html === lastPublished.current) return;
    lastPublished.current = html;
    onChange(html);
  }

  function execute(command: string, argument?: string): boolean {
    const node = editor.current;
    if (!node || disabled) return false;
    focusEditor(node);
    // 브라우저 명령을 쓰면 삽입·서식 적용을 편집기의 실행 취소 기록에 남길 수 있다.
    const document = node.ownerDocument;
    if (command === 'bold') document.execCommand?.('styleWithCSS', false, 'false');
    const applied = document.execCommand?.(command, false, argument) ?? false;
    if (applied) publish(node);
    setCommandError(applied ? '' : '현재 위치에 서식을 적용하지 못했습니다.');
    return applied;
  }

  function openResource(kind: ResourceKind) {
    if (resourceKind === kind) return;
    const node = editor.current;
    const range = node && editorRange(node);
    if (range) selection.current = range.cloneRange();
    setDraft({ kind, url: '', alt: '' });
    setCommandError('');
    setUploadError('');
  }

  function closeResource() {
    setDraft(null);
    if (editor.current) focusEditor(editor.current);
  }

  function imageUploadChanged(uploading: boolean) {
    setImageUploading(uploading);
    onImageUploadingChange?.(uploading);
    if (uploading) setUploadError('');
  }

  function imageUploaded(publicUrl: string) {
    const url = confirmedDescriptionImageUrl(publicUrl);
    if (!url) {
      setUploadError('확정된 이미지 주소를 확인하지 못했습니다.');
      return;
    }
    setDraft((previous) =>
      previous?.kind === 'image' ? { ...previous, url, error: undefined } : previous,
    );
  }

  function insertResource() {
    const node = editor.current;
    if (!node || !draft || disabled || (draft.kind === 'image' && imageUploading)) return;
    const url = descriptionResourceUrl(draft.url, draft.kind);
    if (!url) {
      setDraft({
        ...draft,
        error:
          draft.kind === 'image'
            ? 'http 또는 https 이미지 주소를 입력해 주세요.'
            : 'http, https 또는 mailto 주소를 입력해 주세요.',
      });
      resourcePanel.current?.querySelector('input')?.focus();
      return;
    }

    focusEditor(node);
    const document = node.ownerDocument;
    const range = editorRange(node);
    let applied: boolean;
    if (draft.kind === 'link' && range && !range.collapsed) {
      applied = execute('createLink', url);
    } else {
      // 입력은 DOM 속성·텍스트로 설정하고, 브라우저가 이스케이프한 요소만 삽입한다.
      const element =
        draft.kind === 'image' ? document.createElement('img') : document.createElement('a');
      if (element.tagName === 'IMG') {
        element.setAttribute('src', url);
        element.setAttribute('alt', draft.alt.trim());
      } else {
        element.setAttribute('href', url);
        element.textContent = url;
      }
      applied = execute('insertHTML', element.outerHTML);
    }
    if (applied) setDraft(null);
    else resourcePanel.current?.querySelector('input')?.focus();
  }

  return (
    <div className="flex flex-col gap-2">
      <span id={`${id}-label`} className="text-sm font-medium">
        상세 설명 (선택)
      </span>
      <div role="group" aria-label="상세 설명 서식" className="flex flex-wrap gap-1.5">
        {FORMAT_BUTTONS.map(({ label, command, argument }) => (
          <Button
            key={label}
            type="button"
            variant="secondary"
            disabled={disabled}
            onMouseDown={(event) => event.preventDefault()}
            onClick={() => execute(command, argument)}
          >
            {label}
          </Button>
        ))}
        <Button
          type="button"
          variant="secondary"
          disabled={disabled}
          onMouseDown={(event) => event.preventDefault()}
          onClick={() => openResource('link')}
          aria-expanded={resourceKind === 'link'}
        >
          링크
        </Button>
        <Button
          type="button"
          variant="secondary"
          disabled={disabled}
          onMouseDown={(event) => event.preventDefault()}
          onClick={() => openResource('image')}
          aria-expanded={resourceKind === 'image'}
        >
          이미지
        </Button>
      </div>
      {draft && (
        <div
          ref={resourcePanel}
          className="flex flex-col gap-3 rounded-md border border-border bg-bg p-3"
          onKeyDown={(event) => {
            if (event.key === 'Escape') {
              event.preventDefault();
              event.stopPropagation();
              closeResource();
            } else if (
              event.key === 'Enter' &&
              event.target instanceof HTMLInputElement &&
              !event.nativeEvent.isComposing
            ) {
              event.stopPropagation();
              if (event.target.type === 'file') return;
              event.preventDefault();
              insertResource();
            }
          }}
        >
          <TextField
            label={draft.kind === 'image' ? '이미지 주소' : '링크 주소'}
            value={draft.url}
            inputMode="url"
            autoComplete="off"
            disabled={disabled || (draft.kind === 'image' && imageUploading)}
            onChange={(event) =>
              setDraft({ ...draft, url: event.currentTarget.value, error: undefined })
            }
            errors={draft.error ? [draft.error] : []}
          />
          {draft.kind === 'image' && (
            <>
              <DisplayImageUploadButton
                label="설명 이미지 파일 올리기"
                disabled={disabled}
                onUploaded={imageUploaded}
                onUploadingChange={imageUploadChanged}
                onAccessDenied={() => setUploadError(FORBIDDEN_INLINE)}
                hint={IMAGE_UPLOAD_HINT}
              />
              <FieldError messages={uploadError ? [uploadError] : []} />
              <TextField
                label="이미지 대체 텍스트 (장식용은 비워 두기)"
                value={draft.alt}
                disabled={disabled}
                onChange={(event) => setDraft({ ...draft, alt: event.currentTarget.value })}
              />
            </>
          )}
          <div className="flex gap-2">
            <Button
              type="button"
              disabled={disabled || (draft.kind === 'image' && imageUploading)}
              onClick={insertResource}
            >
              삽입
            </Button>
            <Button type="button" variant="secondary" disabled={disabled} onClick={closeResource}>
              취소
            </Button>
          </div>
        </div>
      )}
      <div
        ref={attachEditor}
        role="textbox"
        aria-labelledby={`${id}-label`}
        aria-multiline="true"
        aria-disabled={disabled || undefined}
        aria-invalid={invalid || undefined}
        aria-describedby={`${id}-help${invalid ? ` ${id}-error` : ''}`}
        contentEditable={hydrated && !disabled}
        onInput={(event) => {
          publish(event.currentTarget);
          if (commandError) setCommandError('');
        }}
        onPaste={(event) => {
          event.preventDefault();
          const text = event.clipboardData.getData('text/plain').replace(/\r\n?/g, '\n');
          if (text) execute('insertText', text);
        }}
        onDrop={(event) => event.preventDefault()}
        onClick={preventLinkNavigation}
        onAuxClick={preventLinkNavigation}
        onKeyDown={(event) => {
          if (event.key === 'Enter' && event.target instanceof HTMLAnchorElement)
            event.preventDefault();
        }}
        className="min-h-40 overflow-x-auto rounded-md border border-border bg-bg px-3 py-2 text-sm leading-7 text-fg outline-none focus:ring-2 focus:ring-primary [&_a]:underline [&_h2]:mt-4 [&_h2]:font-serif [&_h2]:text-xl [&_h3]:mt-3 [&_h3]:font-serif [&_h3]:text-lg [&_img]:my-3 [&_img]:h-auto [&_img]:max-w-full [&_li]:ml-5 [&_ol]:list-decimal [&_p]:my-2 [&_table]:my-3 [&_table]:w-full [&_td]:border-b [&_td]:border-border [&_td]:py-2 [&_th]:border-b [&_th]:border-border [&_th]:py-2 [&_th]:text-left [&_ul]:list-disc"
        dangerouslySetInnerHTML={initialContent}
      />
      <p id={`${id}-help`} className="text-xs text-muted-fg">
        붙여넣기는 텍스트만 가져옵니다. 저장 형식 기준 {value.length.toLocaleString('ko-KR')} /{' '}
        {DESCRIPTION_MAX.toLocaleString('ko-KR')}자
      </p>
      <FieldError id={`${id}-error`} messages={errors} />
      {commandError && (
        <p role="status" className="text-sm text-danger">
          {commandError}
        </p>
      )}
    </div>
  );
}
