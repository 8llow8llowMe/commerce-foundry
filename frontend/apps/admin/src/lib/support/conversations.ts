const API = '/api/v1/admin/support/conversations';
export const CONVERSATION_OPERATOR_HEADER = 'x-cf-support-operator';
export const CONVERSATION_SESSION_CHANGED = 'BFF_SUPPORT_SESSION_CHANGED';

export function isConversationMutation(method: string, pathname: string): boolean {
  if (!pathname.startsWith(API + '/')) return false;
  const suffix = pathname.slice(API.length);
  return (
    (method === 'POST' && /^\/[^/]+\/messages\/?$/.test(suffix)) ||
    // AI 답변 피드백(#472) — 화면 계정과 쿠키 계정이 다르면 BFF 가 거절한다
    (method === 'POST' && /^\/[^/]+\/messages\/[^/]+\/feedback\/?$/.test(suffix)) ||
    (method === 'PATCH' && /^\/[^/]+\/status\/?$/.test(suffix))
  );
}

export function isConversationDetailRead(method: string, pathname: string): boolean {
  return (
    method === 'GET' &&
    pathname.startsWith(API + '/') &&
    /^\/[^/]+(?:\/messages|\/ai-answers)?\/?$/.test(pathname.slice(API.length))
  );
}

export function isConversationAssignment(method: string, pathname: string): boolean {
  return (
    method === 'POST' &&
    pathname.startsWith(API + '/') &&
    /^\/[^/]+\/assign\/?$/.test(pathname.slice(API.length))
  );
}

export const CONVERSATION_HANDOFF_REOPENED = 'cf:conversation-handoff-reopened';

export const CONVERSATIONS_HREF = '/support/conversations';

type CodeMetadata = { code: string; name: string; description: string };

/** 운영자가 상담을 마칠 때 정하는 종결 상태. 종결된 상담에는 답장할 수 없다. */
export type ConversationEndStatus = 'RESOLVED' | 'CLOSED';

export function isConversationEnded(
  code: string | null | undefined,
): code is ConversationEndStatus {
  return code === 'RESOLVED' || code === 'CLOSED';
}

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
    assigneeMemberId: string | null;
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

export const CONVERSATION_WAIT_PRESETS = {
  'under-5': { label: '5분 미만', minMinutes: null, maxMinutes: 5 },
  '5-to-15': { label: '5분 이상 15분 미만', minMinutes: 5, maxMinutes: 15 },
  '15-plus': { label: '15분 이상', minMinutes: 15, maxMinutes: null },
} as const;

type ConversationWaitPreset = keyof typeof CONVERSATION_WAIT_PRESETS;

export type ConversationQuery = {
  status: 'WAITING_AGENT' | 'HUMAN_ACTIVE';
  mine: boolean;
  page: number;
  wait?: { preset: ConversationWaitPreset; asOf: string };
};

export function isConversationWaitPreset(value: unknown): value is ConversationWaitPreset {
  return typeof value === 'string' && Object.hasOwn(CONVERSATION_WAIT_PRESETS, value);
}

function isWaitAsOf(value: unknown): value is string {
  if (
    typeof value !== 'string' ||
    !/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,6})?Z$/.test(value) ||
    value.startsWith('0000-')
  ) {
    return false;
  }
  const instant = Date.parse(value);
  return (
    Number.isFinite(instant) && new Date(instant).toISOString().slice(0, 19) === value.slice(0, 19)
  );
}

export function parseConversationQuery(
  params: Record<string, string | string[] | undefined>,
): ConversationQuery {
  const status = params.status === 'HUMAN_ACTIVE' ? 'HUMAN_ACTIVE' : 'WAITING_AGENT';
  const page =
    typeof params.page === 'string' && /^\d+$/.test(params.page) ? Number(params.page) : 0;
  const query: ConversationQuery = {
    status,
    mine: status === 'HUMAN_ACTIVE' && params.assignee === 'ME',
    page: page <= MAX_PAGE ? page : 0,
  };
  if (
    status === 'WAITING_AGENT' &&
    isConversationWaitPreset(params.wait) &&
    isWaitAsOf(params.waitAsOf)
  ) {
    query.wait = { preset: params.wait, asOf: params.waitAsOf };
  }
  return query;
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
  if (query.status === 'WAITING_AGENT' && query.wait) {
    const { minMinutes, maxMinutes } = CONVERSATION_WAIT_PRESETS[query.wait.preset];
    if (minMinutes !== null) params.set('waitMinMinutes', String(minMinutes));
    if (maxMinutes !== null) params.set('waitMaxMinutes', String(maxMinutes));
    params.set('waitAsOf', query.wait.asOf);
  }
  return `${API}?${params}`;
}

function conversationListSearch(query: ConversationQuery): URLSearchParams {
  const params = queryString(query);
  if (query.status === 'WAITING_AGENT' && query.wait) {
    params.set('wait', query.wait.preset);
    params.set('waitAsOf', query.wait.asOf);
  }
  return params;
}

export function conversationListHref(query: ConversationQuery): string {
  return `${CONVERSATIONS_HREF}?${conversationListSearch(query)}`;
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

export function conversationHref(id: string, query?: ConversationQuery): string {
  const href = `${CONVERSATIONS_HREF}/${encodeURIComponent(id)}`;
  if (!query || (query.status === 'WAITING_AGENT' && query.page === 0 && !query.wait)) return href;
  return `${href}?${conversationListSearch(query)}`;
}

export function conversationPath(id: string): string {
  return `${API}/${encodeURIComponent(id)}`;
}

export function conversationMessagesPath(id: string, cursor: number): string {
  return `${conversationPath(id)}/messages?cursor=${cursor}&size=${PAGE_SIZE}`;
}
