'use client';

import { Button, TextField } from '@cf/ui';
import { useRouter } from 'next/navigation';
import { useEffect, useRef, useState, useTransition, type FormEvent } from 'react';
import { flushSync } from 'react-dom';
import { questionResultHref } from '@/lib/assistant/question-result';
import { isReportId as isQuestionId } from '@/lib/sales-report/query';

export function HomeAssistantQuestionLookup() {
  const router = useRouter();
  const [input, setInput] = useState('');
  const [invalid, setInvalid] = useState(false);
  const [opening, startOpening] = useTransition();
  const openingRequested = useRef(false);

  useEffect(() => {
    if (!opening) openingRequested.current = false;
  }, [opening]);

  function openResult(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (openingRequested.current || opening) return;

    const questionId = input.trim();
    if (!isQuestionId(questionId)) {
      const field = event.currentTarget.elements.namedItem('questionId');
      // 돌아가는 초점이 입력 칸의 오류 설명을 함께 읽을 수 있게 먼저 반영한다.
      flushSync(() => setInvalid(true));
      if (field instanceof HTMLInputElement) field.focus();
      return;
    }

    openingRequested.current = true;
    startOpening(() => router.push(questionResultHref(questionId)));
  }

  return (
    <form
      aria-label="기존 질문 결과 조회"
      onSubmit={openResult}
      className="flex flex-wrap items-start gap-3 rounded-md border border-border bg-bg p-4"
    >
      <TextField
        label="발급된 질문 ID"
        name="questionId"
        inputMode="numeric"
        autoComplete="off"
        readOnly={opening}
        value={input}
        errors={invalid ? ['발급된 숫자 형식의 질문 ID를 입력해 주세요.'] : []}
        onChange={(event) => {
          setInput(event.currentTarget.value);
          setInvalid(false);
        }}
        className="w-full max-w-xs"
      />
      <Button
        type="submit"
        variant="secondary"
        aria-disabled={opening || undefined}
        className="self-end aria-disabled:cursor-not-allowed aria-disabled:opacity-50"
      >
        기존 질문 결과 조회
      </Button>
      <p role="status" aria-atomic="true" className="w-full text-sm text-muted-fg empty:sr-only">
        {opening ? '질문 결과 화면을 여는 중입니다.' : ''}
      </p>
    </form>
  );
}
