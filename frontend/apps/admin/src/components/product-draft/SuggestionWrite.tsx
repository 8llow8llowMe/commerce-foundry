'use client';

import { Button } from '@cf/ui';
import { useEffect, useRef, useState, type Ref } from 'react';
import { suggestionClick, suggestionWrite } from '@/lib/product-draft/apply';

/** 확인 상자를 열고 닫은 뒤 포커스를 둘 버튼(`data-focus`) */
type FocusTarget = 'confirm' | 'trigger';

/**
 * "제안 쓰기" 클릭 처리 — 빈 칸이면 `write`(칸에 쓴다), 값이 있는 칸이면 `ask`(확인 상자만 연다 — **칸에 쓰지 않는다**),
 * 같은 값이면 아무것도 하지 않는다. 확인 없이 덮어쓰지 않는다는 규칙의 배선이라 시험으로 고정한다.
 */
export function onSuggestionClick(
  mode: ReturnType<typeof suggestionWrite>,
  handlers: { write: () => void; ask: () => void },
): void {
  const action = suggestionClick(mode);
  if (action === 'write') handlers.write();
  else if (action === 'ask') handlers.ask();
}

/**
 * AI 제안 한 칸 + "제안 쓰기"(#360). 운영자가 누를 때만 칸에 들어간다 — 빈 칸이면 바로, 같은 값이면 할 일 없음,
 * 다른 값이 있으면 "바꿀까요?" 확인을 받은 뒤에만 덮어쓴다(`suggestionWrite` · `onSuggestionClick`). 제안은 검토 전 값이라 그 사실을 함께 적는다.
 * 확인 상자가 열리면 "바꾸기" 로, "그만두기" 뒤에는 "제안 쓰기" 로 포커스를 돌려준다.
 */
export function SuggestionWrite({
  label,
  text,
  value,
  current,
  onWrite,
}: {
  /** 어느 칸의 제안인지(예: 상품명) */
  label: string;
  /** 화면에 보일 제안(평문) */
  text: string | null;
  /** 칸에 넣을 값 — 상세 설명처럼 보이는 글과 칸 형식이 다르면 변환한 값 */
  value: string;
  /** 칸의 지금 값 */
  current: string;
  onWrite: (value: string) => void;
}) {
  const [confirming, setConfirming] = useState(false);
  const boxRef = useRef<HTMLDivElement>(null);
  const focusNext = useRef<FocusTarget | null>(null);

  useEffect(() => {
    const target = focusNext.current;
    if (target === null) return;
    focusNext.current = null;
    boxRef.current?.querySelector<HTMLButtonElement>(`[data-focus="${target}"]`)?.focus();
  }, [confirming]);

  if (text === null || text.trim() === '') return null;
  const mode = suggestionWrite(current, value);
  return (
    <SuggestionView
      boxRef={boxRef}
      label={label}
      text={text}
      mode={mode}
      confirming={confirming && mode === 'confirm'}
      onWrite={() =>
        onSuggestionClick(mode, {
          write: () => onWrite(value),
          ask: () => {
            focusNext.current = 'confirm';
            setConfirming(true);
          },
        })
      }
      onReplace={() => {
        setConfirming(false);
        onWrite(value);
      }}
      onCancel={() => {
        focusNext.current = 'trigger';
        setConfirming(false);
      }}
    />
  );
}

export function SuggestionView({
  boxRef,
  label,
  text,
  mode,
  confirming,
  onWrite,
  onReplace,
  onCancel,
}: {
  boxRef?: Ref<HTMLDivElement>;
  label: string;
  text: string;
  mode: ReturnType<typeof suggestionWrite>;
  confirming: boolean;
  onWrite: () => void;
  onReplace: () => void;
  onCancel: () => void;
}) {
  return (
    <div
      ref={boxRef}
      role="group"
      aria-label={`AI 제안 ${label}`}
      className="flex flex-col gap-2 rounded-md border border-border bg-muted px-3 py-2 text-sm"
    >
      <p className="text-xs text-muted-fg">
        <span className="font-medium text-fg">AI 제안 · {label}</span> — 검토 전 제안입니다
      </p>
      <p className="whitespace-pre-line break-words">{text}</p>
      {mode === 'same' && <p className="text-xs text-muted-fg">이미 이 제안과 같은 값입니다.</p>}
      {confirming ? (
        <div className="flex flex-col gap-2">
          <p role="status">지금 입력한 값을 AI 제안으로 바꿉니다. 바꿀까요?</p>
          <div className="flex flex-wrap gap-3">
            <Button data-focus="confirm" onClick={onReplace}>
              바꾸기
            </Button>
            <Button variant="secondary" onClick={onCancel}>
              그만두기
            </Button>
          </div>
        </div>
      ) : (
        mode !== 'same' && (
          <div>
            <Button data-focus="trigger" variant="secondary" onClick={onWrite}>
              제안 쓰기
            </Button>
          </div>
        )
      )}
    </div>
  );
}
