// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { startSupportRealtime } from './support-realtime';

type Socket = {
  onmessage?: (event: { data: unknown }) => void;
  onclose?: (event: { code: number }) => void;
  close: ReturnType<typeof vi.fn>;
};
const sockets: Socket[] = [];
const sync = vi.fn(async () => {});
const onAnswer = vi.fn();
let stream: ReturnType<typeof startSupportRealtime>;

const delta = {
  type: 'answer.delta',
  conversationId: '123',
  sourceCustomerMessageId: '7',
  index: 0,
  text: 'First.',
};
const receive = (frame: unknown) =>
  sockets.at(-1)?.onmessage?.({ data: typeof frame === 'string' ? frame : JSON.stringify(frame) });

beforeEach(async () => {
  sockets.length = 0;
  sync.mockClear();
  onAnswer.mockClear();
  vi.useFakeTimers();
  vi.spyOn(Math, 'random').mockReturnValue(0);
  vi.spyOn(document, 'visibilityState', 'get').mockReturnValue('visible');
  vi.spyOn(document, 'hasFocus').mockReturnValue(true);
  vi.stubGlobal('fetch', async () =>
    Response.json({
      dataHeader: { success: true, resultCode: null, resultMessage: null, fieldErrors: null },
      dataBody: { ticket: 'A'.repeat(43), path: '/ws/v1/support', expiresInSeconds: 60 },
    }),
  );
  vi.stubGlobal(
    'WebSocket',
    class {
      close = vi.fn();
      constructor() {
        sockets.push(this);
      }
    },
  );
  stream = startSupportRealtime({
    conversationId: '123',
    cursor: () => 0,
    sync,
    onAccessLost: vi.fn(),
    onResume: vi.fn(),
    onConnection: vi.fn(),
    onAnswer,
  });
  await vi.advanceTimersByTimeAsync(0);
});

afterEach(() => {
  stream.stop();
  vi.useRealTimers();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

async function subscribe() {
  receive({ type: 'snapshot' });
  await vi.advanceTimersByTimeAsync(100);
  sync.mockClear();
}

describe('자동 답변 조각', () => {
  it('조각과 폐기를 넘기고 이력을 다시 읽지 않는다', async () => {
    receive(delta);
    expect(onAnswer).not.toHaveBeenCalled();
    await subscribe();
    receive({ ...delta, extra: 'ignored' });
    receive({ type: 'answer.discarded', conversationId: '123', sourceCustomerMessageId: '7' });
    expect(onAnswer.mock.calls).toEqual([
      [{ type: 'answer.delta', sourceCustomerMessageId: '7', index: 0, text: 'First.' }],
      [{ type: 'answer.discarded', sourceCustomerMessageId: '7' }],
    ]);
    await vi.advanceTimersByTimeAsync(1_000);
    expect(sync).not.toHaveBeenCalled();
  });

  it.each([
    ['다른 대화', { ...delta, conversationId: '456' }],
    ['숫자 대화 아이디', { ...delta, conversationId: 123 }],
    ['숫자 원본 아이디', { ...delta, sourceCustomerMessageId: 7 }],
    ['빈 원본 아이디', { ...delta, sourceCustomerMessageId: '' }],
    ['음수 순번', { ...delta, index: -1 }],
    ['소수 순번', { ...delta, index: 0.5 }],
    ['문자 순번', { ...delta, index: '0' }],
    ['빈 본문', { ...delta, text: '' }],
    ['본문 없음', { ...delta, text: undefined }],
    ['객체 본문', { ...delta, text: { html: 'x' } }],
    ['다른 대화의 폐기', { ...delta, type: 'answer.discarded', conversationId: '456' }],
    ['원본 없는 폐기', { type: 'answer.discarded', conversationId: '123' }],
    ['모르는 프레임', { ...delta, type: 'answer.finished' }],
    ['배열', [delta]],
    ['null', null],
    ['깨진 JSON', '{"type":"answer.delta"'],
  ])('무시하고 연결을 유지한다: %s', async (_name, frame) => {
    await subscribe();
    const log = vi.spyOn(console, 'error');
    receive(frame);
    await vi.advanceTimersByTimeAsync(1_000);
    expect(onAnswer).not.toHaveBeenCalled();
    expect(sync).not.toHaveBeenCalled();
    expect(log).not.toHaveBeenCalled();
    expect(sockets).toHaveLength(1);
    expect(sockets[0]?.close).not.toHaveBeenCalled();

    receive(delta);
    expect(onAnswer).toHaveBeenCalledTimes(1);
  });

  it('구독이 끊기거나 멈추면 한 번 알리고, 다시 구독하기 전의 조각은 넘기지 않는다', async () => {
    await subscribe();
    sockets[0]?.onclose?.({ code: 1006 });
    expect(onAnswer.mock.calls).toEqual([[null]]);
    await vi.advanceTimersByTimeAsync(1_000);
    expect(sockets).toHaveLength(2);
    receive(delta);
    expect(onAnswer).toHaveBeenCalledTimes(1);
    await subscribe();
    window.dispatchEvent(new Event('blur'));
    expect(onAnswer.mock.calls).toEqual([[null], [null]]);
  });
});
