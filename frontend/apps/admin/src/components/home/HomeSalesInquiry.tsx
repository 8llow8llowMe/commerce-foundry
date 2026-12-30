'use client';

import { TextField } from '@cf/ui';
import { useEffect, useId, useRef, useState, type FormEvent } from 'react';
import { IntakeButton, IntakeStatus } from '@/components/assistant/JobRequestStatus';
import { SalesInquiryView } from '@/components/assistant/SalesInquiryResult';
import {
  inquiryLength,
  MAX_INQUIRY_LENGTH,
  SALES_INQUIRY_JOB,
  salesInquiryBody,
  salesInquiryHref,
} from '@/lib/assistant/sales-inquiry';
import { useAssistantJobRequest } from '@/lib/assistant/use-job-request';

const EXAMPLES = [
  '지난주 순매출은?',
  '지난달 많이 팔린 상품',
  '12월 1일부터 7일까지 카테고리별 매출',
];

/**
 * 매출을 문장으로 묻는다(#224). 문장은 이 컴포넌트의 메모리에만 둔다 — 주소 · 저장소 · 로그에 넣지 않는다.
 * 답은 그 자리에서 보이고, 결과 화면은 발급된 ID로만 연다.
 */
export function HomeSalesInquiry({ operatorId }: { operatorId: string }) {
  const { state, accepted, poll, edit, send } = useAssistantJobRequest(
    SALES_INQUIRY_JOB,
    operatorId,
  );
  const [text, setText] = useState('');
  const form = useRef<HTMLFormElement>(null);
  const id = useId();
  const inputError = state.kind === 'editable' && state.input ? state.message : undefined;
  const length = inquiryLength(text);

  useEffect(() => {
    if (inputError) form.current?.querySelector('input')?.focus();
  }, [state, inputError]);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (await send(() => salesInquiryBody(text))) setText('');
  }

  return (
    <div className="mt-2 flex flex-col gap-4">
      {state.kind === 'locked' ? (
        <div className="flex flex-col items-start gap-1">
          <IntakeStatus state={state} sending="" returnTo="/" />
        </div>
      ) : (
        <form
          ref={form}
          onSubmit={submit}
          aria-label="매출을 문장으로 묻기"
          className="flex flex-col gap-3"
        >
          <div id={`${id}-guide`} className="flex flex-col gap-1 text-muted-fg">
            <p>
              어제까지의 순매출, 많이 팔린 상품, 카테고리별 매출을 한 번에 31일까지 답합니다. 예:{' '}
              {EXAMPLES.map((example) => `‘${example}’`).join(', ')}
            </p>
            <p>
              고객 이름, 전화번호, 주소, 주문번호는 적지 마세요. 질문 문장은 서버에 저장되고 AI
              서비스로 전송됩니다.
            </p>
          </div>
          {/* name 을 주지 않는다. 하이드레이션 전에 브라우저가 폼을 GET 으로 보내도 문장이 주소에 남지 않는다. */}
          <TextField
            label="매출 질문"
            autoComplete="off"
            aria-describedby={`${id}-guide ${id}-count`}
            readOnly={state.kind === 'sending'}
            value={text}
            errors={inputError ? [inputError] : []}
            onChange={(event) => {
              if (edit()) setText(event.currentTarget.value);
            }}
          />
          <p
            id={`${id}-count`}
            className={length > MAX_INQUIRY_LENGTH ? 'text-danger' : 'text-muted-fg'}
          >
            {length} / {MAX_INQUIRY_LENGTH}자
          </p>
          <IntakeStatus state={state} sending={SALES_INQUIRY_JOB.copy.sending} returnTo="/" />
          <IntakeButton
            state={state}
            pending={poll.pending}
            label="매출 물어보기"
            describedBy={`${id}-note`}
          />
        </form>
      )}
      {accepted && (
        <section aria-label="매출 질문의 답" className="border-t border-border pt-4">
          <SalesInquiryView
            poll={poll}
            sentence={accepted.body?.question ?? null}
            returnTo="/"
            resultHref={salesInquiryHref(accepted.id)}
          />
        </section>
      )}
    </div>
  );
}
