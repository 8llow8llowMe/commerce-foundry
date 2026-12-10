'use client';

import { Button, TextField } from '@cf/ui';
import { useRouter } from 'next/navigation';
import { useState, type FormEvent } from 'react';
import { questionResultHref } from '@/lib/assistant/question-result';
import { isReportId as isQuestionId } from '@/lib/sales-report/query';

export function HomeAssistantQuestionLookup() {
  const router = useRouter();
  const [input, setInput] = useState('');
  const [invalid, setInvalid] = useState(false);

  function openResult(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const questionId = input.trim();
    if (!isQuestionId(questionId)) {
      setInvalid(true);
      return;
    }
    router.push(questionResultHref(questionId));
  }

  return (
    <form
      aria-label="기존 질문 결과 조회"
      onSubmit={openResult}
      className="flex flex-wrap items-start gap-3 rounded-md border border-border bg-bg p-4"
    >
      <TextField
        label="발급된 질문 ID"
        inputMode="numeric"
        autoComplete="off"
        value={input}
        errors={invalid ? ['발급된 숫자 형식의 질문 ID를 입력해 주세요.'] : []}
        onChange={(event) => {
          setInput(event.currentTarget.value);
          setInvalid(false);
        }}
        className="w-full max-w-xs"
      />
      <Button type="submit" variant="secondary" className="self-end">
        기존 질문 결과 조회
      </Button>
    </form>
  );
}
