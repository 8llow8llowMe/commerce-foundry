// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { SessionProvider } from '@/components/auth/SessionProvider';
import { LocaleProvider } from '@/components/i18n/LocaleProvider';
import { getDictionary } from '@/lib/i18n/dictionaries';
import { SupportWidget } from './SupportWidget';

vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh: vi.fn() }) }));
vi.mock('next/link', () => ({ default: () => null }));
(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

type Locale = 'ko' | 'en';
type Message = { id: string; seq: number; authorType: string; content: string };
type Socket = {
  onmessage?: (event: { data: string }) => void;
  onclose?: (event: { code: number }) => void;
  close: ReturnType<typeof vi.fn>;
};

const answerText = 'First sentence. Second sentence.';
const oldAnswer = { id: '102', seq: 2, authorType: 'AI', content: 'Old answer' };
const question = { id: '103', seq: 3, authorType: 'CUSTOMER', content: 'New question' };
const answer = { id: '104', seq: 4, authorType: 'AI', content: answerText };
const sent = {
  ...question,
  faqAnswer: { ...answer, authorType: undefined, sourceCustomerMessageId: question.id },
};

const sockets: Socket[] = [];
let server: { id: string; status: string; messages: Message[] };
/** 메시지 전송의 응답. 시험이 정한 때에 끝난다 */
let finishSend: (response: Response) => Promise<void>;
let historyReads: number;
let copy: ReturnType<typeof getDictionary>['support'];
let container: HTMLDivElement;
let root: Root;

function envelope(body: unknown, status = 200) {
  return Response.json(
    {
      dataHeader: {
        success: status === 200,
        resultCode: null,
        resultMessage: null,
        fieldErrors: null,
      },
      dataBody: body,
    },
    { status },
  );
}

async function respond(url: string, method: string) {
  if (url.endsWith('/guest-sessions')) return envelope(null);
  if (url.endsWith('/stream-tickets')) {
    return envelope({ ticket: 'A'.repeat(43), path: '/ws/v1/support', expiresInSeconds: 60 });
  }
  if (url.includes('/messages?')) {
    historyReads += 1;
    const cursor = Number(new URL(url, 'https://shop.example').searchParams.get('cursor'));
    const messages = server.messages.filter(({ seq }) => seq > cursor);
    const lastSeq = server.messages.at(-1)?.seq ?? 0;
    return envelope({ messages, hasNext: false, nextCursor: lastSeq, lastSeq });
  }
  if (method === 'POST' && url.endsWith('/messages')) {
    return new Promise<Response>((resolve) => {
      finishSend = (response) => act(async () => resolve(response));
    });
  }
  return envelope({ id: server.id, status: server.status });
}

function button(label: string) {
  const match = [...container.querySelectorAll('button')].find(
    (node) => node.textContent === label,
  );
  if (!match) throw new Error(`Missing button: ${label}`);
  return match;
}
const click = (label: string) => act(async () => button(label).click());
const advance = (ms: number) => act(async () => vi.advanceTimersByTimeAsync(ms));
const history = () => [...container.querySelectorAll('li')].map((node) => node.textContent);
const frame = (type: string, fields?: object) =>
  act(async () => sockets.at(-1)?.onmessage?.({ data: JSON.stringify({ type, ...fields }) }));
const delta = (index: number, text: string, source = question.id) =>
  frame('answer.delta', {
    conversationId: server.id,
    sourceCustomerMessageId: source,
    index,
    text,
  });

async function open({ guest = false, locale = 'en' as Locale } = {}) {
  copy = getDictionary(locale).support;
  act(() =>
    root.render(
      <LocaleProvider locale={locale} prefix="" dict={getDictionary(locale)}>
        <SessionProvider signedIn={!guest} supportGuest={guest}>
          <SupportWidget realtime />
        </SessionProvider>
      </LocaleProvider>,
    ),
  );
  const dialog = container.querySelector('dialog')!;
  dialog.showModal = () => {
    dialog.open = true;
  };
  dialog.close = () => {
    dialog.open = false;
    dialog.dispatchEvent(new Event('close'));
  };
  await click(copy.title);
  await frame('snapshot');
  await advance(100);
}

async function send(content = question.content) {
  const input = container.querySelector('textarea')!;
  act(() => {
    Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value')?.set?.call(
      input,
      content,
    );
    input.dispatchEvent(new Event('input', { bubbles: true }));
  });
  await click(copy.send);
}

/** 서버가 저장한 메시지를 알리고 이력 조회까지 끝낸다 */
async function store(...messages: Message[]) {
  server.messages.push(...messages);
  await frame('message.created');
  await advance(100);
}

/** 회원이 질문을 보내 첫 조각이 보이는 상태 */
async function openWriting(options?: { locale?: Locale }) {
  await open(options);
  await send();
  await store(question);
  await delta(0, 'First sentence.');
  expect(history().at(-1)).toBe(`${copy.aiWriting}First sentence.`);
}

/** jsdom 에는 배치가 없어 이력 영역의 높이를 정해 준다 */
function scrollable(initial: number) {
  let height = initial;
  const scroll = container.querySelector('ol')!.parentElement!;
  Object.defineProperties(scroll, {
    scrollHeight: { get: () => height },
    clientHeight: { get: () => 200 },
  });
  return {
    scroll,
    resize(next: number) {
      height = next;
    },
    scrollTo(top: number) {
      act(() => {
        scroll.scrollTop = top;
        scroll.dispatchEvent(new Event('scroll', { bubbles: true }));
      });
    },
  };
}

const settled = () => [`${copy.ai}Old answer`, `${copy.customer}New question`];

beforeEach(() => {
  sockets.length = 0;
  historyReads = 0;
  server = { id: '123', status: 'AI_ACTIVE', messages: [oldAnswer] };
  vi.useFakeTimers();
  vi.spyOn(Math, 'random').mockReturnValue(0);
  vi.spyOn(document, 'visibilityState', 'get').mockReturnValue('visible');
  vi.spyOn(document, 'hasFocus').mockReturnValue(true);
  vi.stubGlobal('fetch', (url: string, init?: RequestInit) => respond(url, init?.method ?? 'GET'));
  vi.stubGlobal(
    'WebSocket',
    class {
      close = vi.fn();
      send = vi.fn();
      constructor() {
        sockets.push(this);
      }
    },
  );
  container = document.createElement('div');
  document.body.append(container);
  root = createRoot(container);
});

afterEach(() => {
  act(() => root.unmount());
  container.remove();
  vi.useRealTimers();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

describe('작성 중인 자동 답변', () => {
  it.each(['ko', 'en'] as const)(
    '%s 화면에서 질문 뒤에 조각을 순서대로 이어 보이고 이력을 다시 읽지 않는다',
    async (locale) => {
      await openWriting({ locale });
      const reads = historyReads;
      await delta(1, ' <b>Second</b> sentence.');
      await advance(1_000);
      expect(history()).toEqual([
        ...settled(),
        `${copy.aiWriting}First sentence. <b>Second</b> sentence.`,
      ]);
      expect(container.querySelector('li b')).toBeNull();
      expect(historyReads).toBe(reads);
      // 조각은 알림 영역 밖에 있고, 새 답변 알림과 해결 확인의 대상이 아니다.
      const bubble = container.querySelector('li:last-child');
      expect(bubble?.closest('[aria-live], [role="status"], [role="alert"], [role="log"]')).toBe(
        null,
      );
      expect(container.textContent).not.toContain(copy.newAiReply);
      expect(container.textContent).not.toContain(copy.resolve);
    },
  );

  it('질문이 이력에 오기 전에 온 조각은 질문과 함께 보인다', async () => {
    await open();
    await send();
    await delta(0, 'First sentence.');
    expect(history()).toEqual([`${copy.ai}Old answer`]);
    await store(question);
    expect(history()).toEqual([...settled(), `${copy.aiWriting}First sentence.`]);
  });

  it.each(['전송 응답', '이력'])(
    '완성 답변이 %s으로 먼저 와도 한 번만 보이고 한 번만 알린다',
    async (first) => {
      await openWriting();
      const seen: number[] = [];
      const observer = new MutationObserver(() => {
        seen.push(history().filter((text) => text?.includes('First sentence.')).length);
      });
      observer.observe(container, { childList: true, subtree: true, characterData: true });
      const done = [...settled(), `${copy.ai}${answerText}`];
      if (first === '이력') {
        await store(answer);
        expect(history()).toEqual(done);
        await delta(1, ' Late sentence.');
        await finishSend(envelope(sent));
      } else {
        await finishSend(envelope(sent));
        expect(history()).toEqual(done);
        await delta(1, ' Late sentence.');
        await store(answer);
      }
      await advance(100);
      await delta(0, 'Late first sentence.');
      expect(history()).toEqual(done);
      expect(container.textContent?.split(copy.newAiReply)).toHaveLength(2);
      expect(button(copy.resolve).disabled).toBe(false);
      observer.disconnect();
      expect(new Set(seen)).toEqual(new Set([1]));
    },
  );

  it('조각 없이 끝난 전송의 늦은 첫 조각도 보이지 않는다', async () => {
    await open();
    await send();
    await finishSend(envelope({ ...question, faqNotice: 'Fixed notice' }));
    await delta(0, 'Late sentence.');
    expect(history()).toEqual(settled());
    expect(container.textContent).toContain('Fixed notice');
  });

  it.each([
    [
      '폐기',
      () =>
        frame('answer.discarded', {
          conversationId: '123',
          sourceCustomerMessageId: question.id,
        }),
    ],
    ['순번 빈틈', () => delta(2, ' Third sentence.')],
    ['순번 중복', () => delta(0, 'First sentence.')],
    ['전송 실패', () => finishSend(envelope(null, 503))],
    [
      '상담원 수락',
      async () => {
        server.status = 'HUMAN_ACTIVE';
        await frame('conversation.status.changed');
        await advance(100);
      },
    ],
  ])('%s에서 지우고 뒤에 온 조각을 보이지 않는다', async (_name, end) => {
    await openWriting();
    await end();
    expect(history()).toEqual(settled());
    await delta(1, ' Second sentence.');
    await delta(0, 'First sentence.');
    expect(history()).toEqual(settled());
  });

  it.each(['WAITING_AGENT', 'HUMAN_ACTIVE'])('%s에서 온 조각은 보이지 않는다', async (status) => {
    server = { ...server, status, messages: [oldAnswer, question] };
    await open();
    await delta(0, 'First sentence.');
    expect(history()).toEqual(settled());
  });

  it('상담원 대기로 바뀌었다가 자동 상담으로 돌아와도 되살아나지 않는다', async () => {
    await openWriting();
    for (const status of ['WAITING_AGENT', 'AI_ACTIVE']) {
      server.status = status;
      await frame('conversation.status.changed');
      await advance(100);
      expect(history()).toEqual(settled());
    }
  });

  it('재연결하면 지우고 이어진 조각 대신 완성 답변을 보인다', async () => {
    await openWriting();
    act(() => sockets.at(-1)?.onclose?.({ code: 1006 }));
    expect(history()).toEqual(settled());
    await advance(1_000);
    expect(sockets).toHaveLength(2);
    await frame('snapshot');
    await delta(1, ' Second sentence.');
    expect(history()).toEqual(settled());
    await store(answer);
    expect(history()).toEqual([...settled(), `${copy.ai}${answerText}`]);
  });

  it('탭을 벗어났다 돌아오면 남지 않는다', async () => {
    await openWriting();
    act(() => window.dispatchEvent(new Event('blur')));
    act(() => window.dispatchEvent(new Event('focus')));
    await advance(100);
    expect(history()).toEqual(settled());
  });

  it('보이는 중에 창을 닫으면 지우고 다시 열어도 이어 붙이지 않는다', async () => {
    await openWriting();
    await click(copy.close);
    expect(history()).toEqual([]);
    await click(copy.title);
    await frame('snapshot');
    await advance(100);
    expect(history()).toEqual(settled());
    await delta(1, ' Second sentence.');
    expect(history()).toEqual(settled());
  });

  it('다른 대화로 바뀌면 앞 대화의 조각을 버리고 새 대화의 조각만 보인다', async () => {
    await open();
    await store(question);
    await delta(0, 'First sentence.');
    expect(history()).toHaveLength(3);
    server.status = 'RESOLVED';
    await frame('conversation.status.changed');
    await advance(100);
    // 원본 아이디가 같아도 앞 대화의 끝난 상태를 이어받지 않는다.
    server = { id: '456', status: 'AI_ACTIVE', messages: [{ ...question, seq: 1 }] };
    await click(copy.startNew);
    await frame('snapshot');
    await advance(100);
    const opened = [`${copy.customer}New question`];
    expect(history()).toEqual(opened);
    await frame('answer.delta', {
      conversationId: '123',
      sourceCustomerMessageId: question.id,
      index: 0,
      text: 'Old conversation.',
    });
    expect(history()).toEqual(opened);
    await delta(0, 'New conversation.');
    expect(history()).toEqual([...opened, `${copy.aiWriting}New conversation.`]);
  });

  it('다른 탭의 질문에 답변을 쓰는 중에 다음 메시지를 보내면 지운다', async () => {
    await open();
    await store(question);
    await delta(0, 'First sentence.');
    expect(history()).toHaveLength(3);
    await send('Next question');
    expect(history()).toEqual(settled());
    await delta(1, ' Second sentence.');
    expect(history()).toEqual(settled());

    const next = { ...question, id: '105', seq: 4, content: 'Next question' };
    await store(next);
    await delta(0, 'Next answer.', next.id);
    expect(history().slice(2)).toEqual([
      `${copy.customer}Next question`,
      `${copy.aiWriting}Next answer.`,
    ]);
  });

  it('위로 올려 읽는 중이면 조각과 완성 답변이 끌어내리지 않는다', async () => {
    await openWriting();
    const { scroll, resize, scrollTo } = scrollable(500);
    scrollTo(300);
    resize(600);
    await delta(1, ' Second sentence.');
    expect(scroll.scrollTop).toBe(600);

    scrollTo(100);
    resize(700);
    await delta(2, ' Third sentence.');
    expect(scroll.scrollTop).toBe(100);
    await store(answer);
    expect(scroll.scrollTop).toBe(100);

    // 조각이 없던 새 메시지는 지금처럼 끝으로 내린다.
    await store({ ...question, id: '105', seq: 5 });
    expect(scroll.scrollTop).toBe(700);
  });
});

// 비회원은 질문이 이력보다 조각과 함께 먼저 보이고, 회원은 이력으로 온 질문이 끝으로 내린다.
it.each([true, false])(
  '위로 올린 뒤 보내도 질문과 작성 중인 답변을 따라 내려간다: 비회원 %s',
  async (guest) => {
    await open({ guest });
    const { scroll, resize, scrollTo } = scrollable(500);
    scrollTo(0);
    await send();
    expect(scroll.scrollTop).toBe(0);
    resize(600);
    if (!guest) {
      await store(question);
      expect(scroll.scrollTop).toBe(600);
    }
    await delta(0, 'First sentence.');
    expect(scroll.scrollTop).toBe(600);
    resize(700);
    await delta(1, ' Second sentence.');
    expect(scroll.scrollTop).toBe(700);
    resize(800);
    await finishSend(envelope(sent));
    expect(history()).toEqual([...settled(), `${copy.ai}${answerText}`]);
    expect(scroll.scrollTop).toBe(800);
  },
);

describe('비회원의 작성 중인 자동 답변', () => {
  it('이력을 읽지 못하는 전송 중에는 보내는 내용 뒤에 보이고, 응답이 오면 완성 답변만 남긴다', async () => {
    server.messages = [];
    await open({ guest: true });
    const reads = historyReads;
    await send();
    expect(history()).toEqual([]);
    await delta(0, 'First sentence.');
    await frame('message.created');
    await delta(1, ' Second sentence.');
    await advance(1_000);
    expect(historyReads).toBe(reads);
    expect(history()).toEqual([
      `${copy.customer}New question`,
      `${copy.aiWriting}First sentence. Second sentence.`,
    ]);

    server.messages = [question, answer];
    await finishSend(envelope(sent));
    const done = [`${copy.customer}New question`, `${copy.ai}${answerText}`];
    expect(history()).toEqual(done);
    await advance(100);
    expect(historyReads).toBe(reads + 1);
    expect(history()).toEqual(done);
  });

  it('전송 응답이 늦어 이력에 완성 답변이 먼저 와도 질문과 답변을 한 번씩만 보인다', async () => {
    await open({ guest: true });
    await send();
    await delta(0, 'First sentence.');
    await store(question, answer);
    await advance(15_000);
    const done = [...settled(), `${copy.ai}${answerText}`];
    expect(history()).toEqual(done);
    await delta(1, ' Second sentence.');
    await finishSend(envelope(sent));
    expect(history()).toEqual(done);
  });

  it('전송에 실패하면 조각과 보내던 질문을 함께 지우고 초안은 남긴다', async () => {
    await open({ guest: true });
    await send();
    await delta(0, 'First sentence.');
    expect(history()).toHaveLength(3);
    await finishSend(envelope(null, 503));
    expect(history()).toEqual([`${copy.ai}Old answer`]);
    expect(container.querySelector('textarea')?.value).toBe(question.content);
  });

  it('조각이 오지 않으면 전송 중인 질문을 미리 보이지 않는다', async () => {
    await open({ guest: true });
    await send();
    await advance(1_000);
    expect(history()).toEqual([`${copy.ai}Old answer`]);
    expect(container.textContent).not.toContain(copy.aiWriting);
    await finishSend(envelope(sent));
    expect(history()).toEqual([...settled(), `${copy.ai}${answerText}`]);
  });
});
