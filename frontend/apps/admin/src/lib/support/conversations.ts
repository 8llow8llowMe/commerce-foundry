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
    // 본문 삭제 보류 걸기 · 풀기(BE #470)
    (method === 'POST' && /^\/[^/]+\/retention-holds(?:\/[^/]+\/release)?\/?$/.test(suffix)) ||
    (method === 'PATCH' && /^\/[^/]+\/status\/?$/.test(suffix))
  );
}

export function isConversationDetailRead(method: string, pathname: string): boolean {
  return (
    method === 'GET' &&
    pathname.startsWith(API + '/') &&
    /^\/[^/]+(?:\/messages|\/ai-answers|\/retention-holds)?\/?$/.test(pathname.slice(API.length))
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
  /** 고객 메시지 자동 분류(#223). 분류 기록 전 대화는 null, 이전 BE 는 키가 없다 */
  category?: CodeMetadata | null;
  /** 대화 안에서 가장 높은 긴급도(#223). 없음의 뜻은 category 와 같다 */
  urgency?: CodeMetadata | null;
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
    /** AI 판단 이관의 세부 사유(#1783). 없으면 null, 이전 BE 는 키가 없다 */
    reasonDetail?: CodeMetadata | null;
    occurredAt: string;
  }[];
  /** 같은 고객의 바로 앞 상담(#1783). 없으면 null, 이전 BE 는 키가 없다 */
  previousConversation?: ConversationSummary | null;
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

/** 필터 선택지. 행 · 상세의 값은 서버 name 을 쓴다 */
export const CONVERSATION_CATEGORIES = {
  ORDER: '주문',
  DELIVERY: '배송',
  EXCHANGE_RETURN: '교환 · 반품',
  SIZE: '사이즈',
  OTHER: '기타',
} as const;

export const CONVERSATION_URGENCIES = {
  NORMAL: '보통',
  ELEVATED: '확인 필요',
  URGENT: '긴급',
} as const;

export type ConversationQuery = {
  status: 'WAITING_AGENT' | 'HUMAN_ACTIVE';
  mine: boolean;
  page: number;
  wait?: { preset: ConversationWaitPreset; asOf: string };
  category?: keyof typeof CONVERSATION_CATEGORIES;
  urgency?: keyof typeof CONVERSATION_URGENCIES;
};

export function isConversationCategory(
  value: unknown,
): value is keyof typeof CONVERSATION_CATEGORIES {
  return typeof value === 'string' && Object.hasOwn(CONVERSATION_CATEGORIES, value);
}

export function isConversationUrgency(
  value: unknown,
): value is keyof typeof CONVERSATION_URGENCIES {
  return typeof value === 'string' && Object.hasOwn(CONVERSATION_URGENCIES, value);
}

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
  if (isConversationCategory(params.category)) query.category = params.category;
  if (isConversationUrgency(params.urgency)) query.urgency = params.urgency;
  return query;
}

function queryString({
  status,
  mine,
  page,
  category,
  urgency,
}: ConversationQuery): URLSearchParams {
  const params = new URLSearchParams({ status });
  if (mine && status === 'HUMAN_ACTIVE') params.set('assignee', 'ME');
  params.set('page', String(page));
  if (category) params.set('category', category);
  if (urgency) params.set('urgency', urgency);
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
  const unfiltered =
    query?.status === 'WAITING_AGENT' &&
    query.page === 0 &&
    !query.wait &&
    !query.category &&
    !query.urgency;
  if (!query || unfiltered) return href;
  return `${href}?${conversationListSearch(query)}`;
}

/** 상담 상세에서 다른 상담으로 갈 때 지금 인박스 조건(돌아가기)을 잇는다 */
export function siblingConversationHref(id: string, inboxHref: string): string {
  const { searchParams } = new URL(inboxHref, 'http://localhost');
  return conversationHref(id, parseConversationQuery(Object.fromEntries(searchParams)));
}

export function conversationPath(id: string): string {
  return `${API}/${encodeURIComponent(id)}`;
}

export function conversationMessagesPath(id: string, cursor: number): string {
  return `${conversationPath(id)}/messages?cursor=${cursor}&size=${PAGE_SIZE}`;
}

/**
 * 상세 개요의 "고객 마지막 문의"(#473) 계산 상태. 메시지 페이지를 읽을 때마다 `advanceCustomerInquiry` 로 넘긴다.
 *
 * 어드민 메시지 응답에는 시각이 없어(`id` · `seq` · `authorType` · `content`) 이관 요청 시각과 직접 비교하지 못한다.
 * 상담원(AGENT) 메시지는 수락 뒤에만 생기고 수락된 상담은 대기 · AI 로 돌아가지 않으므로(BE 전이 표),
 * **상담원 첫 메시지 전의 마지막 고객 메시지**를 문의로 본다. 대기 중 고객이 더 보낸 메시지도 여기에 들어간다.
 */
export type CustomerInquiry = {
  /** 지금까지 본 마지막 순번 */
  seq: number;
  /** 상담원 메시지 전까지 본 마지막 고객 메시지 */
  last: ConversationMessage | null;
  /** 상담원 메시지를 봤다 — 그 뒤 고객 메시지는 문의로 보지 않는다 */
  answered: boolean;
  /**
   * 끝 페이지까지 한 번이라도 읽었다. 그 뒤 따라잡기 중(다음 페이지가 남음)에도 내리지 않는다 —
   * 아는 마지막 값을 그대로 보이다가 따라잡으면 바꿔, 문구가 "대화 이력에서 확인"으로 깜빡이지 않게
   */
  complete: boolean;
  /** 한 페이지라도 읽었다 */
  started: boolean;
};

export const NO_CUSTOMER_INQUIRY: CustomerInquiry = {
  seq: 0,
  last: null,
  answered: false,
  complete: false,
  started: false,
};

/** 읽은 페이지를 순번 순으로 반영한다. 이미 본 순번은 건너뛴다 */
export function advanceCustomerInquiry(
  state: CustomerInquiry,
  messages: ConversationMessage[],
  hasNext: boolean,
): CustomerInquiry {
  let { seq, last, answered } = state;
  for (const message of [...messages].sort((a, b) => a.seq - b.seq)) {
    if (message.seq <= seq) continue;
    seq = message.seq;
    if (answered) continue;
    if (message.authorType.code === 'AGENT') answered = true;
    else if (message.authorType.code === 'CUSTOMER') last = message;
  }
  return { seq, last, answered, complete: state.complete || !hasNext, started: true };
}

/** 개요에 보이는 문의 길이(글자 — 문자소, 없으면 코드 포인트). 전체 본문은 대화 이력에 있다 */
export const CUSTOMER_INQUIRY_MAX_LENGTH = 80;

type GraphemeSegmenter = Pick<Intl.Segmenter, 'segment'>;

const defaultSegmenter: GraphemeSegmenter | null =
  typeof Intl !== 'undefined' && typeof Intl.Segmenter === 'function'
    ? new Intl.Segmenter('ko', { granularity: 'grapheme' })
    : null;

/** 화면에 보이는 글자 단위로 나눈다(결합 이모지 · 조합 문자를 자르지 않게). Segmenter 가 없으면 코드 포인트 */
function characters(text: string, segmenter: GraphemeSegmenter | null): string[] {
  return segmenter
    ? Array.from(segmenter.segment(text), ({ segment }) => segment)
    : Array.from(text);
}

export type CustomerInquirySummary =
  /** 메시지를 아직 읽지 못했거나, 다 읽었는데 고객 메시지가 없다 */
  | { kind: 'hidden' }
  /** 읽은 범위 뒤에 더 있을 수 있다 — 대화 이력에서 확인 */
  | { kind: 'elsewhere' }
  | { kind: 'shown'; text: string; truncated: boolean };

export function customerInquirySummary(
  state: CustomerInquiry,
  maxLength = CUSTOMER_INQUIRY_MAX_LENGTH,
  segmenter: GraphemeSegmenter | null = defaultSegmenter,
): CustomerInquirySummary {
  if (!state.started) return { kind: 'hidden' };
  if (!state.answered && !state.complete) return { kind: 'elsewhere' };
  if (!state.last) return { kind: 'hidden' };
  const letters = characters(state.last.content.replace(/\s+/g, ' ').trim(), segmenter);
  if (letters.length === 0) return { kind: 'hidden' };
  const truncated = letters.length > maxLength;
  return {
    kind: 'shown',
    text: truncated ? `${letters.slice(0, maxLength).join('').trimEnd()}…` : letters.join(''),
    truncated,
  };
}
