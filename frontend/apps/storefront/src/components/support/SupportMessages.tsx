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
  labels,
}: {
  messages: readonly SupportMessage[];
  labels: Labels;
}) {
  if (messages.length === 0) {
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
          <li
            key={message.seq}
            className={isCustomer ? 'max-w-[85%] self-end' : 'max-w-[85%] self-start'}
          >
            <p className="mb-1 text-xs text-muted-fg">{author}</p>
            <p
              className={`whitespace-pre-wrap wrap-anywhere px-3 py-2 text-sm ${
                isCustomer ? 'bg-primary text-primary-fg' : 'border border-border bg-bg text-fg'
              }`}
            >
              {message.content}
            </p>
          </li>
        );
      })}
    </ol>
  );
}
