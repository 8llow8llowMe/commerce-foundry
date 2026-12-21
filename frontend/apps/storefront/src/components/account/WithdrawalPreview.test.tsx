// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { LocaleProvider } from '@/components/i18n/LocaleProvider';
import { en } from '@/lib/i18n/dictionaries/en';
import { ko } from '@/lib/i18n/dictionaries/ko';
import { WithdrawalPreview } from './WithdrawalPreview';

const RAW_MESSAGE = '서버의 내부 오류 문구';
const RAW_NAME = '서버 사유 이름';
const RAW_DESCRIPTION = '서버 사유 설명';
const ELIGIBLE = { withdrawable: true, blockers: [], socialProviders: ['naver'] };
const PATH = '/api/v1/members/me/withdrawal';

function envelope(dataBody: unknown, status = 200, resultCode: string | null = null) {
  return Response.json(
    { dataHeader: { success: status === 200, resultCode, resultMessage: RAW_MESSAGE }, dataBody },
    { status },
  );
}

function blocker(code: string, count: unknown) {
  return { reason: { code, name: RAW_NAME, description: RAW_DESCRIPTION }, count };
}

describe.each([
  { locale: 'ko', prefix: '', dict: ko },
  { locale: 'en', prefix: '/en', dict: en },
] as const)('회원 탈퇴 미리보기 ($locale)', ({ locale, prefix, dict }) => {
  const t = dict.account.withdrawal;
  const fetchMock = vi.fn<typeof fetch>();
  let container: HTMLDivElement;
  let root: Root;

  const button = () => container.querySelector<HTMLButtonElement>('button')!;
  const statusText = () => container.querySelector('[role="status"]')?.textContent;
  const alertText = () => container.querySelector('[role="alert"]')?.textContent;
  const click = async () => act(async () => button().click());

  beforeEach(async () => {
    fetchMock.mockReset();
    vi.stubGlobal('fetch', fetchMock);
    vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
    container = document.createElement('div');
    document.body.append(container);
    root = createRoot(container);
    await act(async () => {
      root.render(
        <LocaleProvider locale={locale} prefix={prefix} dict={dict}>
          <WithdrawalPreview />
        </LocaleProvider>,
      );
    });
  });

  afterEach(() => {
    act(() => root.unmount());
    container.remove();
    vi.unstubAllGlobals();
  });

  it('버튼을 누른 때만 같은 origin에서 조회하고 포커스를 유지한다', async () => {
    let complete!: (response: Response) => void;
    fetchMock.mockReturnValueOnce(new Promise((resolve) => (complete = resolve)));
    const section = container.querySelector('section');
    expect(section?.getAttribute('aria-labelledby')).toBe(section?.querySelector('h2')?.id);
    expect(section?.querySelector('h2')?.textContent).toBe(t.title);
    expect(button().textContent).toBe(t.check);
    expect(button().type).toBe('button');
    expect(fetchMock).not.toHaveBeenCalled();

    button().focus();
    await click();
    expect(statusText()).toBe(t.loading);
    expect(button().getAttribute('aria-disabled')).toBe('true');
    expect(document.activeElement).toBe(button());
    await click();
    expect(fetchMock).toHaveBeenCalledOnce();
    const [path, init] = fetchMock.mock.calls[0]!;
    expect(path).toBe(PATH);
    expect(init).toMatchObject({ method: 'GET', cache: 'no-store', credentials: 'same-origin' });
    expect(init?.body).toBeUndefined();
    expect(new Headers(init?.headers).get('Accept-Language')).toBe(locale);

    await act(async () => complete(envelope(ELIGIBLE)));
    expect(statusText()).toBe(t.eligible);
    expect(button().getAttribute('aria-disabled')).toBe('false');
    expect(document.activeElement).toBe(button());
    expect(container.textContent).not.toContain('naver');
    expect(container.querySelectorAll('button')).toHaveLength(1);
  });

  it('알려진 네 사유의 문구와 서로 다른 건수를 각각 표시한다', async () => {
    const counts = [1, 1200, 7, 3];
    const blockers = Object.keys(t.blockers).map((code, index) => blocker(code, counts[index]));
    fetchMock.mockResolvedValueOnce(envelope({ withdrawable: false, blockers }));

    await click();

    expect(statusText()).toContain(t.blocked);
    expect(statusText()).not.toContain(t.eligible);
    expect(container.querySelectorAll('li')).toHaveLength(4);
    for (const [index, item] of container.querySelectorAll('li').entries()) {
      const reason = Object.values(t.blockers)[index]!;
      const label = t.blockerCount
        .replace('{reason}', reason.name)
        .replace('{count}', counts[index]!.toLocaleString(locale));
      expect(Array.from(item.querySelectorAll('p'), (p) => p.textContent)).toEqual([
        label,
        reason.description,
      ]);
    }
    expect(container.textContent).not.toContain(RAW_NAME);
    expect(container.textContent).not.toContain(RAW_DESCRIPTION);
    expect(container.querySelectorAll('button')).toHaveLength(1);
  });

  it('AUTH_065를 공통 안내로 표시하고 다시 누르면 조회한다', async () => {
    fetchMock
      .mockResolvedValueOnce(envelope(null, 503, 'AUTH_065'))
      .mockResolvedValueOnce(envelope(ELIGIBLE));
    await click();
    expect(alertText()).toBe(t.unavailable);
    expect(button().textContent).toBe(t.retry);
    expect(container.textContent).not.toContain(RAW_MESSAGE);
    expect(container.textContent).not.toContain(t.eligible);

    await click();
    expect(fetchMock).toHaveBeenCalledTimes(2);
    expect(statusText()).toBe(t.eligible);
    expect(alertText()).toBeUndefined();
  });

  it.each([
    { focus: '버튼 유지', movedFocus: false },
    { focus: '다른 곳으로 이동', movedFocus: true },
  ])(
    '최종 401에서 해당 언어의 복귀 링크를 보인다 (요청 중 포커스 $focus)',
    async ({ movedFocus }) => {
      let complete!: (response: Response) => void;
      fetchMock.mockResolvedValueOnce(envelope(ELIGIBLE)).mockReturnValueOnce(
        new Promise((resolve) => {
          complete = resolve;
        }),
      );
      await click();
      expect(statusText()).toBe(t.eligible);

      button().focus();
      await click();
      if (movedFocus) {
        container.tabIndex = -1;
        container.focus();
      }
      await act(async () => complete(envelope(null, 401, 'SECURITY_001')));

      expect(alertText()).toBe(dict.account.signInRequired);
      expect(container.querySelector('a')?.textContent).toBe(dict.account.login);
      expect(container.querySelector('a')?.getAttribute('href')).toBe(
        `${prefix}/login?next=%2Fmypage%2Fprofile`,
      );
      expect(container.querySelector('button')).toBeNull();
      expect(container.textContent).not.toContain(t.eligible);
      expect(container.textContent).not.toContain(RAW_MESSAGE);
      expect(document.activeElement).toBe(movedFocus ? container : container.querySelector('h2'));
    },
  );

  it.each([
    ['권한 거절', () => envelope(null, 403, 'SECURITY_005')],
    ['회원 없음', () => envelope(null, 404, 'AUTH_003')],
    ['봉투 오류', () => new Response('invalid')],
    ['누락된 목록', () => envelope({ withdrawable: true })],
    ['잘못된 결과 타입', () => envelope({ withdrawable: 'true', blockers: [] })],
    ['빈 차단 목록', () => envelope({ withdrawable: false, blockers: [] })],
    [
      '가능 판정과 사유가 충돌',
      () => envelope({ withdrawable: true, blockers: [blocker('ORDER_IN_PROGRESS', 1)] }),
    ],
    ['새 사유', () => envelope({ withdrawable: false, blockers: [blocker('FUTURE_REASON', 1)] })],
    [
      '양수가 아닌 건수',
      () => envelope({ withdrawable: false, blockers: [blocker('ORDER_IN_PROGRESS', 0)] }),
    ],
    [
      '정수가 아닌 건수',
      () => envelope({ withdrawable: false, blockers: [blocker('ORDER_IN_PROGRESS', 0.5)] }),
    ],
    [
      '문자열 건수',
      () => envelope({ withdrawable: false, blockers: [blocker('ORDER_IN_PROGRESS', '1')] }),
    ],
    [
      '중복 사유',
      () =>
        envelope({
          withdrawable: false,
          blockers: [blocker('ORDER_IN_PROGRESS', 1), blocker('ORDER_IN_PROGRESS', 2)],
        }),
    ],
  ] as const)('%s는 판정 없이 같은 안내를 보인다', async (_case, response) => {
    fetchMock.mockResolvedValueOnce(response());
    await click();
    expect(alertText()).toBe(t.unavailable);
    expect(button().textContent).toBe(t.retry);
    expect(statusText()).toBe('');
    expect(container.textContent).not.toContain(RAW_MESSAGE);
    expect(container.textContent).not.toContain('FUTURE_REASON');
  });

  it('연결 실패는 판정 없이 같은 안내를 보인다', async () => {
    fetchMock.mockRejectedValueOnce(new Error(RAW_MESSAGE));
    await click();
    expect(alertText()).toBe(t.unavailable);
    expect(statusText()).toBe('');
    expect(container.textContent).not.toContain(RAW_MESSAGE);
  });
});
