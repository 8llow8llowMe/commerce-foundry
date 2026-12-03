const API = '/api/v1/admin/support/conversations';
export const CONVERSATION_OPERATOR_HEADER = 'x-cf-support-operator';
export const CONVERSATION_SESSION_CHANGED = 'BFF_SUPPORT_SESSION_CHANGED';

export function isConversationMutation(method: string, pathname: string): boolean {
  if (!pathname.startsWith(API + '/')) return false;
  const suffix = pathname.slice(API.length);
  return (
    (method === 'POST' && /^\/[^/]+\/messages\/?$/.test(suffix)) ||
    (method === 'PATCH' && /^\/[^/]+\/status\/?$/.test(suffix))
  );
}

export function isConversationDetailRead(method: string, pathname: string): boolean {
  return (
    method === 'GET' &&
    pathname.startsWith(API + '/') &&
    /^\/[^/]+(?:\/messages)?\/?$/.test(pathname.slice(API.length))
  );
}

export function isConversationAssignment(method: string, pathname: string): boolean {
  return (
    method === 'POST' &&
    pathname.startsWith(API + '/') &&
    /^\/[^/]+\/assign\/?$/.test(pathname.slice(API.length))
  );
}

export const CONVERSATIONS_HREF = '/support/conversations';

type CodeMetadata = { code: string; name: string; description: string };

export type ConversationSummary = {
  id: string;
  status: CodeMetadata;
  locale: CodeMetadata;
  customerType: CodeMetadata;
  memberId: string | null;
  assigneeMemberId: string | null;
  handoffReason: CodeMetadata | null;
  handoffRequestedAt: string | null;
  messageCount: number;
};

export type ConversationDetail = {
  conversation: ConversationSummary;
  events: {
    kind: CodeMetadata;
    fromStatus: CodeMetadata;
    toStatus: CodeMetadata;
    actorType: CodeMetadata;
    reason: CodeMetadata | null;
    occurredAt: string;
  }[];
};

export type ConversationMessage = {
  id: string;
  seq: number;
  authorType: CodeMetadata;
  content: string;
};

export type MessagePage = {
  messages: ConversationMessage[];
  hasNext: boolean;
  nextCursor: number;
  lastSeq: number;
};

const PAGE_SIZE = 20;
const MAX_PAGE = Math.floor(2_147_483_647 / PAGE_SIZE);

export type ConversationQuery = {
  status: 'WAITING_AGENT' | 'HUMAN_ACTIVE';
  mine: boolean;
  page: number;
};

export function parseConversationQuery(
  params: Record<string, string | string[] | undefined>,
): ConversationQuery {
  const status = params.status === 'HUMAN_ACTIVE' ? 'HUMAN_ACTIVE' : 'WAITING_AGENT';
  const page =
    typeof params.page === 'string' && /^\d+$/.test(params.page) ? Number(params.page) : 0;
  return {
    status,
    mine: status === 'HUMAN_ACTIVE' && params.assignee === 'ME',
    page: page <= MAX_PAGE ? page : 0,
  };
}

function queryString({ status, mine, page }: ConversationQuery): URLSearchParams {
  const params = new URLSearchParams({ status });
  if (mine && status === 'HUMAN_ACTIVE') params.set('assignee', 'ME');
  params.set('page', String(page));
  return params;
}

export function conversationListPath(query: ConversationQuery): string {
  const params = queryString(query);
  params.set('size', String(PAGE_SIZE));
  return `${API}?${params}`;
}

export function conversationListHref(query: ConversationQuery): string {
  return `${CONVERSATIONS_HREF}?${queryString(query)}`;
}

export function parseHandoffNoticeId(value: string | string[] | undefined): string | undefined {
  return typeof value === 'string' && /^[1-9][0-9]{0,18}$/.test(value) ? value : undefined;
}

export function conversationHandoffHref(notificationId: string): string {
  const params = queryString({ status: 'WAITING_AGENT', mine: false, page: 0 });
  const handoffNotice = parseHandoffNoticeId(notificationId);
  if (handoffNotice) params.set('handoffNotice', handoffNotice);
  return `${CONVERSATIONS_HREF}?${params}`;
}

export function conversationHref(id: string): string {
  return `${CONVERSATIONS_HREF}/${encodeURIComponent(id)}`;
}

export function conversationPath(id: string): string {
  return `${API}/${encodeURIComponent(id)}`;
}

export function conversationMessagesPath(id: string, cursor: number): string {
  return `${conversationPath(id)}/messages?cursor=${cursor}&size=${PAGE_SIZE}`;
}
