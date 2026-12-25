import type { Dictionary } from '@/lib/i18n/dictionaries';
import type { SupportMessage } from '@/lib/support';

type Labels = Dictionary['support'];

export function SupportStatus({
  status,
  labels,
  notice,
  hoursNotice,
}: {
  status: string | undefined;
  labels: Labels;
  notice?: string;
  hoursNotice: string | null;
}) {
  const state =
    notice ??
    (() => {
      switch (status) {
        case 'WAITING_AGENT':
          return hoursNotice ? `${labels.waiting} ${hoursNotice}` : labels.waiting;
        case 'HUMAN_ACTIVE':
          return labels.connected;
        case 'RESOLVED':
        case 'CLOSED':
          return labels.ended;
        default:
          return null;
      }
    })();

  return (
    <p
      role="status"
      className={
        state ? 'shrink-0 border-b border-border px-4 py-3 text-sm text-muted-fg' : 'sr-only'
      }
    >
      {state}
    </p>
  );
}

export function SupportMessages({
  messages,
  writing,
  labels,
}: {
  messages: readonly SupportMessage[];
  /** 작성 중인 자동 답변. 질문이 아직 이력에 없으면 보내는 내용을 함께 받는다 */
  writing: { text: string; question: string | undefined } | null;
  labels: Labels;
}) {
  if (messages.length === 0 && !writing) {
    return <p className="px-4 py-6 text-sm text-muted-fg">{labels.empty}</p>;
  }

  return (
    <ol aria-label={labels.history} className="flex flex-col gap-3 px-4 py-4">
      {messages.map((message) => {
        const isCustomer = message.authorType === 'CUSTOMER';
        const author = isCustomer
          ? labels.customer
          : message.authorType === 'AGENT'
            ? labels.agent
            : message.authorType === 'AI'
              ? labels.ai
              : labels.other;
        return (
          <Bubble
            key={message.seq}
            author={author}
            content={message.content}
            isCustomer={isCustomer}
          />
        );
      })}
      {writing?.question && (
        <Bubble key="question" author={labels.customer} content={writing.question} isCustomer />
      )}
      {/* 알림 영역 밖에 두어 조각마다 읽지 않는다. 완성되면 위젯이 새 답변을 한 번 알린다. */}
      {writing && <Bubble key="writing" author={labels.aiWriting} content={writing.text} />}
    </ol>
  );
}

function Bubble({
  author,
  content,
  isCustomer = false,
}: {
  author: string;
  content: string;
  isCustomer?: boolean;
}) {
  return (
    <li className={isCustomer ? 'max-w-[85%] self-end' : 'max-w-[85%] self-start'}>
      <p className="mb-1 text-xs text-muted-fg">{author}</p>
      <p
        className={`whitespace-pre-wrap wrap-anywhere px-3 py-2 text-sm ${
          isCustomer ? 'bg-primary text-primary-fg' : 'border border-border bg-bg text-fg'
        }`}
      >
        {content}
      </p>
    </li>
  );
}
