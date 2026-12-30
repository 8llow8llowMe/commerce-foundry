// @vitest-environment jsdom

import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { FORBIDDEN_INLINE, SESSION_EXPIRED_ON_SAVE } from '@/lib/api-errors';
import {
  CONVERSATION_OPERATOR_HEADER,
  CONVERSATION_SESSION_CHANGED,
} from '@/lib/support/conversations';
import { HOLD_RESULT_UNKNOWN } from '@/lib/support/retention-hold';
import { ConversationRetentionHold } from './ConversationRetentionHold';

const ID = '12';
const OPERATOR = '100';
const PATH = `/api/v1/admin/support/conversations/${ID}/retention-holds`;
const PLACE = '보류 걸기';
const RELEASE = '보류 풀기';
const REFRESH = '보류 상태 새로고침';
const RETRY = '다시 불러오기';
const NONE = '보류 없음 — 보존 기간이 지나면 본문이 지워질 수 있습니다.';
const READ_FAILED = '보류 상태를 불러오지 못했습니다. 상담의 다른 기능은 그대로 쓸 수 있습니다.';
const NO_PERMISSION = '보류를 걸거나 풀 권한이 없습니다.';

const reason = (code: string, name: string, description = '') => ({ code, name, description });
const active = {
  holdId: '92',
  reason: reason('CUSTOMER_DISPUTE', '고객 분쟁', '근거로 남깁니다.'),
  placedByMemberId: OPERATOR,
  placedAt: '2026-12-30T03:00:00Z',
  release: null,
};
const released = {
  holdId: '90',
  reason: reason('NEW_REASON', '새로 생긴 사유'),
  placedByMemberId: '200',
  placedAt: '2026-12-28T03:00:00Z',
  release: {
    reason: reason('PLACED_BY_MISTAKE', '잘못 등록'),
    releasedByMemberId: OPERATOR,
    releasedAt: '2026-12-29T03:00:00Z',
  },
};
const none = { conversationId: ID, contentErased: false, activeHold: null, holds: [] };
const held = { ...none, activeHold: active, holds: [active, released] };
const ended = {
  ...active,
  release: {
    reason: reason('REASON_ENDED', '보류 사유 종료'),
    releasedByMemberId: OPERATOR,
    releasedAt: '2026-12-31T03:00:00Z',
  },
};
const freed = { ...none, holds: [ended, released] };

function ok(body: unknown, status = 200) {
  return Response.json({ dataHeader: { success: true }, dataBody: body }, { status });
}
function failure(status: number, resultCode: string, retryAfter?: string) {
  const response = Response.json(
    { dataHeader: { success: false, resultCode, resultMessage: '서버 문구' } },
    { status },
  );
  if (retryAfter) response.headers.set('Retry-After', retryAfter);
  return response;
}

function deferred() {
  let resolve!: (response: Response) => void;
  const promise = new Promise<Response>((done) => (resolve = done));
  return { promise, resolve };
}

type Reply = () => Response | Promise<Response>;

describe('본문 삭제 보류', () => {
  const fetchMock = vi.fn<typeof fetch>();
  const onReadDenied = vi.fn();
  const onReadMissing = vi.fn();
  const onWriteForbidden = vi.fn();
  let read: Reply;
  let write: Reply;
  let host: HTMLDivElement;
  let root: Root;

  beforeEach(() => {
    read = () => ok(none);
    write = () => failure(500, 'FIXTURE');
    fetchMock
      .mockReset()
      .mockImplementation(async (_, init) => (init?.method === 'POST' ? write() : read()));
    onReadDenied.mockReset();
    onReadMissing.mockReset();
    onWriteForbidden.mockReset();
    vi.stubGlobal('fetch', fetchMock);
    vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
    host = document.createElement('div');
    document.body.append(host);
    root = createRoot(host);
  });
  afterEach(async () => {
    await act(async () => root.unmount());
    host.remove();
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  async function render({ canWrite = true, operatorId = OPERATOR as string | null } = {}) {
    await act(async () =>
      root.render(
        <ConversationRetentionHold
          conversationId={ID}
          operatorId={operatorId}
          canWrite={canWrite}
          onWriteForbidden={onWriteForbidden}
          onReadDenied={onReadDenied}
          onReadMissing={onReadMissing}
        />,
      ),
    );
  }

  const button = (label: string) =>
    [...host.querySelectorAll('button')].find((node) => node.textContent === label);
  const click = (label: string) => act(async () => button(label)!.click());
  const radios = () => [...host.querySelectorAll<HTMLInputElement>('input[type="radio"]')];
  const choose = (code: string) =>
    act(async () => host.querySelector<HTMLInputElement>(`input[value="${code}"]`)!.click());
  const form = () => host.querySelector('form');
  const submit = () =>
    act(async () => form()!.querySelector<HTMLButtonElement>('button[type="submit"]')!.click());
  const reads = () => fetchMock.mock.calls.filter(([, init]) => init?.method !== 'POST');
  const writes = () => fetchMock.mock.calls.filter(([, init]) => init?.method === 'POST');
  const history = () => [...host.querySelectorAll('ol > li')].map((node) => node.textContent);
  const alert = () => host.querySelector('[role="alert"]')?.textContent;
  const blocked = (label: string) => button(label)?.getAttribute('aria-disabled');

  async function place(code = 'CUSTOMER_DISPUTE') {
    await click(PLACE);
    await choose(code);
    await submit();
  }
  async function release(code = 'REASON_ENDED') {
    await click(RELEASE);
    await choose(code);
    await submit();
  }

  describe('표시', () => {
    it('보류가 없으면 지워질 수 있음과 빈 이력을 보이고, 화면 계정으로 캐시 없이 읽는다', async () => {
      await render();
      expect(host.textContent).toContain(NONE);
      expect(host.textContent).toContain('보류 이력이 없습니다.');
      expect(host.textContent).not.toContain('이미 지운 메시지');
      expect(button(PLACE)).toBeDefined();
      expect(button(RELEASE)).toBeUndefined();
      expect(reads()).toHaveLength(1);
      const [url, init] = reads()[0]!;
      expect(url).toBe(PATH);
      expect(init?.cache).toBe('no-store');
      expect(new Headers(init?.headers).get(CONVERSATION_OPERATOR_HEADER)).toBe(OPERATOR);
    });

    it('걸린 보류의 사유 · 사람 · 시각과 이력 전체를 받은 순서대로 보인다', async () => {
      read = () => ok(held);
      await render();
      const current = host.querySelector('dl')!.textContent;
      expect(host.textContent).toContain('보류 중 — 풀기 전까지 본문을 지우지 않습니다.');
      expect(host.textContent).not.toContain('보류 없음');
      expect(current).toContain('고객 분쟁근거로 남깁니다.');
      expect(current).toContain('건 사람나');
      expect(host.querySelector('dl time')?.getAttribute('datetime')).toBe(active.placedAt);
      expect(history()).toHaveLength(2);
      expect(history()[0]).toMatch(/^고객 분쟁걸기 · 나 · .+보류 중$/);
      // 모르는 사유 코드도 서버 이름으로 보인다
      expect(history()[1]).toMatch(
        /^새로 생긴 사유걸기 · 운영자 ID 200 · .+풀기 · 잘못 등록 · 나 · /,
      );
      expect(button(RELEASE)).toBeDefined();
      expect(button(PLACE)).toBeUndefined();
    });

    it.each([
      ['보류 없음', none],
      ['보류 중', held],
    ])('%s: 이미 지운 메시지가 있으면 되돌릴 수 없음을 함께 보인다', async (label, body) => {
      read = () => ok({ ...body, contentErased: true });
      await render();
      expect(host.textContent).toContain(label);
      expect(host.textContent).toContain(
        '보존 기간이 지나 이미 지운 메시지가 있습니다. 보류해도 지운 본문은 되돌릴 수 없습니다.',
      );
    });

    it('권한이 없으면 버튼 대신 한 줄 안내를 두고 상태 · 이력은 그대로 보인다', async () => {
      read = () => ok(held);
      await render({ canWrite: false });
      expect(host.textContent).toContain(NO_PERMISSION);
      expect(host.textContent).toContain('보류 중 —');
      expect(history()).toHaveLength(2);
      expect(button(PLACE)).toBeUndefined();
      expect(button(RELEASE)).toBeUndefined();
      expect(button(REFRESH)).toBeDefined();
    });
  });

  describe('조회 실패', () => {
    it.each([
      ['DDL 적용 전 500', () => failure(500, 'COMMON_000')],
      ['경로 없음 404', () => failure(404, 'COMMON_001')],
      ['연결 끊김', () => Promise.reject(new TypeError('Failed to fetch'))],
      ['다른 상담의 응답', () => ok({ ...none, conversationId: '99' })],
    ] as const)('%s: 영역 안에서만 알리고 다시 불러온다', async (_, reply) => {
      read = reply;
      await render();
      expect(alert()).toBe(READ_FAILED);
      expect(host.textContent).not.toContain('보류 없음');
      expect(host.textContent).not.toContain('보류 이력');
      expect(button(PLACE)).toBeUndefined();
      expect(onReadDenied).not.toHaveBeenCalled();
      expect(onReadMissing).not.toHaveBeenCalled();

      const retry = button(RETRY)!;
      expect(retry.getAttribute('aria-label')).toBe('보류 상태 다시 불러오기');
      retry.focus();
      read = () => ok(none);
      await act(async () => retry.click());
      expect(host.textContent).toContain(NONE);
      expect(alert()).toBeUndefined();
      // 같은 버튼이 남아 초점을 잃지 않는다
      expect(document.activeElement).toBe(button(REFRESH));
    });

    it('403 은 권한 문구로 알리고 상세의 권한 처리로 넘기지 않는다', async () => {
      read = () => failure(403, 'SECURITY_005');
      await render();
      expect(alert()).toBe(
        '이 기능을 사용할 권한이 없습니다. 상담의 다른 기능은 그대로 쓸 수 있습니다.',
      );
      expect(button(PLACE)).toBeUndefined();
      expect(onReadDenied).not.toHaveBeenCalled();
    });

    it.each([
      ['계정 전환', CONVERSATION_SESSION_CHANGED, true],
      ['세션 만료', 'SECURITY_001', false],
    ])('401 %s 은 상세의 처리로 넘긴다', async (_, code, changed) => {
      read = () => failure(401, code);
      await render();
      expect(onReadDenied).toHaveBeenCalledExactlyOnceWith('unauthorized', changed);
      expect(alert()).toBeUndefined();
    });

    it('404 SUPPORT_010 은 상담 없음으로 넘긴다', async () => {
      read = () => failure(404, 'SUPPORT_010');
      await render();
      expect(onReadMissing).toHaveBeenCalledOnce();
    });

    it('429 는 Retry-After 동안 다시 불러오지 않는다', async () => {
      vi.useFakeTimers();
      read = () => failure(429, 'GATEWAY_006', '7');
      await render();
      expect(alert()).toContain(READ_FAILED);
      await act(async () => vi.advanceTimersByTimeAsync(6_999));
      expect(blocked(RETRY)).toBe('true');
      await click(RETRY);
      expect(reads()).toHaveLength(1);

      read = () => ok(none);
      await act(async () => vi.advanceTimersByTimeAsync(1));
      expect(blocked(RETRY)).toBe('false');
      expect(reads()).toHaveLength(1);
      await click(RETRY);
      expect(reads()).toHaveLength(2);
      expect(host.textContent).toContain(NONE);
    });

    it('다시 읽기가 실패하면 앞서 읽은 상태와 버튼을 남기지 않는다', async () => {
      read = () => ok(held);
      await render();
      read = () => failure(503, 'FIXTURE');
      await click(REFRESH);
      expect(alert()).toBe(READ_FAILED);
      expect(host.textContent).not.toContain('보류 중');
      expect(button(RELEASE)).toBeUndefined();
      expect(button(RETRY)).toBeDefined();
    });
  });

  describe('자동 폴링 없음 · 늦은 응답', () => {
    it('시간이 지나도 스스로 다시 읽지 않는다', async () => {
      vi.useFakeTimers();
      await render();
      await act(async () => vi.advanceTimersByTimeAsync(10 * 60_000));
      expect(reads()).toHaveLength(1);
    });

    it('다시 읽는 동안에는 이전 상태도 쓰기 버튼도 두지 않고 겹쳐 읽지 않는다', async () => {
      await render();
      const late = deferred();
      read = () => late.promise;
      await click(PLACE);
      await click(REFRESH);
      expect(form()).toBeNull();
      expect(host.textContent).toContain('보류 상태를 불러오는 중…');
      expect(host.textContent).not.toContain('보류 없음');
      expect(button(PLACE)).toBeUndefined();
      expect(blocked(REFRESH)).toBe('true');
      await click(REFRESH);
      expect(reads()).toHaveLength(2);
      await act(async () => late.resolve(ok(held)));
      expect(button(RELEASE)).toBeDefined();
    });

    it('쓰는 동안에는 다시 읽지 않아 옛 상태가 결과를 덮지 않는다', async () => {
      const late = deferred();
      write = () => late.promise;
      await render();
      await place();
      expect(blocked(REFRESH)).toBe('true');
      await click(REFRESH);
      expect(reads()).toHaveLength(1);
      await act(async () => late.resolve(ok(held, 201)));
      expect(host.textContent).toContain('보류 중 —');
      expect(reads()).toHaveLength(1);
    });

    it('영역이 사라진 뒤 끝난 읽기 · 쓰기는 화면에 알리지 않는다', async () => {
      const lateWrite = deferred();
      write = () => lateWrite.promise;
      await render();
      await place();
      await act(async () => root.render(null));
      await act(async () => lateWrite.resolve(failure(401, CONVERSATION_SESSION_CHANGED)));

      const lateRead = deferred();
      read = () => lateRead.promise;
      await render();
      const signal = reads().at(-1)![1]!.signal!;
      await act(async () => root.render(null));
      expect(signal.aborted).toBe(true);
      await act(async () => lateRead.resolve(failure(404, 'SUPPORT_010')));
      expect(onReadDenied).not.toHaveBeenCalled();
      expect(onReadMissing).not.toHaveBeenCalled();
    });
  });

  describe('걸기 · 풀기', () => {
    it('사유를 고르지 않으면 보내지 않고 칸 오류를 보인다', async () => {
      await render();
      await click(PLACE);
      expect(radios().map(({ value }) => value)).toEqual([
        'CUSTOMER_DISPUTE',
        'PAYMENT_DISPUTE',
        'LEGAL_REQUEST',
        'INCIDENT_INVESTIGATION',
      ]);
      expect(radios().some(({ checked }) => checked)).toBe(false);
      expect(host.querySelector('textarea, input[type="text"]')).toBeNull();
      await submit();
      expect(writes()).toHaveLength(0);
      const describedBy = host.querySelector('fieldset')!.getAttribute('aria-describedby')!;
      expect(document.getElementById(describedBy)?.textContent).toBe('사유를 선택해 주세요.');
      expect(document.activeElement).toBe(radios()[0]);
      await choose('LEGAL_REQUEST');
      expect(host.textContent).not.toContain('사유를 선택해 주세요.');
    });

    it('열면 첫 사유로, 취소 · Escape 면 연 버튼으로 초점을 옮기고 고른 사유를 버린다', async () => {
      await render();
      await click(PLACE);
      expect(document.activeElement).toBe(radios()[0]);
      await choose('LEGAL_REQUEST');
      await click('취소');
      expect(form()).toBeNull();
      expect(document.activeElement).toBe(button(PLACE));

      await click(PLACE);
      expect(radios().some(({ checked }) => checked)).toBe(false);
      await act(async () =>
        radios()[0]!.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true })),
      );
      expect(form()).toBeNull();
      expect(document.activeElement).toBe(button(PLACE));
      expect(writes()).toHaveLength(0);
    });

    it.each([201, 200])('걸기 %i: 사유만 보내고 응답으로 상태를 바꾼다', async (status) => {
      write = () => ok(held, status);
      await render();
      await place();
      expect(writes()).toHaveLength(1);
      const [url, init] = writes()[0]!;
      expect(url).toBe(PATH);
      expect(JSON.parse(String(init?.body))).toEqual({ reason: 'CUSTOMER_DISPUTE' });
      expect(new Headers(init?.headers).get(CONVERSATION_OPERATOR_HEADER)).toBe(OPERATOR);
      const notice = host.querySelector('[role="status"]');
      expect(notice?.textContent).toBe('보류가 걸려 있습니다.');
      expect(document.activeElement).toBe(notice);
      expect(form()).toBeNull();
      expect(button(RELEASE)).toBeDefined();
      expect(history()).toHaveLength(2);
      expect(reads()).toHaveLength(1);
    });

    it('풀기: 보이는 보류의 아이디로 보내고 풀린 이력을 보인다', async () => {
      read = () => ok(held);
      write = () => ok(freed);
      await render();
      await click(RELEASE);
      expect(radios().map(({ value }) => value)).toEqual(['REASON_ENDED', 'PLACED_BY_MISTAKE']);
      expect(host.textContent).toContain('풀면 다음 정리부터 본문이 지워질 수 있습니다.');
      await choose('REASON_ENDED');
      await submit();
      const [url, init] = writes()[0]!;
      expect(url).toBe(`${PATH}/92/release`);
      expect(JSON.parse(String(init?.body))).toEqual({ reason: 'REASON_ENDED' });
      expect(new Headers(init?.headers).get(CONVERSATION_OPERATOR_HEADER)).toBe(OPERATOR);
      expect(host.querySelector('[role="status"]')?.textContent).toBe('보류가 풀려 있습니다.');
      expect(host.textContent).toContain(NONE);
      expect(history()[0]).toContain('풀기 · 보류 사유 종료 · 나');
    });

    it('이미 풀린 보류를 풀었는데 다른 보류가 걸려 있으면 함께 알린다', async () => {
      const next = { ...active, holdId: '95', placedByMemberId: '200' };
      read = () => ok(held);
      write = () => ok({ ...held, activeHold: next, holds: [next, ended] });
      await render();
      await release();
      expect(host.querySelector('[role="status"]')?.textContent).toBe(
        '요청한 보류는 풀려 있습니다. 지금은 다른 보류가 걸려 있습니다.',
      );
      expect(button(RELEASE)).toBeDefined();
    });

    it('연달아 제출해도 한 번만 보낸다', async () => {
      const late = deferred();
      write = () => late.promise;
      await render();
      await click(PLACE);
      await choose('CUSTOMER_DISPUTE');
      await act(async () => {
        form()!.requestSubmit();
        form()!.requestSubmit();
      });
      expect(writes()).toHaveLength(1);
      expect(blocked('처리 중…')).toBe('true');
      // 보내는 동안 고른 사유를 바꿀 수 없다
      await choose('PAYMENT_DISPUTE');
      expect(host.querySelector<HTMLInputElement>('input:checked')?.value).toBe('CUSTOMER_DISPUTE');
      await act(async () => late.resolve(ok(held, 201)));
      expect(writes()).toHaveLength(1);
    });
  });

  describe('초점 · 안내', () => {
    it.each([
      ['성공', () => ok(held, 201), '[role="status"]:not(:empty)', '보류가 걸려 있습니다.'],
      ['실패', () => failure(409, 'SUPPORT_012'), '[role="alert"]', '다른 처리와 겹쳐'],
      ['사유 오류', () => failure(400, 'SUPPORT_135'), '[role="alert"]', '사유를 다시 선택'],
    ])(
      '보내는 동안 영역 밖으로 옮긴 초점은 %s 응답 뒤에도 그대로 둔다',
      async (_, respond, selector, text) => {
        const outside = document.createElement('textarea');
        document.body.append(outside);
        try {
          const late = deferred();
          write = () => late.promise;
          await render();
          await place();
          outside.focus();
          await act(async () => late.resolve(respond()));
          expect(host.querySelector(selector)?.textContent).toContain(text);
          expect(document.activeElement).toBe(outside);
        } finally {
          outside.remove();
        }
      },
    );

    it('새로고침한 결과를 알리고 폼을 열면 거둔다', async () => {
      await render();
      const region = () => host.querySelector('[role="status"]')?.textContent;
      expect(region()).toBe('');
      read = () => ok(held);
      await click(REFRESH);
      expect(region()).toBe('최신 보류 상태를 불러왔습니다: 보류 중(고객 분쟁).');
      await click(RELEASE);
      expect(region()).toBe('');
    });
  });

  describe('쓰기 실패', () => {
    it.each([
      [
        '걸기 409 SUPPORT_032',
        PLACE,
        none,
        held,
        409,
        'SUPPORT_032',
        '이미 다른 사유로 보류되어 있습니다.',
      ],
      [
        '풀기 409 SUPPORT_032',
        RELEASE,
        held,
        freed,
        409,
        'SUPPORT_032',
        '이미 다른 사유로 풀린 보류입니다.',
      ],
      [
        '풀기 404 SUPPORT_033',
        RELEASE,
        held,
        freed,
        404,
        'SUPPORT_033',
        '이 상담의 보류가 아닙니다.',
      ],
    ] as const)(
      '%s: 폼을 닫고 다시 읽는다',
      async (_, label, before, after, status, code, text) => {
        read = () => ok(before);
        write = () => failure(status, code);
        await render();
        read = () => ok(after);
        await (label === PLACE ? place() : release());
        expect(alert()).toContain(text);
        expect(document.activeElement).toBe(host.querySelector('[role="alert"]'));
        expect(form()).toBeNull();
        expect(writes()).toHaveLength(1);
        expect(reads()).toHaveLength(2);
        expect(button(label === PLACE ? RELEASE : PLACE)).toBeDefined();
      },
    );

    it('409 SUPPORT_012 는 폼과 고른 사유를 두고, 다시 누르면 다시 보낸다', async () => {
      write = () => failure(409, 'SUPPORT_012');
      await render();
      await place();
      expect(alert()).toBe('다른 처리와 겹쳐 저장하지 못했습니다. 잠시 후 다시 시도해 주세요.');
      expect(radios().find(({ checked }) => checked)?.value).toBe('CUSTOMER_DISPUTE');
      expect(reads()).toHaveLength(1);
      write = () => ok(held, 201);
      await submit();
      expect(writes()).toHaveLength(2);
      expect(host.textContent).toContain('보류 중 —');
      expect(alert()).toBeUndefined();
    });

    it('404 SUPPORT_010 은 상담 없음으로 넘긴다', async () => {
      write = () => failure(404, 'SUPPORT_010');
      await render();
      await place();
      expect(onReadMissing).toHaveBeenCalledOnce();
    });

    it('400 사유 오류는 칸에, 그 밖의 400 은 서버 문구로 보이고 폼을 둔다', async () => {
      write = () => failure(400, 'SUPPORT_135');
      await render();
      await place();
      expect(host.querySelector('fieldset')?.textContent).toContain('사유를 다시 선택해 주세요.');
      expect(document.activeElement).toBe(radios()[0]);
      write = () => failure(400, 'SUPPORT_116');
      await submit();
      expect(alert()).toBe('서버 문구');
      expect(form()).not.toBeNull();
    });

    it('403 이면 폼을 닫고 화면에 쓰기 권한 없음을 알린다', async () => {
      write = () => failure(403, 'SECURITY_005');
      await render();
      await place();
      expect(onWriteForbidden).toHaveBeenCalledOnce();
      expect(alert()).toBe(FORBIDDEN_INLINE);
      expect(form()).toBeNull();
      await render({ canWrite: false });
      expect(button(PLACE)).toBeUndefined();
      expect(host.textContent).toContain(NO_PERMISSION);
      expect(alert()).toBe(FORBIDDEN_INLINE);
    });

    it('401 계정 전환은 상세로 넘기고, 세션 만료는 폼을 둔 채 안내한다', async () => {
      write = () => failure(401, 'SECURITY_001');
      await render();
      await place('LEGAL_REQUEST');
      expect(alert()).toBe(SESSION_EXPIRED_ON_SAVE);
      expect(radios().find(({ checked }) => checked)?.value).toBe('LEGAL_REQUEST');
      expect(onReadDenied).not.toHaveBeenCalled();
      write = () => failure(401, CONVERSATION_SESSION_CHANGED);
      await submit();
      expect(onReadDenied).toHaveBeenCalledExactlyOnceWith('unauthorized', true);
    });

    it('429 는 Retry-After 동안 전송을 막고 스스로 다시 보내지 않는다', async () => {
      vi.useFakeTimers();
      write = () => failure(429, 'GATEWAY_006', '5');
      await render();
      await place();
      expect(alert()).toBe('요청이 많습니다. 잠시 후 다시 시도해 주세요.');
      const send = () => form()!.querySelector<HTMLButtonElement>('button[type="submit"]')!;
      expect(send().disabled).toBe(true);
      await act(async () => form()!.requestSubmit());
      await act(async () => vi.advanceTimersByTimeAsync(4_999));
      expect(send().disabled).toBe(true);
      // 폼을 다시 열어도 막힌 이유가 남는다
      await click('취소');
      await click(PLACE);
      expect(send().disabled).toBe(true);
      expect(alert()).toBe('요청이 많습니다. 잠시 후 다시 시도해 주세요.');
      await act(async () => vi.advanceTimersByTimeAsync(1));
      expect(send().disabled).toBe(false);
      expect(writes()).toHaveLength(1);
    });

    it.each([
      ['500', () => failure(500, 'COMMON_000')],
      ['연결 끊김', () => Promise.reject(new TypeError('Failed to fetch'))],
      ['다른 상담의 응답', () => ok({ ...held, conversationId: '99' }, 201)],
      ['보류가 걸리지 않은 응답', () => ok(none, 201)],
    ] as const)('%s: 결과를 모른다고 알리고 다시 보내지 않고 다시 읽는다', async (_, reply) => {
      write = reply;
      await render();
      read = () => ok(held);
      await place();
      expect(writes()).toHaveLength(1);
      expect(reads()).toHaveLength(2);
      expect(alert()).toBe(HOLD_RESULT_UNKNOWN);
      expect(document.activeElement).toBe(host.querySelector('[role="alert"]'));
      expect(host.textContent).toContain('보류 중 —');
    });

    it('결과를 모르고 다시 읽기도 실패하면 두 안내를 함께 두고 버튼을 막는다', async () => {
      await render();
      read = () => failure(500, 'COMMON_000');
      await place();
      const alerts = () =>
        [...host.querySelectorAll('[role="alert"]')].map((node) => node.textContent);
      expect(alerts()).toEqual([HOLD_RESULT_UNKNOWN, READ_FAILED]);
      expect(button(PLACE)).toBeUndefined();
      read = () => ok(held);
      await click(RETRY);
      expect(alerts()).toEqual([HOLD_RESULT_UNKNOWN]);
      await click(REFRESH);
      expect(alerts()).toEqual([]);
    });
  });
});
