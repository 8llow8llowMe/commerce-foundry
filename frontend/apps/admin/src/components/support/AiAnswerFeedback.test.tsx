// @vitest-environment jsdom

import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { FORBIDDEN_INLINE } from '@/lib/api-errors';
import {
  FEEDBACK_CONFLICT,
  FEEDBACK_DISABLED,
  FEEDBACK_MEMO_GUIDE,
} from '@/lib/support/ai-feedback';
import { CONVERSATION_OPERATOR_HEADER } from '@/lib/support/conversations';
import { ConversationMessages } from './ConversationMessages';

const ID = '12';
const OPERATOR = '100';
const createdAt = '2026-12-01T01:02:03Z';
const metadata = (code: string, name: string) => ({ code, name, description: '' });
const customer = {
  id: '30',
  seq: 1,
  authorType: metadata('CUSTOMER', '고객'),
  content: '고객 질문',
};
const agent = { id: '32', seq: 3, authorType: metadata('AGENT', '상담원'), content: '상담원 답장' };
const answer = {
  messageId: '31',
  seq: 2,
  sourceCustomerMessageId: '30',
  content: '합성 AI 답변',
  createdAt,
  myFeedback: null,
};
const myFeedback = {
  feedbackId: '9',
  reason: metadata('NO_EVIDENCE', '근거 없음'),
  memo: '가린 메모',
  createdAt,
};

function ok(body: unknown, status = 200) {
  return Response.json({ dataHeader: { success: true }, dataBody: body }, { status });
}
function failure(status: number, resultCode: string) {
  return Response.json(
    { dataHeader: { success: false, resultCode, resultMessage: '서버 문구' } },
    { status },
  );
}

const fetchMock = vi.fn<typeof fetch>();
let routes: {
  aiAnswers: (url: string) => Response;
  feedback: () => Response | Promise<Response>;
};
let host: HTMLDivElement;
let root: Root;

beforeEach(() => {
  routes = {
    aiAnswers: () => ok({ answers: [answer], hasNext: false, nextCursor: 2 }),
    feedback: () => failure(500, 'FIXTURE'),
  };
  fetchMock.mockReset().mockImplementation(async (input) => {
    const url = String(input);
    if (url.includes('/ai-answers')) return routes.aiAnswers(url);
    if (url.endsWith('/feedback')) return routes.feedback();
    return ok({ messages: [customer, agent], hasNext: false, nextCursor: 3, lastSeq: 3 });
  });
  onReadDenied.mockReset();
  onReadMissing.mockReset();
  vi.stubGlobal('fetch', fetchMock);
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  host = document.createElement('div');
  document.body.append(host);
  root = createRoot(host);
});
afterEach(async () => {
  await act(async () => root.unmount());
  host.remove();
  vi.unstubAllGlobals();
});

const onReadDenied = vi.fn();
const onReadMissing = vi.fn();
async function render(aiAnswers: { canFeedback: boolean } | null = { canFeedback: true }) {
  await act(async () =>
    root.render(
      <ConversationMessages
        conversationId={ID}
        operatorId={OPERATOR}
        refresh={0}
        sentReplies={[]}
        onReadDenied={onReadDenied}
        onReadMissing={onReadMissing}
        aiAnswers={aiAnswers}
      />,
    ),
  );
}
const items = () => [...host.querySelectorAll('ol > li')].map((li) => li.textContent ?? '');
const button = (label: string) =>
  [...host.querySelectorAll('button')].find((el) => el.textContent === label);
const calls = (part: string) => fetchMock.mock.calls.filter(([url]) => String(url).includes(part));
const aiCursors = () =>
  calls('/ai-answers').map(([url]) => new URL(String(url), 'http://x').searchParams.get('cursor'));
const cursorOf = (url: string) => Number(new URL(url, 'http://x').searchParams.get('cursor'));
const second = { ...answer, messageId: '33', seq: 4, content: '둘째 AI 답변' };
/** cursor=0 → 첫 답변(hasNext), cursor=2 → 둘째 답변(끝) */
const twoPages = (url: string) =>
  cursorOf(url) === 0
    ? ok({ answers: [answer], hasNext: true, nextCursor: 2 })
    : ok({ answers: [second], hasNext: false, nextCursor: 4 });

async function submitFeedback(memo = '') {
  await act(async () => button('피드백')!.click());
  const radio = host.querySelector<HTMLInputElement>('input[value="WRONG_ANSWER"]')!;
  await act(async () => radio.click());
  if (memo) {
    const textarea = host.querySelector('textarea')!;
    await act(async () => {
      Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value')!.set!.call(
        textarea,
        memo,
      );
      textarea.dispatchEvent(new Event('input', { bubbles: true }));
    });
  }
  await act(async () => button('등록')!.click());
}

describe('대화 이력의 AI 답변', () => {
  it('AI 답변을 원천 고객 메시지 바로 뒤에 보이고 화면 계정으로 읽는다', async () => {
    await render();
    expect(items()[0]).toContain('고객 질문');
    expect(items()[1]).toContain('합성 AI 답변');
    expect(items()[2]).toContain('상담원 답장');
    const [url, init] = calls('/ai-answers')[0]!;
    expect(url).toBe(`/api/v1/admin/support/conversations/${ID}/ai-answers?cursor=0&size=20`);
    expect(new Headers(init?.headers).get(CONVERSATION_OPERATOR_HEADER)).toBe(OPERATOR);
  });

  it('AI 답변을 켜지 않으면 읽지 않는다', async () => {
    await render(null);
    expect(calls('/ai-answers')).toHaveLength(0);
    expect(items()).toHaveLength(2);
  });

  it('404 는 기능 꺼짐이라 오류 없이 AI 답변 영역을 숨긴다', async () => {
    routes.aiAnswers = () => failure(404, 'COMMON_001');
    await render();
    expect(items()).toHaveLength(2);
    expect(host.querySelector('[role="alert"]')).toBeNull();
    expect(host.textContent).not.toContain('AI 답변을 불러오지 못했습니다');
  });

  it('이미 남긴 내 피드백을 보이고 등록 버튼을 두지 않는다', async () => {
    routes.aiAnswers = () =>
      ok({ answers: [{ ...answer, myFeedback }], hasNext: false, nextCursor: 2 });
    await render();
    expect(items()[1]).toContain('내 피드백 · 근거 없음');
    expect(items()[1]).toContain('가린 메모');
    expect(button('피드백')).toBeUndefined();
  });

  it('등록 권한이 없는 역할에는 피드백 버튼을 두지 않는다', async () => {
    await render({ canFeedback: false });
    expect(items()[1]).toContain('합성 AI 답변');
    expect(button('피드백')).toBeUndefined();
  });

  it('사유 · 메모를 보내고 201 이면 내 피드백으로 바꾼다', async () => {
    routes.feedback = () =>
      ok(
        {
          ...myFeedback,
          reason: metadata('WRONG_ANSWER', '잘못된 안내'),
          memo: '보낸 메모',
          conversationId: ID,
          messageId: '31',
          created: true,
        },
        201,
      );
    await render();
    await act(async () => button('피드백')!.click());
    expect(host.textContent).toContain(FEEDBACK_MEMO_GUIDE);
    expect(host.textContent).toContain('0 / 500자');
    await act(async () => button('취소')!.click());
    await submitFeedback('보낸 메모');
    const [url, init] = calls('/feedback')[0]!;
    expect(url).toBe(`/api/v1/admin/support/conversations/${ID}/messages/31/feedback`);
    expect(init?.method).toBe('POST');
    expect(JSON.parse(String(init?.body))).toEqual({ reason: 'WRONG_ANSWER', memo: '보낸 메모' });
    expect(new Headers(init?.headers).get(CONVERSATION_OPERATOR_HEADER)).toBe(OPERATOR);
    expect(host.querySelector('[role="status"]')?.textContent).toBe('피드백을 등록했습니다.');
    expect(items()[1]).toContain('내 피드백 · 잘못된 안내');
    expect(button('피드백')).toBeUndefined();
  });

  it('500자를 넘는 메모는 보내지 않는다', async () => {
    await render();
    await submitFeedback('가'.repeat(501));
    expect(calls('/feedback')).toHaveLength(0);
    expect(host.textContent).toContain('501 / 500자');
    expect(host.textContent).toContain('메모는 500자 이하로 적어 주세요.');
  });

  it('409 는 이미 다른 내용으로 남긴 피드백이라 안내하고 처음부터 다시 읽는다', async () => {
    routes.feedback = () => failure(409, 'SUPPORT_031');
    await render();
    await submitFeedback();
    expect(host.querySelector('[role="alert"]')?.textContent).toBe(FEEDBACK_CONFLICT);
    expect(calls('/ai-answers').map(([url]) => String(url))).toEqual([
      expect.stringContaining('cursor=0'),
      expect.stringContaining('cursor=0'),
    ]);
  });

  it('403 이면 등록 버튼을 숨기고 권한 안내를 둔다', async () => {
    routes.feedback = () => failure(403, 'SECURITY_005');
    await render();
    await submitFeedback();
    expect(host.textContent).toContain(FORBIDDEN_INLINE);
    expect(button('피드백')).toBeUndefined();
    expect(button('등록')).toBeUndefined();
  });

  it('등록이 404(기능 꺼짐)면 AI 답변을 숨기고 짧은 안내만 남긴다', async () => {
    routes.feedback = () => failure(404, 'COMMON_001');
    await render();
    await submitFeedback();
    expect(items()).toHaveLength(2);
    expect(host.textContent).toContain(FEEDBACK_DISABLED);
  });

  it('대화가 없다는 404(SUPPORT_010)는 기능 꺼짐으로 숨기지 않고 상담 없음 처리로 넘긴다', async () => {
    routes.aiAnswers = () => failure(404, 'SUPPORT_010');
    await render();
    expect(onReadMissing).toHaveBeenCalledOnce();
    expect(host.textContent).not.toContain(FEEDBACK_DISABLED);
  });

  it('피드백 버튼마다 답변을 식별하는 이름을 붙인다', async () => {
    await render();
    const label = button('피드백')?.getAttribute('aria-label') ?? '';
    expect(label).toMatch(/^AI 답변\(.+\) 피드백$/);
  });
});

describe('AI 답변 이어 읽기', () => {
  it('hasNext 면 다음 커서로 이어 읽고 끝나면 더 불러오기를 두지 않는다', async () => {
    routes.aiAnswers = twoPages;
    await render();
    expect(aiCursors()).toEqual(['0', '2']);
    expect(items().map((item) => item.includes('AI 답변'))).toEqual([false, true, true, false]);
    expect(items()[2]).toContain('둘째 AI 답변');
    expect(button('AI 답변 더 불러오기')).toBeUndefined();
  });

  it('한 번에 10페이지까지만 읽고, 더 불러오기는 마지막 커서부터 잇는다', async () => {
    routes.aiAnswers = (url) => ok({ answers: [], hasNext: true, nextCursor: cursorOf(url) + 1 });
    await render();
    expect(aiCursors()).toEqual(['0', '1', '2', '3', '4', '5', '6', '7', '8', '9']);
    await act(async () => button('AI 답변 더 불러오기')!.click());
    expect(aiCursors()).toHaveLength(20);
    expect(aiCursors()[10]).toBe('10');
  });

  it('nextCursor 가 전진하지 않으면 같은 페이지를 되풀이하지 않고 멈춘다', async () => {
    routes.aiAnswers = () => ok({ answers: [answer], hasNext: true, nextCursor: 0 });
    await render();
    expect(aiCursors()).toEqual(['0']);
    expect(items()[1]).toContain('합성 AI 답변');
  });

  it('다시 읽기(reload)는 커서 0 부터 처음부터 다시 읽는다', async () => {
    routes.aiAnswers = twoPages;
    routes.feedback = () => failure(409, 'SUPPORT_031');
    await render();
    await submitFeedback();
    expect(aiCursors()).toEqual(['0', '2', '0', '2']);
  });
});

describe('등록 결과를 모를 때', () => {
  it.each([
    ['504', () => failure(504, 'GATEWAY_004')],
    ['연결 끊김', () => Promise.reject(new TypeError('Failed to fetch'))],
    [
      '응답 모양 불일치',
      () => ok({ ...myFeedback, conversationId: ID, messageId: '99', created: true }, 201),
    ],
  ] as const)('%s: 다시 보내지 않고 AI 답변을 처음부터 다시 읽는다', async (_, feedback) => {
    routes.feedback = feedback;
    await render();
    await submitFeedback();
    expect(calls('/feedback')).toHaveLength(1);
    expect(aiCursors()).toEqual(['0', '0']);
    expect(host.querySelector('[role="alert"]')?.textContent).toContain(
      '등록 결과를 확인하지 못했습니다',
    );
  });
});
