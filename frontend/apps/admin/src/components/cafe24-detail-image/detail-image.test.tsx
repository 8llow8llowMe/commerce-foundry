// @vitest-environment jsdom

import { act, StrictMode, type ComponentProps, type ReactNode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { JobDetailView } from '@/components/job/JobDetailView';
import { JobList } from '@/components/job/JobList';
import {
  APPLY_JOBS_HREF,
  APPLY_PATH,
  APPLY_TYPE,
  applyJobPath,
  DETAIL_IMAGE_OPERATOR_HEADER,
  DETAIL_IMAGE_SESSION_CHANGED,
  DETAIL_IMAGES_HREF,
  imageViewsPath,
  TRANSFER_JOBS_HREF,
  TRANSFER_PATH,
  TRANSFER_RESULT_FILE,
  TRANSFER_TYPE,
  transferJobPath,
} from '@/lib/cafe24-detail-image/contract';
import { preflightAccess } from '@/lib/cafe24-preflight/contract';
import { DEFAULT_QUERY } from '@/lib/job/query';
import { trackedJobs, TRACKED_JOBS_KEY } from '@/lib/job/tracked-jobs';
import { jobItem } from '@/lib/job/test-fixtures';
import { TransferRegistration } from './TransferRegistration';
import { TransferReview } from './TransferReview';

vi.mock('next/link', () => ({ default: (props: ComponentProps<'a'>) => <a {...props} /> }));
vi.mock('next/navigation', () => ({ useRouter: () => ({ replace: vi.fn() }) }));

const JOB = '4611686018427387905';
const APPLY_JOB = '4611686018427387906';
const OPERATOR = '4611686018427387930';
const VIEWS_PATH = imageViewsPath(JOB);
const SECRET = 'synthetic-signature';
const UNRESOLVED_KEY = `cf.admin.cafe24-detail-image-apply.unresolved.${OPERATOR}.${JOB}`;
const RATE_LIMITED = { 'Retry-After': '5' };

const sha = (n: number) => String(n).padStart(64, '0');
const imageHref = (n: number, issue: number) =>
  `https://staging.example.test/${n}?sig=${SECRET}-${issue}`;

function reply(dataBody: unknown, status = 200, code: string | null = null, headers?: HeadersInit) {
  return Response.json(
    {
      dataHeader: { success: status < 400, resultCode: code, resultMessage: `서버 문구 ${code}` },
      dataBody,
    },
    { status, headers },
  );
}

const views = (issue: number, images = [1, 2, 3], ttlMs = 60_000) =>
  reply({
    transferJobId: JOB,
    expiresAt: new Date(Date.now() + ttlMs).toISOString(),
    images: images.map((n) => ({
      sourceSha256: sha(n),
      contentType: 'image/jpeg',
      url: imageHref(n, issue),
    })),
  });

const product = (patch: object = {}) => reply({ jobId: JOB, productId: '7301', ...patch });

describe('카페24 상세 이미지', () => {
  const fetchMock = vi.fn<typeof fetch>();
  /** 취득 작업 조회. 반영 요청마다 앞서 읽으므로 다른 요청의 응답 순서와 섞이지 않게 따로 둔다 */
  const productMock = vi.fn<typeof fetch>();
  let host: HTMLElement;
  let root: Root;

  beforeEach(() => {
    sessionStorage.clear();
    localStorage.clear();
    fetchMock.mockReset();
    productMock.mockReset().mockImplementation(async () => product());
    vi.stubGlobal('fetch', ((url, init) =>
      (url === transferJobPath(JOB) ? productMock : fetchMock)(url, init)) as typeof fetch);
    vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
    host = document.createElement('div');
    document.body.append(host);
    root = createRoot(host);
  });
  afterEach(async () => {
    await act(async () => root.unmount());
    for (const id of [JOB, APPLY_JOB]) trackedJobs.untrack(id);
    host.remove();
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
    vi.useRealTimers();
  });

  const render = (content: ReactNode) => act(async () => root.render(content));
  const remount = async (content: ReactNode) => {
    await act(async () => root.unmount());
    root = createRoot(host);
    await render(content);
  };
  const review = (canApply = true) => (
    <TransferReview jobId={JOB} operatorId={OPERATOR} canApply={canApply} />
  );
  const button = (text: string) =>
    [...host.querySelectorAll('button')].find((each) => each.textContent!.includes(text));
  const click = (text: string) => act(async () => button(text)!.click());
  const doubleClick = (text: string) =>
    act(async () => {
      const target = button(text)!;
      target.click();
      target.click();
    });
  /** 포커스가 옮겨 간 요소의 글자. 옮기지 않았으면(body) 빈 글자다 */
  const focusedText = () =>
    document.activeElement === document.body ? '' : document.activeElement!.textContent;
  const images = () => [...host.querySelectorAll('img')];
  const boxes = () => [...host.querySelectorAll<HTMLInputElement>('input[type="checkbox"]')];
  const fire = (image: HTMLImageElement, type: 'load' | 'error', naturalWidth = 100) =>
    act(async () => {
      Object.defineProperty(image, 'naturalWidth', { value: naturalWidth, configurable: true });
      image.dispatchEvent(new Event(type));
    });
  const posts = (path: string) => fetchMock.mock.calls.filter(([url]) => url === path);
  const keys = (path: string) =>
    posts(path).map(([, init]) => new Headers(init?.headers).get('Idempotency-Key'));
  const bodies = () => posts(APPLY_PATH).map(([, init]) => JSON.parse(String(init?.body)));
  const applyBody = (...numbers: number[]) => ({
    transferJobId: JOB,
    sourceSha256s: numbers.map(sha),
    privacyReviewed: true,
  });
  /** n번 이미지의 체크를 바꾼다 */
  const toggle = (n: number) => act(async () => boxes()[n - 1]!.click());
  const openList = () =>
    act(async () => {
      const link = host.querySelector<HTMLAnchorElement>('a[target="_blank"]')!;
      link.addEventListener('click', (event) => event.preventDefault());
      link.click();
    });

  /** 세 장을 모두 불러오고 모두 고른다 */
  async function reviewAll(content = review()) {
    fetchMock.mockResolvedValueOnce(views(1));
    await render(content);
    await click('저장된 이미지 보기');
    for (const image of images()) await fire(image, 'load');
    for (const box of boxes()) await act(async () => box.click());
  }
  async function requestApply() {
    await click('반영 요청');
    await click('반영하기');
  }

  describe('확인 주소', () => {
    it('화면을 여는 것만으로는 발급하지 않는다', async () => {
      await render(<StrictMode>{review()}</StrictMode>);
      await act(async () => {
        window.dispatchEvent(new Event('focus'));
        window.dispatchEvent(new Event('pageshow'));
        document.dispatchEvent(new Event('visibilitychange'));
      });
      expect(fetchMock).not.toHaveBeenCalled();
      expect(images()).toHaveLength(0);
    });

    it('두 번 눌러도 한 번 발급하고 화면 계정을 싣는다', async () => {
      fetchMock.mockResolvedValue(views(1));
      await render(review());
      await doubleClick('저장된 이미지 보기');
      expect(posts(VIEWS_PATH)).toHaveLength(1);
      const [, init] = posts(VIEWS_PATH)[0]!;
      expect(init?.method).toBe('POST');
      expect(init?.body).toBeUndefined();
      expect(new Headers(init?.headers).get(DETAIL_IMAGE_OPERATOR_HEADER)).toBe(OPERATOR);
    });

    it('주소는 img src 에만 있고 글자 · 링크 · 저장소 · 콘솔에 없다', async () => {
      const logs = (['log', 'info', 'warn', 'error', 'debug'] as const).map((level) =>
        vi.spyOn(console, level).mockImplementation(() => {}),
      );
      await reviewAll();
      expect(images()).toHaveLength(3);
      for (const [index, image] of images().entries()) {
        expect(image.getAttribute('src')).toBe(imageHref(index + 1, 1));
        expect(image.getAttribute('referrerpolicy')).toBe('no-referrer');
        expect(image.hasAttribute('crossorigin')).toBe(false);
        expect(image.hasAttribute('loading')).toBe(false);
        expect(image.hasAttribute('title')).toBe(false);
        expect(image.getAttribute('draggable')).toBe('false');
        image.removeAttribute('src');
      }
      expect(host.innerHTML).not.toContain(SECRET);
      expect(host.innerHTML).not.toContain('staging.example.test');
      expect(window.location.href).not.toContain(SECRET);
      expect(JSON.stringify({ ...sessionStorage, ...localStorage })).not.toContain(SECRET);
      for (const log of logs) expect(log).not.toHaveBeenCalled();
    });

    it('계약과 다른 응답은 한 장도 그리지 않고 다시 누를 수 있다', async () => {
      fetchMock.mockResolvedValueOnce(views(1, [1, 1])).mockResolvedValueOnce(views(2));
      await render(review());
      await click('저장된 이미지 보기');
      expect(images()).toHaveLength(0);
      expect(host.querySelector('[role="alert"]')?.textContent).toContain(
        '주소를 받지 못했습니다.',
      );
      expect(host.innerHTML).not.toContain(SECRET);
      await click('저장된 이미지 보기');
      expect(images()).toHaveLength(3);
      expect(host.querySelector('[role="alert"]')).toBeNull();
    });

    it('429 면 기다린 뒤에만 다시 누를 수 있다', async () => {
      vi.useFakeTimers();
      fetchMock.mockResolvedValueOnce(reply(null, 429, 'GATEWAY_006', RATE_LIMITED));
      await render(review());
      await click('저장된 이미지 보기');
      expect(button('저장된 이미지 보기')?.disabled).toBe(true);
      await act(async () => vi.advanceTimersByTimeAsync(4_999));
      expect(button('저장된 이미지 보기')?.disabled).toBe(true);
      await act(async () => vi.advanceTimersByTimeAsync(1));
      expect(button('저장된 이미지 보기')?.disabled).toBe(false);
      expect(posts(VIEWS_PATH)).toHaveLength(1);
    });

    it('화면을 떠나면 발급 요청을 끊는다', async () => {
      fetchMock.mockReturnValueOnce(new Promise(() => {}));
      await render(review());
      await click('저장된 이미지 보기');
      const signal = posts(VIEWS_PATH)[0]![1]?.signal;
      expect(signal?.aborted).toBe(false);
      await render(null);
      expect(signal?.aborted).toBe(true);
    });

    it('이미지를 닫은 뒤 늦게 온 발급 응답은 버린다', async () => {
      await reviewAll();
      const answers: ((response: Response) => void)[] = [];
      fetchMock.mockImplementation(() => new Promise((done) => answers.push(done)));
      await requestApply();
      await fire(images()[2]!, 'error');
      await click('다시 발급');
      await act(async () => answers[0]!(reply(null, 410, 'MIGRATION_030')));
      expect(images()).toHaveLength(0);
      await act(async () => answers[1]!(views(2)));
      expect(images()).toHaveLength(0);
      expect(host.querySelector('[role="alert"]')?.textContent).toContain(
        '보관 기간이 지났습니다.',
      );
    });
  });

  describe('이미지 확인', () => {
    it('불러오기 전에는 확인할 수 없고, 불러온 뒤 실패하면 확인이 풀린다', async () => {
      fetchMock.mockResolvedValueOnce(views(1));
      await render(review());
      await click('저장된 이미지 보기');
      expect(boxes().every((box) => box.disabled)).toBe(true);
      const [first] = images();
      await fire(first!, 'load');
      expect(boxes().map((box) => box.disabled)).toEqual([false, true, true]);
      await act(async () => boxes()[0]!.click());
      expect(boxes()[0]!.checked).toBe(true);

      await fire(first!, 'error');
      expect(boxes()[0]).toMatchObject({ checked: false, disabled: true });
      expect(images()).toHaveLength(2);
      expect(host.innerHTML).not.toContain(imageHref(1, 1));
      expect(host.textContent).toContain('이유는 화면에서 알 수 없습니다.');
    });

    it('실패한 이미지만 다시 발급하고 불러온 이미지와 확인은 그대로 둔다', async () => {
      fetchMock.mockResolvedValueOnce(views(1)).mockResolvedValueOnce(views(2));
      await render(review());
      await click('저장된 이미지 보기');
      const [first, second, third] = images();
      expect(button('다시 발급')).toBeUndefined();
      await fire(first!, 'load');
      await act(async () => boxes()[0]!.click());
      await fire(second!, 'error');
      await click('못 불러온 이미지 1장 다시 발급');

      const next = images();
      expect(next[0]).toBe(first);
      expect(next[2]).toBe(third);
      expect(next.map((image) => image.getAttribute('src'))).toEqual([
        imageHref(1, 1),
        imageHref(2, 2),
        imageHref(3, 1),
      ]);
      expect(boxes()[0]!.checked).toBe(true);
      await fire(next[1]!, 'load');
      expect(boxes()[1]!.disabled).toBe(false);
    });

    it('마감 뒤 다시 발급하면 이전 주소의 늦은 load 를 새 이미지로 세지 않는다', async () => {
      vi.useFakeTimers();
      fetchMock.mockResolvedValueOnce(views(1, [1]));
      await render(review());
      await click('저장된 이미지 보기');
      const [stale] = images();
      await act(async () => vi.advanceTimersByTimeAsync(60_000));
      fetchMock.mockResolvedValueOnce(views(2, [1]));
      await click('못 불러온 이미지 1장 다시 발급');
      await fire(stale!, 'load');
      expect(boxes()[0]!.disabled).toBe(true);
      await fire(images()[0]!, 'load');
      expect(boxes()[0]!.disabled).toBe(false);
    });

    it('마감 전에 다시 발급해도 먼저 불러오던 이미지의 마감은 밀리지 않는다', async () => {
      vi.useFakeTimers();
      fetchMock.mockResolvedValueOnce(views(1));
      await render(review());
      await click('저장된 이미지 보기');
      await fire(images()[0]!, 'error');
      await act(async () => vi.advanceTimersByTimeAsync(40_000));
      fetchMock.mockResolvedValueOnce(views(2));
      await click('못 불러온 이미지 1장 다시 발급');
      await act(async () => vi.advanceTimersByTimeAsync(19_999));
      expect(button('다시 발급')).toBeUndefined();
      await act(async () => vi.advanceTimersByTimeAsync(1));
      expect(button('못 불러온 이미지 2장 다시 발급')).toBeDefined();
      await act(async () => vi.advanceTimersByTimeAsync(40_000));
      expect(button('못 불러온 이미지 3장 다시 발급')).toBeDefined();
    });

    it('다시 발급한 목록이 처음과 다르면 확인을 모두 지운다', async () => {
      await reviewAll();
      await fire(images()[2]!, 'error');
      fetchMock.mockResolvedValueOnce(views(2, [1, 3, 2]));
      await click('다시 발급');
      expect(images().map((image) => image.getAttribute('src'))).toEqual(
        [1, 3, 2].map((n) => imageHref(n, 2)),
      );
      expect(boxes().some((box) => box.checked || !box.disabled)).toBe(false);
    });

    it('60초 뒤 불러온 이미지는 남고 못 불러온 것만 다시 발급 대상이다', async () => {
      vi.useFakeTimers();
      fetchMock.mockResolvedValueOnce(views(1));
      await render(review());
      await click('저장된 이미지 보기');
      const before = images();
      // 이미지가 불러와져도 마감은 밀리지 않는다
      await act(async () => vi.advanceTimersByTimeAsync(40_000));
      await fire(before[0]!, 'load');
      await act(async () => vi.advanceTimersByTimeAsync(19_999));
      await fire(before[1]!, 'load');
      expect(button('다시 발급')).toBeUndefined();
      await act(async () => vi.advanceTimersByTimeAsync(1));
      expect(button('못 불러온 이미지 1장 다시 발급')?.disabled).toBe(false);
      expect(images()).toEqual(before);

      // 진행 중이던 이미지는 마감 뒤에도 끝까지 불러올 수 있다
      await fire(before[2]!, 'load');
      expect(button('다시 발급')).toBeUndefined();
      await act(async () => vi.advanceTimersByTimeAsync(600_000));
      expect(images()).toEqual(before);
      expect(posts(VIEWS_PATH)).toHaveLength(1);
    });

    it.each(['visibilitychange', 'pageshow'])(
      '멈춰 있던 화면은 %s 만으로 마감을 다시 판정한다',
      async (event) => {
        vi.useFakeTimers({ toFake: ['Date'] });
        fetchMock.mockResolvedValueOnce(views(1));
        await render(review());
        await click('저장된 이미지 보기');
        vi.setSystemTime(Date.now() + 60_000);
        const target = event === 'pageshow' ? window : document;
        await act(async () => target.dispatchEvent(new Event(event)));
        expect(button('못 불러온 이미지 3장 다시 발급')).toBeDefined();
        expect(images()).toHaveLength(3);
        expect(posts(VIEWS_PATH)).toHaveLength(1);
      },
    );

    it('PC 시계로 이미 지난 만료 시각이어도 이미지를 보여 준다', async () => {
      fetchMock.mockResolvedValueOnce(views(1, [1], -120_000));
      await render(review());
      await click('저장된 이미지 보기');
      await fire(images()[0]!, 'load');
      expect(boxes()[0]!.disabled).toBe(false);
    });

    it.each([
      [410, 'MIGRATION_030', '보관 기간이 지났습니다.', true],
      [409, 'MIGRATION_017', '이관 기능이 꺼져 있습니다.', false],
      [403, 'SECURITY_005', '권한이 없어 처리하지 못했습니다.', false],
    ])('다시 발급이 HTTP %s %s 면 이미지와 확인을 지운다', async (status, code, text, link) => {
      await reviewAll();
      await fire(images()[2]!, 'error');
      fetchMock.mockResolvedValueOnce(reply(null, status, code));
      await click('다시 발급');
      expect(images()).toHaveLength(0);
      expect(boxes()).toHaveLength(0);
      expect(host.querySelectorAll('button')).toHaveLength(0);
      expect(host.querySelector('[role="alert"]')?.textContent).toContain(text);
      expect(host.querySelector(`a[href="${DETAIL_IMAGES_HREF}"]`) !== null).toBe(link);
      expect(host.textContent).not.toContain(code);
    });

    it.each([
      [503, 'MIGRATION_514', '주소를 만들지 못했습니다.'],
      [401, DETAIL_IMAGE_SESSION_CHANGED, '다시 로그인한 뒤'],
    ])('다시 발급이 HTTP %s 면 이미지와 확인을 남긴다', async (status, code, text) => {
      await reviewAll();
      await fire(images()[2]!, 'error');
      fetchMock.mockResolvedValueOnce(reply(null, status, code)).mockResolvedValueOnce(views(2));
      await click('다시 발급');
      expect(focusedText()).toContain(text);
      expect(images()).toHaveLength(2);
      expect(boxes().map((box) => box.checked)).toEqual([true, true, false]);
      await click('다시 발급');
      expect(images()).toHaveLength(3);
    });
  });

  describe('반영 요청', () => {
    it('한 장 이상 골라야 묻고, 불러오는 중이거나 실패한 이미지는 막지 않는다', async () => {
      fetchMock.mockResolvedValueOnce(views(1));
      await render(review());
      expect(button('반영 요청')).toBeUndefined();
      await click('저장된 이미지 보기');
      const [first, second] = images();
      await fire(first!, 'load');
      await fire(second!, 'error');
      expect(host.textContent).toContain('고른 이미지 0장 / 전체 3장');
      expect(host.textContent).toContain('반영할 이미지를 한 장 이상 골라 주세요.');
      expect(host.textContent).toContain('나머지 이미지는 골라서 반영할 수 있습니다.');
      expect(button('반영 요청')?.disabled).toBe(true);
      await toggle(1);
      expect(host.textContent).toContain('고른 이미지 1장 / 전체 3장');
      expect(button('반영 요청')?.disabled).toBe(false);

      fetchMock.mockResolvedValueOnce(reply({ jobId: APPLY_JOB }, 202));
      await requestApply();
      expect(bodies()).toEqual([applyBody(1)]);
    });

    it('고른 이미지만 화면 순서로 보내고, 해시를 저장소 · 글자 · 주소에 남기지 않는다', async () => {
      await reviewAll();
      for (const n of [1, 2, 3, 3, 1]) await toggle(n);
      await click('반영 요청');
      expect(focusedText()).toBe(
        '상품 7301 본문에 고른 이미지 2장(전체 3장)을 공개하고 반영합니다. 고른 이미지에 고객 개인정보가 없음을 확인했다는 뜻으로 요청합니다. 고르지 않은 1장은 이번 요청으로 공개하지 않고 본문도 그대로 둡니다. 앞선 요청에서 공개된 이미지는 계속 공개됩니다. 지금 본문에 남아 있는 이미지만 바뀝니다. 되돌릴 수 없습니다. 반영할까요?',
      );
      expect(posts(APPLY_PATH)).toHaveLength(0);
      fetchMock.mockRejectedValueOnce(new TypeError('synthetic'));
      await click('반영하기');
      expect(bodies()).toEqual([applyBody(1, 3)]);
      // 물을 때 한 번, 보내기 직전에 한 번 읽는다
      expect(productMock).toHaveBeenCalledTimes(2);
      expect(productMock.mock.invocationCallOrder[1]).toBeLessThan(
        fetchMock.mock.invocationCallOrder.at(-1)!,
      );
      expect({ ...sessionStorage }).toEqual({ [UNRESOLVED_KEY]: '1' });
      expect(localStorage.length).toBe(0);
      for (const text of [host.innerHTML, window.location.href]) {
        expect(text).not.toContain(sha(1));
      }
    });

    it('모두 고르면 남는 이미지를 말하지 않는다', async () => {
      await reviewAll();
      await click('반영 요청');
      expect(focusedText()).toContain('고른 이미지 3장(전체 3장)');
      expect(focusedText()).not.toContain('고르지 않은');
    });

    it('묻는 동안 고르지 않은 이미지가 바뀌거나 다시 발급돼도 확인 단계를 유지한다', async () => {
      fetchMock.mockResolvedValueOnce(views(1));
      await render(review());
      await click('저장된 이미지 보기');
      const [first, second, third] = images();
      await fire(first!, 'load');
      await toggle(1);
      await click('반영 요청');
      const question = document.activeElement;
      await fire(second!, 'load');
      await fire(third!, 'error');
      fetchMock.mockResolvedValueOnce(views(2));
      await click('다시 발급');
      await fire(images()[2]!, 'load');
      expect(button('반영하기')).toBeDefined();
      expect(question?.isConnected).toBe(true);
      expect(question?.textContent).toContain('고른 이미지 1장(전체 3장)');
    });

    it.each([
      ['고른 이미지가 깨지면', () => fire(images()[0]!, 'error')],
      ['하나를 더 고르면', () => toggle(3)],
      ['하나를 풀면', () => toggle(1)],
    ])('묻는 동안 %s 확인 단계를 닫고, 되돌려도 다시 열지 않는다', async (_, change) => {
      await reviewAll();
      await toggle(3);
      await click('반영 요청');
      expect(button('반영하기')).toBeDefined();
      await change();
      expect(button('반영하기')).toBeUndefined();
      expect(button('반영 요청')?.disabled).toBe(false);
      if (images().length === 3) {
        await change();
        expect(button('반영하기')).toBeUndefined();
      }
      expect(posts(APPLY_PATH)).toHaveLength(0);
    });

    it('상품을 두 번 눌러도 한 번 읽고, 읽는 동안 선택이 바뀌면 묻지 않는다', async () => {
      await reviewAll();
      let answer!: (response: Response) => void;
      productMock.mockReturnValueOnce(new Promise((done) => (answer = done)));
      const apply = button('반영 요청')!;
      apply.focus();
      await doubleClick('반영 요청');
      expect(productMock).toHaveBeenCalledOnce();
      expect(apply.textContent).toBe('상품 확인 중…');
      expect(apply.getAttribute('aria-disabled')).toBe('true');
      expect(document.activeElement).toBe(apply);
      await toggle(2);
      await act(async () => answer(product()));
      expect(button('반영하기')).toBeUndefined();
      expect(button('반영 요청')).toBe(apply);
      expect(document.activeElement).toBe(apply);
      expect(posts(APPLY_PATH)).toHaveLength(0);
    });

    it('화면을 떠나면 상품 읽기를 끊는다', async () => {
      await reviewAll();
      productMock.mockReturnValueOnce(new Promise(() => {}));
      await click('반영 요청');
      const signal = productMock.mock.lastCall![1]?.signal;
      expect(signal?.aborted).toBe(false);
      await render(null);
      expect(signal?.aborted).toBe(true);
    });

    const UNCONFIRMED = '상품을 확인하지 못해 반영 요청을 보내지 않았습니다.';
    it.each([
      ['이전 서버의 404', () => reply(null, 404, 'GATEWAY_001'), UNCONFIRMED],
      ['500', () => reply(null, 500), UNCONFIRMED],
      ['상품 없음', () => product({ productId: undefined }), UNCONFIRMED],
      ['다른 작업', () => product({ jobId: APPLY_JOB }), UNCONFIRMED],
      ['401', () => reply(null, 401, DETAIL_IMAGE_SESSION_CHANGED), '다시 로그인한 뒤'],
    ])('상품 조회가 %s 면 묻지 않고 다시 누르게 한다', async (_, answer, text) => {
      await reviewAll();
      productMock.mockImplementationOnce(async () => answer());
      await click('반영 요청');
      expect(focusedText()).toContain(text);
      expect(button('반영하기')).toBeUndefined();
      expect(images()).toHaveLength(3);
      expect(boxes().every((box) => box.checked)).toBe(true);
      expect(posts(APPLY_PATH)).toHaveLength(0);
      expect(sessionStorage.length).toBe(0);
      await click('반영 요청');
      expect(button('반영하기')).toBeDefined();
      expect(host.textContent).not.toContain(text);
    });

    it.each([
      [403, 'SECURITY_005', '권한이 없어 처리하지 못했습니다.'],
      [404, 'MIGRATION_034', '서버 문구 MIGRATION_034'],
    ])('상품 조회가 %s %s 면 이미지를 닫는다', async (status, code, text) => {
      await reviewAll();
      productMock.mockResolvedValueOnce(reply(null, status, code));
      await click('반영 요청');
      expect(images()).toHaveLength(0);
      expect(host.querySelectorAll('button')).toHaveLength(0);
      expect(focusedText()).toContain(text);
    });

    it('상품 조회가 429 면 기다린 뒤 다시 누를 수 있다', async () => {
      vi.useFakeTimers();
      await reviewAll();
      productMock.mockResolvedValueOnce(reply(null, 429, 'GATEWAY_006', RATE_LIMITED));
      await click('반영 요청');
      expect(focusedText()).toBe('요청이 많습니다. 기다린 뒤 다시 요청할 수 있습니다.');
      await act(async () => vi.advanceTimersByTimeAsync(4_999));
      expect(button('반영 요청')?.disabled).toBe(true);
      await act(async () => vi.advanceTimersByTimeAsync(1));
      expect(button('반영 요청')?.disabled).toBe(false);
      expect(productMock).toHaveBeenCalledOnce();
      await click('반영 요청');
      expect(focusedText()).toContain('반영할까요?');
    });

    it('보내기 직전 조회가 실패하면 보내지 않고, 결과 모름으로도 세지 않는다', async () => {
      await reviewAll();
      await click('반영 요청');
      productMock.mockResolvedValueOnce(reply(null, 404, 'GATEWAY_001'));
      await click('반영하기');
      expect(focusedText()).toContain(UNCONFIRMED);
      expect(posts(APPLY_PATH)).toHaveLength(0);
      expect(sessionStorage.length).toBe(0);
      expect(button('같은 요청 다시 보내기')).toBeUndefined();
      fetchMock.mockResolvedValueOnce(reply({ jobId: APPLY_JOB }, 202));
      await requestApply();
      expect(bodies()).toEqual([applyBody(1, 2, 3)]);
    });

    it('보내기 직전 조회 중에 선택을 바꿔도 확인한 목록만 보낸다', async () => {
      await reviewAll();
      await toggle(3);
      await click('반영 요청');
      let answer!: (response: Response) => void;
      productMock.mockReturnValueOnce(new Promise((done) => (answer = done)));
      fetchMock.mockResolvedValueOnce(reply({ jobId: APPLY_JOB }, 202));
      await click('반영하기');
      await toggle(3);
      await act(async () => answer(product()));
      expect(bodies()).toEqual([applyBody(1, 2)]);
    });

    it('보내기 직전 조회 중에 화면을 떠나면 보내지 않고 미확인 표시도 남기지 않는다', async () => {
      await reviewAll();
      await click('반영 요청');
      let answer!: (response: Response) => void;
      productMock.mockReturnValueOnce(new Promise((done) => (answer = done)));
      await click('반영하기');
      expect(sessionStorage.getItem(UNRESOLVED_KEY)).toBe('1');
      await render(null);
      await act(async () => answer(product()));
      expect(posts(APPLY_PATH)).toHaveLength(0);
      expect(sessionStorage.length).toBe(0);
    });

    it('다시 요청하는 동안 선택이 바뀌어도 지난 거절 안내가 되살아나지 않는다', async () => {
      await reviewAll();
      fetchMock.mockResolvedValueOnce(reply(null, 409, 'MIGRATION_024'));
      await requestApply();
      let answer!: (response: Response) => void;
      productMock.mockReturnValueOnce(new Promise((done) => (answer = done)));
      await click('반영 요청');
      await toggle(1);
      boxes()[0]!.focus();
      await act(async () => answer(product()));
      expect(host.querySelector('[role="alert"]')).toBeNull();
      expect(document.activeElement).toBe(boxes()[0]);
    });

    it('보기만 하는 역할에는 확인과 반영이 없다', async () => {
      await reviewAll(review(false));
      expect(images()).toHaveLength(3);
      expect(boxes()).toHaveLength(0);
      expect(host.textContent).not.toContain('반영');
    });

    it('두 번 눌러도 한 번 보내고 접수되면 끝난다', async () => {
      await reviewAll();
      let resolve!: (response: Response) => void;
      fetchMock.mockImplementationOnce(() => new Promise((done) => (resolve = done)));
      await click('반영 요청');
      await doubleClick('반영하기');
      expect(posts(APPLY_PATH)).toHaveLength(1);
      expect(sessionStorage.getItem(UNRESOLVED_KEY)).toBe('1');
      expect(bodies()).toEqual([applyBody(1, 2, 3)]);
      expect(host.textContent).toContain('요청하는 중입니다.');

      await act(async () => resolve(reply({ jobId: APPLY_JOB }, 202)));
      expect(host.querySelector(`a[href="/jobs/${APPLY_JOB}"]`)).not.toBeNull();
      expect(button('반영')).toBeUndefined();
      expect(focusedText()).toBe('상품 본문 반영을 요청했습니다.');
      expect(host.textContent).toContain('작업이 끝나도 바뀐 이미지가 없을 수 있습니다.');
      expect(host.textContent).toContain('이 화면을 다시 열어 반영할 수 있습니다.');
      expect(sessionStorage.getItem(UNRESOLVED_KEY)).toBeNull();
      expect(JSON.parse(sessionStorage.getItem(TRACKED_JOBS_KEY)!)).toEqual([APPLY_JOB]);
    });

    it('StrictMode 에서도 발급과 반영을 한 번씩만 보낸다', async () => {
      await reviewAll(<StrictMode>{review()}</StrictMode>);
      fetchMock.mockResolvedValueOnce(reply({ jobId: APPLY_JOB }, 202));
      await requestApply();
      expect(posts(VIEWS_PATH)).toHaveLength(1);
      expect(posts(APPLY_PATH)).toHaveLength(1);
      expect(host.querySelector(`a[href="/jobs/${APPLY_JOB}"]`)).not.toBeNull();
    });

    it('결과를 모르면 목록을 연 뒤에만 같은 키와 같은 목록으로 다시 보낸다', async () => {
      vi.useFakeTimers();
      await reviewAll();
      fetchMock
        .mockRejectedValueOnce(new TypeError('synthetic'))
        .mockResolvedValueOnce(reply(null, 429, 'GATEWAY_006', RATE_LIMITED))
        .mockResolvedValueOnce(reply({ jobId: APPLY_JOB }, 202));
      await requestApply();
      expect(focusedText()).toContain('접수 여부를 확인할 수 없습니다.');
      expect(host.textContent).toContain('목록에 있으면 다시 보내지 마세요.');
      await act(async () => vi.advanceTimersByTimeAsync(600_000));
      expect(posts(APPLY_PATH)).toHaveLength(1);
      expect({ ...sessionStorage }).toEqual({ [UNRESOLVED_KEY]: '1' });

      const resend = button('같은 요청 다시 보내기')!;
      expect(resend.disabled).toBe(true);
      await act(async () => resend.click());
      expect(posts(APPLY_PATH)).toHaveLength(1);
      expect(host.querySelector('a[target="_blank"]')?.getAttribute('href')).toBe(APPLY_JOBS_HREF);
      await openList();
      await click('같은 요청 다시 보내기');
      // 다시 보낸 요청이 429 여도 첫 요청의 결과는 여전히 모른다
      expect(sessionStorage.getItem(UNRESOLVED_KEY)).toBe('1');
      expect(focusedText()).toContain('접수 여부를 확인할 수 없습니다.');
      expect(host.textContent).toContain('기다린 뒤 같은 요청을 다시 보낼 수 있습니다.');
      await openList();
      expect(button('같은 요청 다시 보내기')?.disabled).toBe(true);
      expect(button('안내 닫기')?.disabled).toBe(false);
      await act(async () => vi.advanceTimersByTimeAsync(5_000));
      await click('같은 요청 다시 보내기');
      expect(new Set(keys(APPLY_PATH)).size).toBe(1);
      expect(bodies()).toEqual([1, 2, 3].map(() => applyBody(1, 2, 3)));
      // 물을 때 한 번, 그리고 보낼 때마다 한 번 조회한다
      expect(productMock).toHaveBeenCalledTimes(4);
      expect(sessionStorage.getItem(UNRESOLVED_KEY)).toBeNull();
    });

    it('다시 보내기 직전 조회가 실패하면 보내지 않고 미확인 상태와 키를 유지한다', async () => {
      await reviewAll();
      fetchMock.mockRejectedValueOnce(new TypeError('synthetic'));
      await requestApply();
      await openList();
      productMock.mockResolvedValueOnce(reply(null, 404, 'GATEWAY_001'));
      await click('같은 요청 다시 보내기');
      expect(posts(APPLY_PATH)).toHaveLength(1);
      expect(host.textContent).toContain(UNCONFIRMED);
      expect(focusedText()).toContain('처음 보낸 요청의 접수 여부를 확인할 수 없습니다.');
      expect({ ...sessionStorage }).toEqual({ [UNRESOLVED_KEY]: '1' });

      fetchMock.mockResolvedValueOnce(reply({ jobId: APPLY_JOB }, 202));
      await openList();
      await click('같은 요청 다시 보내기');
      const [first, second] = keys(APPLY_PATH);
      expect(first).toBeTruthy();
      expect(second).toBe(first);
      expect(bodies()[1]).toEqual(bodies()[0]);
    });

    /** 반영을 요청해 결과를 모르는 상태에서, 다시 보낸 요청이 거절되게 한다 */
    async function refuseResend(status: number, code: string) {
      await reviewAll();
      fetchMock
        .mockRejectedValueOnce(new TypeError('synthetic'))
        .mockResolvedValueOnce(reply(null, status, code));
      await requestApply();
      await openList();
      await click('같은 요청 다시 보내기');
      expect(posts(APPLY_PATH)).toHaveLength(2);
      expect(sessionStorage.getItem(UNRESOLVED_KEY)).toBe('1');
      expect(focusedText()).toContain('처음 보낸 요청의 접수 여부를 확인할 수 없습니다.');
    }

    it.each([
      [409, 'MIGRATION_024', '서버 문구 MIGRATION_024'],
      [409, 'MIGRATION_032', '서버 문구 MIGRATION_032'],
      [401, DETAIL_IMAGE_SESSION_CHANGED, '다시 로그인한 뒤'],
    ])(
      '다시 보낸 요청이 HTTP %s 로 거절돼도 미확인 상태를 유지한다',
      async (status, code, text) => {
        await refuseResend(status, code);
        expect(host.textContent).toContain(text);
        expect(images()).toHaveLength(3);
        expect(boxes().every((box) => box.checked)).toBe(true);

        // 새 키로 보낼 길이 없고, 목록을 다시 열기 전에는 버튼이 모두 잠긴다
        expect(button('반영 요청')).toBeUndefined();
        const locked = [button('안내 닫기')!, button('같은 요청 다시 보내기')!];
        expect(locked.map((each) => each.disabled)).toEqual([true, true]);
        await act(async () => locked.forEach((each) => each.click()));
        expect(posts(APPLY_PATH)).toHaveLength(2);
        expect(sessionStorage.getItem(UNRESOLVED_KEY)).toBe('1');

        fetchMock.mockResolvedValueOnce(reply({ jobId: APPLY_JOB }, 202));
        await openList();
        await doubleClick('같은 요청 다시 보내기');
        expect(posts(APPLY_PATH)).toHaveLength(3);
        expect(new Set(keys(APPLY_PATH)).size).toBe(1);
        expect(sessionStorage.getItem(UNRESOLVED_KEY)).toBeNull();
      },
    );

    it.each([
      [410, 'MIGRATION_030', '보관 기간이 지났습니다.', true],
      [409, 'MIGRATION_033', '서버 문구 MIGRATION_033', false],
      [400, 'MIGRATION_111', '서버 문구 MIGRATION_111', false],
      [400, 'MIGRATION_112', '서버 문구 MIGRATION_112', false],
    ])('다시 보낸 요청이 %s %s 면 이미지를 닫고 안내 닫기만 남긴다', async (...given) => {
      const [status, code, reason, link] = given;
      await refuseResend(status, code);
      expect(images()).toHaveLength(0);
      const alerts = [...host.querySelectorAll('[role="alert"]')].map((each) => each.textContent);
      expect(alerts.filter((text) => text!.includes(reason))).toHaveLength(1);
      expect(host.querySelector(`a[href="${DETAIL_IMAGES_HREF}"]`) !== null).toBe(link);
      expect(host.querySelectorAll('button')).toHaveLength(1);
      expect(button('안내 닫기')?.disabled).toBe(true);
      await openList();
      await click('안내 닫기');
      expect(host.querySelectorAll('button')).toHaveLength(0);
      expect(sessionStorage.length).toBe(0);
      expect(posts(APPLY_PATH)).toHaveLength(2);
    });

    it('목록에서 작업을 찾으면 아무것도 보내지 않고 안내를 닫는다', async () => {
      await reviewAll();
      fetchMock.mockRejectedValueOnce(new TypeError('synthetic'));
      await requestApply();
      expect(button('목록에 있습니다')?.disabled).toBe(true);
      await openList();
      await click('목록에 있습니다');
      expect(host.textContent).not.toContain('접수 여부를 확인할 수 없습니다.');
      expect(sessionStorage.length).toBe(0);
      expect(posts(APPLY_PATH)).toHaveLength(1);
      expect(document.activeElement).toBe(button('반영 요청'));
    });

    it('묻는 문장과 "반영 요청" 사이에서 포커스를 옮긴다', async () => {
      await reviewAll();
      expect(document.activeElement).toBe(document.body);
      await click('반영 요청');
      expect(focusedText()).toContain('반영할까요?');
      await click('그만두기');
      expect(document.activeElement).toBe(button('반영 요청'));
      expect(posts(APPLY_PATH)).toHaveLength(0);
    });

    it('선택이 처음 보낸 것과 다르면 다시 보낼 수 없고, 똑같이 고르면 풀린다', async () => {
      await reviewAll();
      await toggle(2);
      fetchMock.mockRejectedValueOnce(new TypeError('synthetic'));
      await requestApply();
      await openList();
      expect(button('같은 요청 다시 보내기')?.disabled).toBe(false);
      expect(host.textContent).not.toContain('처음 보낸 요청은');
      await toggle(1);
      expect(button('같은 요청 다시 보내기')?.disabled).toBe(true);
      expect(host.textContent).toContain('처음 보낸 요청은 1, 3번 이미지 2장입니다.');
      await toggle(2);
      expect(button('같은 요청 다시 보내기')?.disabled).toBe(true);
      await toggle(2);
      await toggle(1);
      expect(button('같은 요청 다시 보내기')?.disabled).toBe(false);
      expect(host.textContent).not.toContain('처음 보낸 요청은');

      // 다른 이미지는 안내를 닫은 뒤 새 요청으로만 보낸다
      await toggle(1);
      await toggle(2);
      await click('안내 닫기');
      fetchMock.mockResolvedValueOnce(reply({ jobId: APPLY_JOB }, 202));
      await requestApply();
      expect(bodies()).toEqual([applyBody(1, 3), applyBody(2, 3)]);
      expect(new Set(keys(APPLY_PATH)).size).toBe(2);
    });

    it('다시 발급한 목록이 달라지면 처음 보낸 요청을 다시 보낼 수 없다', async () => {
      await reviewAll();
      fetchMock.mockRejectedValueOnce(new TypeError('synthetic'));
      await requestApply();
      await openList();
      await fire(images()[2]!, 'error');
      fetchMock.mockResolvedValueOnce(views(2, [1, 2, 4]));
      await click('다시 발급');
      for (const image of images()) await fire(image, 'load');
      expect(boxes().some((box) => box.checked)).toBe(false);
      for (const n of [1, 2, 3]) await toggle(n);
      expect(button('같은 요청 다시 보내기')?.disabled).toBe(true);
      expect(host.textContent).toContain('처음 보낸 요청은 이미지 3장입니다.');
      expect(posts(APPLY_PATH)).toHaveLength(1);
    });

    it.each(['선택을 모두 풀어도', '이미지가 닫혀도'])(
      '다시 보낸 요청이 429 인 채 %s 안내를 닫고 나갈 수 있다',
      async (change) => {
        await reviewAll();
        fetchMock
          .mockRejectedValueOnce(new TypeError('synthetic'))
          .mockResolvedValueOnce(reply(null, 429, 'GATEWAY_006', RATE_LIMITED));
        await requestApply();
        await openList();
        await click('같은 요청 다시 보내기');
        const closed = change === '이미지가 닫혀도';
        if (closed) {
          await fire(images()[2]!, 'error');
          fetchMock.mockResolvedValueOnce(reply(null, 410, 'MIGRATION_030'));
          await click('다시 발급');
          expect(images()).toHaveLength(0);
          expect(button('같은 요청 다시 보내기')).toBeUndefined();
        } else {
          for (const n of [1, 2, 3]) await toggle(n);
          expect(button('같은 요청 다시 보내기')?.disabled).toBe(true);
          expect(host.textContent).toContain('처음 보낸 요청은 1, 2, 3번 이미지 3장입니다.');
          expect(host.textContent).not.toContain('요청이 많습니다.');
        }
        expect(sessionStorage.getItem(UNRESOLVED_KEY)).toBe('1');
        await openList();
        await click('안내 닫기');
        expect(host.textContent).not.toContain('접수 여부를 확인할 수 없습니다.');
        expect(sessionStorage.length).toBe(0);
        expect(posts(APPLY_PATH)).toHaveLength(2);
        if (!closed) expect(focusedText()).toContain('반영할 이미지를 한 장 이상 골라 주세요.');
      },
    );

    it('화면을 다시 열면 미확인 안내가 뜨고 목록을 확인해야 풀린다', async () => {
      await reviewAll();
      fetchMock.mockResolvedValueOnce(reply(null, 503, 'MIGRATION_509'));
      await requestApply();
      await remount(review());
      expect(host.textContent).toContain('접수 여부를 확인할 수 없습니다.');
      expect(document.activeElement).toBe(document.body);
      expect(button('같은 요청 다시 보내기')).toBeUndefined();
      expect(button('안내 닫기')?.disabled).toBe(true);
      await openList();
      await click('안내 닫기');
      expect(host.textContent).not.toContain('접수 여부를 확인할 수 없습니다.');
      expect(sessionStorage.length).toBe(0);
      expect(posts(APPLY_PATH)).toHaveLength(1);
    });

    it('429 는 미확인 표시 없이 기다린 뒤, 다시 묻고 새 키로 보낸다', async () => {
      vi.useFakeTimers();
      await reviewAll();
      fetchMock
        .mockResolvedValueOnce(reply(null, 429, 'GATEWAY_006', RATE_LIMITED))
        .mockResolvedValueOnce(reply({ jobId: APPLY_JOB }, 202));
      await requestApply();
      expect(sessionStorage.length).toBe(0);
      expect(focusedText()).toBe('요청이 많습니다. 기다린 뒤 다시 요청할 수 있습니다.');
      expect(button('반영 요청')?.disabled).toBe(true);
      expect(button('같은 요청 다시 보내기')).toBeUndefined();
      await act(async () => vi.advanceTimersByTimeAsync(5_000));
      expect(posts(APPLY_PATH)).toHaveLength(1);
      await click('반영 요청');
      expect(focusedText()).toContain('반영할까요?');
      expect(posts(APPLY_PATH)).toHaveLength(1);
      await click('반영하기');
      expect(new Set(keys(APPLY_PATH)).size).toBe(2);
      expect(host.querySelector(`a[href="/jobs/${APPLY_JOB}"]`)).not.toBeNull();
    });

    it('거절되면 이유와 목록을 안내하고, 다시 요청할 때는 새 키를 쓴다', async () => {
      await reviewAll();
      fetchMock
        .mockResolvedValueOnce(reply(null, 409, 'MIGRATION_024'))
        .mockResolvedValueOnce(reply({ jobId: APPLY_JOB }, 202));
      await requestApply();
      expect(host.querySelector('[role="alert"]')?.textContent).toBe('서버 문구 MIGRATION_024');
      expect(focusedText()).toBe('서버 문구 MIGRATION_024');
      expect(host.querySelector(`a[href="${APPLY_JOBS_HREF}"]`)).not.toBeNull();
      expect(sessionStorage.length).toBe(0);
      await requestApply();
      expect(new Set(keys(APPLY_PATH)).size).toBe(2);
    });

    it('401 이면 이미지와 확인을 남기고 다시 요청할 수 있다', async () => {
      await reviewAll();
      fetchMock
        .mockResolvedValueOnce(reply(null, 401, DETAIL_IMAGE_SESSION_CHANGED))
        .mockResolvedValueOnce(reply({ jobId: APPLY_JOB }, 202));
      await requestApply();
      expect(host.querySelector('[role="alert"]')?.textContent).toContain('다시 로그인한 뒤');
      expect(images()).toHaveLength(3);
      expect(boxes().every((box) => box.checked)).toBe(true);
      expect(sessionStorage.length).toBe(0);
      await requestApply();
      expect(host.querySelector(`a[href="/jobs/${APPLY_JOB}"]`)).not.toBeNull();
    });

    it.each([
      [410, 'MIGRATION_030', '보관 기간이 지났습니다.'],
      [409, 'MIGRATION_017', '이관 기능이 꺼져 있습니다.'],
      [403, 'SECURITY_005', '권한이 없어 처리하지 못했습니다.'],
      [409, 'MIGRATION_033', '서버 문구 MIGRATION_033'],
      [400, 'MIGRATION_111', '서버 문구 MIGRATION_111'],
      [400, 'MIGRATION_112', '서버 문구 MIGRATION_112'],
    ])('HTTP %s %s 면 이미지와 확인을 지운다', async (status, code, text) => {
      await reviewAll();
      fetchMock.mockResolvedValueOnce(reply(null, status, code));
      await requestApply();
      expect(images()).toHaveLength(0);
      expect(boxes()).toHaveLength(0);
      expect(host.querySelectorAll('button')).toHaveLength(0);
      expect(host.querySelector('[role="alert"]')?.textContent).toContain(text);
      expect(focusedText()).toContain(text);
      expect(sessionStorage.length).toBe(0);
    });
  });

  describe('취득 요청', () => {
    const form = <TransferRegistration operatorId={OPERATOR} />;
    const type = (value: string) =>
      act(async () => {
        const input = host.querySelector('input')!;
        Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(
          input,
          value,
        );
        input.dispatchEvent(new Event('input', { bubbles: true }));
      });
    const submit = (times = 1) =>
      act(async () => {
        const target = host.querySelector('form')!;
        for (let i = 0; i < times; i += 1) {
          target.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
        }
      });

    it.each(['', 'P0000BXY', '0', '9223372036854775808'])(
      '상품 아이디가 %j 면 보내지 않는다',
      async (value) => {
        await render(form);
        await type(value);
        await submit();
        expect(host.querySelector('input')?.getAttribute('aria-invalid')).toBe('true');
        expect(host.textContent).toContain(
          '상품 아이디를 확인해 주세요. 숫자만 입력할 수 있습니다.',
        );
        expect(fetchMock).not.toHaveBeenCalled();
      },
    );

    it('두 번 제출해도 한 번 보내고 작업 상세로 잇는다', async () => {
      fetchMock.mockResolvedValue(reply({ jobId: JOB }, 202));
      await render(form);
      await type(' 7301 ');
      await submit(2);
      expect(posts(TRANSFER_PATH)).toHaveLength(1);
      expect(JSON.parse(String(posts(TRANSFER_PATH)[0]![1]?.body))).toEqual({ productId: '7301' });
      expect(host.querySelector(`a[href="/jobs/${JOB}"]`)).not.toBeNull();
      expect(focusedText()).toContain('이미지 가져오기를 요청했습니다.');
    });

    it.each([
      [409, 'MIGRATION_018', '서버 문구 MIGRATION_018', true],
      [401, DETAIL_IMAGE_SESSION_CHANGED, '다시 로그인한 뒤', true],
      [409, 'MIGRATION_017', '이관 기능이 꺼져 있습니다.', false],
    ])(
      '다시 보낸 요청이 HTTP %s %s 면 새 요청으로 넘어가지 않는다',
      async (status, code, text, resend) => {
        fetchMock
          .mockRejectedValueOnce(new TypeError('synthetic'))
          .mockResolvedValueOnce(reply(null, status, code));
        await render(form);
        await type('7301');
        await submit();
        await openList();
        await click('같은 요청 다시 보내기');
        expect(host.textContent).toContain(text);
        expect(host.querySelector('input')).toBeNull();
        expect(button('같은 요청 다시 보내기') !== undefined).toBe(resend);
        expect(button('안내 닫기')?.disabled).toBe(true);
        await submit();
        expect(posts(TRANSFER_PATH)).toHaveLength(2);
        expect(sessionStorage.length).toBe(1);
        await openList();
        await click('안내 닫기');
        expect(document.activeElement).toBe(host.querySelector('input'));
        expect(sessionStorage.length).toBe(0);
        expect(posts(TRANSFER_PATH)).toHaveLength(2);
      },
    );

    it('401 이면 입력을 남기고 다시 요청할 수 있다', async () => {
      fetchMock
        .mockResolvedValueOnce(reply(null, 401, DETAIL_IMAGE_SESSION_CHANGED))
        .mockResolvedValueOnce(reply({ jobId: JOB }, 202));
      await render(form);
      await type('7301');
      await submit();
      expect(focusedText()).toContain('다시 로그인한 뒤');
      expect(host.querySelector('input')?.value).toBe('7301');
      await submit();
      expect(host.querySelector(`a[href="/jobs/${JOB}"]`)).not.toBeNull();
    });

    it('진행 중이면 작업 목록을, 결과를 모르면 목록 확인 뒤 같은 키 재전송을 안내한다', async () => {
      fetchMock
        .mockResolvedValueOnce(reply(null, 409, 'MIGRATION_018'))
        .mockResolvedValueOnce(reply(null, 500))
        .mockResolvedValueOnce(reply({ jobId: JOB }, 202));
      await render(form);
      await type('7301');
      await submit();
      expect(host.querySelector(`a[href="${TRANSFER_JOBS_HREF}"]`)).not.toBeNull();
      await submit();
      expect(button('같은 요청 다시 보내기')?.disabled).toBe(true);
      await openList();
      await click('같은 요청 다시 보내기');
      const [first, second, third] = keys(TRANSFER_PATH);
      expect(second).not.toBe(first);
      expect(third).toBe(second);
      expect(sessionStorage.getItem(TRACKED_JOBS_KEY)).toContain(JOB);
      expect(sessionStorage.length).toBe(1);
    });
  });

  describe('작업 화면', () => {
    const transfer = (code: string, patch = {}) =>
      jobItem(code, { jobId: JOB, type: TRANSFER_TYPE, ...patch });
    const openJob = async (job: object, role: 'ADMIN' | 'OWNER' | 'MANAGER' | 'STAFF') => {
      const { reader, registrar } = preflightAccess(role, OPERATOR);
      fetchMock.mockResolvedValueOnce(reply(job));
      await render(
        <JobDetailView jobId={JOB} preflightReader={reader} canRegister={Boolean(registrar)} />,
      );
    };

    it.each([
      [transfer('SUCCEEDED'), 'ADMIN', true],
      [transfer('SUCCEEDED'), 'OWNER', true],
      [transfer('SUCCEEDED'), 'MANAGER', true],
      [transfer('SUCCEEDED'), 'STAFF', false],
      [transfer('FAILED'), 'ADMIN', false],
      [transfer('RUNNING', { type: APPLY_TYPE }), 'ADMIN', false],
      [transfer('SUCCEEDED', { jobId: '1' }), 'ADMIN', false],
    ] as const)('성공한 취득 작업에만 확인 구역을 보인다 (%#)', async (job, role, shown) => {
      await openJob(job, role);
      expect(button('저장된 이미지 보기') !== undefined).toBe(shown);
      expect(button('결과 파일 내려받기') !== undefined).toBe(shown);
      expect(fetchMock).toHaveBeenCalledOnce();
    });

    const APPLIED = '반영 작업이 성공으로 끝났습니다.';
    const APPLIED_IMAGES = {
      productId: '7301',
      transferJobId: '4611686018427387904',
      approvedImages: 2,
    };
    const applied = (patch: object = {}) => reply({ jobId: JOB, ...APPLIED_IMAGES, ...patch });
    const openApply = (code: string, answer: Response | null, patch = {}) => {
      if (answer) {
        fetchMock.mockImplementation(async (url) => {
          if (url !== applyJobPath(JOB)) throw new TypeError('synthetic');
          return answer;
        });
      }
      return openJob(transfer(code, { type: APPLY_TYPE, ...patch }), answer ? 'MANAGER' : 'STAFF');
    };
    /** 결과 구역의 값 표 */
    const values = () =>
      Object.fromEntries(
        [...host.querySelectorAll('section[aria-labelledby="apply-result"] dt')].map((term) => [
          term.textContent,
          term.nextElementSibling!.textContent,
        ]),
      );

    it.each([
      ['REPLACED', '본문에 반영됨', 2, '2장'],
      ['REPLACED', '본문에 반영됨', undefined, '확인할 수 없음'],
      ['NO_NEW_REPLACEMENT', '새로 바뀐 이미지 없음', 0, '0장'],
      ['UNKNOWN', '확인할 수 없음', undefined, '확인할 수 없음'],
      ['SOMETHING_NEW', '모르는 결과', 1, '1장'],
    ])('성공한 반영은 서버의 결과 이름 · 설명을 그대로 보인다 (%s, %s)', async (...given) => {
      const [code, name, replacedImages, shown] = given;
      const outcome = { code, name, description: '합성 안내 문구' };
      await openApply('SUCCEEDED', applied({ outcome, replacedImages }));
      expect(values()).toEqual({
        '상품 아이디': '7301',
        '가져오기 작업': APPLIED_IMAGES.transferJobId,
        '고른 이미지': '2장',
        '바뀐 이미지': shown,
      });
      const texts = [...host.querySelectorAll('[role="status"]')].map((each) => each.textContent);
      expect(texts).toContain(`${name} 합성 안내 문구`);
      expect(host.querySelector('a[href="/products/7301"]')).not.toBeNull();
      expect(host.querySelector(`a[href="/jobs/${APPLIED_IMAGES.transferJobId}"]`)).not.toBeNull();
      expect(host.textContent).toContain('작업이 오류 없이 끝났는지만 알려 줍니다.');
      expect(host.textContent).toContain('상품 본문에서 확인해 주세요.');
      expect(host.textContent).not.toMatch(/반영 완료|성공으로 끝났습니다/);
      expect(host.textContent).not.toContain(code);
      expect(posts(applyJobPath(JOB))).toHaveLength(1);
      expect(document.activeElement).toBe(document.body);
    });

    it('결과가 생략되면 바뀐 수를 숫자로 보이지 않고 본문을 확인하게 한다', async () => {
      await openApply('SUCCEEDED', applied({ replacedImages: 2 }));
      expect(values()).toMatchObject({ '고른 이미지': '2장', '바뀐 이미지': '확인할 수 없음' });
      expect(host.textContent).toContain(APPLIED);
      expect(host.textContent).toContain('상품 본문에서 확인해 주세요.');
    });

    it('결과를 읽지 못하면 다시 불러올 수 있다', async () => {
      await openApply('SUCCEEDED', reply(null, 404, 'GATEWAY_001'));
      expect(host.textContent).toContain(APPLIED);
      expect(host.querySelector('[role="alert"]')?.textContent).toBe(
        '반영 결과를 불러오지 못했습니다.',
      );
      expect(values()).toEqual({});
      fetchMock.mockImplementation(async () =>
        applied({
          outcome: { code: 'REPLACED', name: '본문에 반영됨', description: '합성 안내' },
          replacedImages: 1,
        }),
      );
      await doubleClick('다시 불러오기');
      expect(posts(applyJobPath(JOB))).toHaveLength(2);
      expect(values()).toMatchObject({ '바뀐 이미지': '1장' });
      expect(button('다시 불러오기')).toBeUndefined();
      expect(host.textContent).not.toContain(APPLIED);
      expect(focusedText()).toBe('반영 결과');
    });

    it.each([
      [401, 'AUTH_001', '다시 로그인한 뒤', true],
      [403, 'SECURITY_005', '권한이 없어 처리하지 못했습니다.', false],
      [404, 'MIGRATION_034', '서버 문구 MIGRATION_034', false],
    ])('결과 조회가 %s %s 면 이유를 알린다', async (status, code, text, retry) => {
      await openApply('SUCCEEDED', reply(null, status, code));
      expect(host.querySelector('[role="alert"]')?.textContent).toContain(text);
      expect(button('다시 불러오기') !== undefined).toBe(retry);
      expect(host.textContent).toContain(APPLIED);
    });

    it('결과 조회가 429 면 기다린 뒤에만 다시 불러온다', async () => {
      vi.useFakeTimers();
      await openApply('SUCCEEDED', reply(null, 429, 'GATEWAY_006', RATE_LIMITED));
      expect(button('다시 불러오기')?.getAttribute('aria-disabled')).toBe('true');
      await click('다시 불러오기');
      expect(posts(applyJobPath(JOB))).toHaveLength(1);
      await act(async () => vi.advanceTimersByTimeAsync(5_000));
      fetchMock.mockImplementation(async () => applied());
      await click('다시 불러오기');
      expect(posts(applyJobPath(JOB))).toHaveLength(2);
      expect(values()).toMatchObject({ '고른 이미지': '2장' });
    });

    it.each(['FAILED', 'CANCELLED'])('반영 %s 는 서버 문장과 고정 안내를 보인다', async (code) => {
      const notice = '가져온 이미지가 저장소에 남아 있지 않습니다. 이미지를 다시 가져와 주세요.';
      await openApply(code, applied(), { notice });
      expect(host.textContent).toContain(notice);
      expect(host.textContent).toContain('위 안내에 다른 방법이 없으면');
      expect(host.textContent).toContain('고른 이미지 중 일부는 이미 공개됐거나');
      expect(host.textContent).toContain('본문이 바뀌었을 수 있습니다.');
      expect(values()).toMatchObject({ '고른 이미지': '2장', '바뀐 이미지': '확인할 수 없음' });
      await remount(null);
      await openApply(code, reply(null, 500));
      expect(host.textContent).toContain('본문이 바뀌었을 수 있습니다.');
      expect(button('다시 불러오기')).toBeDefined();
    });

    it.each([
      ['SUCCEEDED', APPLIED],
      ['FAILED', '위 안내에 다른 방법이 없으면'],
    ])('결과를 볼 수 없는 역할은 %s 여도 조회하지 않고 고정 안내만 본다', async (code, text) => {
      await openApply(code, null);
      expect(host.textContent).toContain(text);
      expect(values()).toEqual({});
      expect(button('다시 불러오기')).toBeUndefined();
      expect(fetchMock).toHaveBeenCalledOnce();
    });

    it('끝나지 않은 반영에는 결과 구역이 없다', async () => {
      await openApply('RUNNING', applied());
      expect(host.textContent).not.toContain('반영 결과');
      expect(posts(applyJobPath(JOB))).toHaveLength(0);
    });

    it('실패한 취득은 다시 요청하는 화면으로 잇는다', async () => {
      await openJob(transfer('FAILED'), 'ADMIN');
      expect(host.textContent).toContain('상품은 바뀌지 않았습니다.');
      expect(host.querySelector(`a[href="${DETAIL_IMAGES_HREF}"]`)).not.toBeNull();
      await remount(null);
      await openJob(transfer('FAILED'), 'MANAGER');
      expect(host.querySelector(`a[href="${DETAIL_IMAGES_HREF}"]`)).toBeNull();
    });

    it('결과 파일은 취득 결과 이름일 때만 내려받는다', async () => {
      const result = (fileName: string) =>
        reply({
          url: imageHref(1, 1),
          fileName,
          contentType: 'application/json',
          sizeBytes: 128,
          expiresAt: new Date(Date.now() + 30_000).toISOString(),
        });
      const opened = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {});
      await openJob(transfer('SUCCEEDED'), 'MANAGER');
      fetchMock
        .mockResolvedValueOnce(result('cafe24-product-preflight.json'))
        .mockResolvedValueOnce(result(TRANSFER_RESULT_FILE))
        .mockResolvedValueOnce(reply(null, 410, 'JOB_023'));
      await click('결과 파일 내려받기');
      expect(opened).not.toHaveBeenCalled();
      expect(host.querySelector('[role="alert"]:not(:empty)')?.textContent).toContain(
        '결과를 다운로드하지 못했습니다.',
      );
      await click('결과 파일 내려받기');
      expect(opened).toHaveBeenCalledOnce();
      expect(host.innerHTML).not.toContain(SECRET);
      await click('결과 파일 내려받기');
      expect(host.textContent).toContain('가져오기 결과의 보관 기간이 지났습니다.');
    });

    it.each([
      ['ADMIN', true, true],
      ['OWNER', true, true],
      ['MANAGER', false, true],
      ['STAFF', false, false],
    ] as const)('%s 의 작업 목록 링크를 권한에 맞춘다', async (role, register, read) => {
      fetchMock.mockResolvedValue(reply({ contents: [], totalPages: 0, totalElements: 0 }));
      await render(
        <JobList query={DEFAULT_QUERY} preflightAccess={preflightAccess(role, OPERATOR)} />,
      );
      const has = (href: string) => host.querySelector(`a[href="${href}"]`) !== null;
      expect(has(DETAIL_IMAGES_HREF)).toBe(register);
      expect([has(TRANSFER_JOBS_HREF), has(APPLY_JOBS_HREF)]).toEqual([read, read]);
    });
  });
});
