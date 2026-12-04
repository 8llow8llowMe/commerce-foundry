// @vitest-environment jsdom
// 어드민 방문 분석 연결부(#227) — 요청 순서 · 선택 · 이름 캐시 · 기간 검사 · 차트 키보드 · 터치가 실제 렌더에서 맞물리는지 본다.
// 읽기 함수(`load` · 이름)는 가짜로 두고 deferred 로 응답 순서를 정한다. 라우터 · 링크는 앱 라우터 없이 그릴 수 없어 mock 한다.
import { act, useState, type ReactNode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { FORBIDDEN_TITLE, LOAD_FAILED } from '@/lib/api-errors';
import type { AnalyticsLoad } from '@/lib/analytics/load';
import { PERIOD_ERROR_TEXT, PERIOD_REJECTED_TEXT, type Period } from '@/lib/analytics/period';
import type { ProductName } from '@/lib/analytics/product-names';
import { fillDailyViews } from '@/lib/analytics/series';
import type { DailyViews, TopProduct } from '@/lib/analytics/types';
import { DailyViewsChart } from './DailyViewsChart';
import { PeriodPicker } from './PeriodPicker';
import { INVALID_PRODUCT_TEXT, VisitAnalytics } from './VisitAnalytics';

const push = vi.hoisted(() => vi.fn());
vi.mock('next/navigation', () => ({ useRouter: () => ({ push, replace: vi.fn() }) }));
vi.mock('next/link', () => ({
  default: ({ href, children, ...rest }: { href: string; children: ReactNode }) => (
    <a href={href} {...rest}>
      {children}
    </a>
  ),
}));
vi.mock('./VisitBreakdowns', () => ({ VisitBreakdowns: () => null }));
const loads = vi.hoisted(() => ({ loadTopProducts: vi.fn(), loadDailyViews: vi.fn() }));
vi.mock('@/lib/analytics/load', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/lib/analytics/load')>()),
  ...loads,
}));
const nameLoads = vi.hoisted(() => ({ loadProductNames: vi.fn() }));
vi.mock('@/lib/analytics/product-names', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/lib/analytics/product-names')>()),
  ...nameLoads,
}));

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const TODAY = '2026-11-29';
const A: Period = { from: '2026-11-01', to: '2026-11-29' };
const B: Period = { from: '2026-11-23', to: '2026-11-29' };
const C: Period = { from: '2026-10-01', to: '2026-10-31' };

let container: HTMLDivElement;
let root: Root;
/** 이 테스트에서 이름 읽기가 줄 값. 없으면 `이름{아이디}` */
let nameTable: Record<string, ProductName>;

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((done) => {
    resolve = done;
  });
  return { promise, resolve };
}

const top = (...ids: string[]): AnalyticsLoad<TopProduct> => ({
  kind: 'ok',
  rows: ids.map((productId, index) => ({ productId, views: 100 - index })),
});
const render = (node: ReactNode) => act(async () => root.render(node));
const page = (period: Period) => <VisitAnalytics period={period} today={TODAY} adjusted={false} />;
const flush = () => act(async () => new Promise((done) => setTimeout(done, 0)));
const text = () => container.textContent ?? '';
const byLabel = (label: string) => container.querySelector<HTMLElement>(`[aria-label="${label}"]`)!;
const buttonNamed = (name: string) =>
  [...container.querySelectorAll('button')].find((button) => button.textContent === name)!;
const click = (element: Element) =>
  act(async () => {
    element.dispatchEvent(new MouseEvent('click', { bubbles: true }));
  });
const lastDailyProduct = () => loads.loadDailyViews.mock.calls.at(-1)?.[0];
/** 일별 표 보기의 캡션(순위 표 캡션은 빼고) */
const dailyCaption = () =>
  [...container.querySelectorAll('caption')]
    .map((caption) => caption.textContent)
    .find((caption) => caption?.endsWith('일별 조회수'));

beforeEach(() => {
  container = document.createElement('div');
  document.body.append(container);
  root = createRoot(container);
  push.mockReset();
  loads.loadTopProducts.mockReset();
  loads.loadDailyViews.mockReset().mockResolvedValue({ kind: 'ok', rows: [] });
  nameTable = {};
  nameLoads.loadProductNames
    .mockReset()
    .mockImplementation(
      async (ids: string[], onLoaded: (productId: string, name: ProductName) => void) => {
        for (const id of ids) onLoaded(id, nameTable[id] ?? { kind: 'ok', name: `이름${id}` });
      },
    );
});

afterEach(() => {
  act(() => root.unmount());
  container.remove();
  vi.unstubAllGlobals();
});

describe('VisitAnalytics', () => {
  it('기간을 빠르게 바꾸면 늦게 온 이전 응답은 버린다', async () => {
    const first = deferred<AnalyticsLoad<TopProduct>>();
    const second = deferred<AnalyticsLoad<TopProduct>>();
    loads.loadTopProducts.mockReturnValueOnce(first.promise).mockReturnValueOnce(second.promise);
    await render(page(A));
    await render(page(B));
    await act(async () => second.resolve(top('2')));
    await flush();
    await act(async () => first.resolve(top('1')));
    await flush();
    expect(text()).toContain('이름2');
    expect(text()).not.toContain('이름1');
    expect(loads.loadTopProducts.mock.calls.map(([period]) => period)).toEqual([A, B]);
  });

  it('실패하면 다시 불러오기로 같은 기간을 다시 부른다', async () => {
    loads.loadTopProducts.mockResolvedValueOnce({ kind: 'failed' }).mockResolvedValueOnce(top('1'));
    await render(page(A));
    await flush();
    expect(text()).toContain(LOAD_FAILED);
    await click(buttonNamed('다시 불러오기'));
    await flush();
    expect(loads.loadTopProducts).toHaveBeenCalledTimes(2);
    expect(text()).toContain('이름1');
    expect(text()).not.toContain(LOAD_FAILED);
  });

  it('처음엔 1위, 고른 상품이 새 순위에 있으면 유지하고 없으면 1위 — 표 보기도 유지된다', async () => {
    loads.loadTopProducts
      .mockResolvedValueOnce(top('1', '2'))
      .mockResolvedValueOnce(top('2', '3'))
      .mockResolvedValueOnce(top('3', '4'));
    await render(page(A));
    await flush();
    expect(lastDailyProduct()).toBe('1');

    await click(byLabel('이름2 일별 추이 보기'));
    await flush();
    expect(lastDailyProduct()).toBe('2');
    expect(byLabel('이름2 일별 추이 보기').getAttribute('aria-pressed')).toBe('true');
    await click(buttonNamed('표로 보기'));

    await render(page(B));
    await flush();
    expect(lastDailyProduct()).toBe('2');
    expect(byLabel('이름2 일별 추이 보기').getAttribute('aria-pressed')).toBe('true');
    expect(dailyCaption()).toBe('이름2 일별 조회수');

    await render(page(C));
    await flush();
    expect(lastDailyProduct()).toBe('3');
    // 다른 상품으로 바뀌어도 표 보기 그대로다
    expect(dailyCaption()).toBe('이름3 일별 조회수');
  });

  it('좁은 화면에서 고르면 추이로 스크롤하고 짧게 알린다', async () => {
    vi.stubGlobal('matchMedia', (query: string) => ({ matches: false, media: query }));
    const scrollIntoView = vi.fn();
    Element.prototype.scrollIntoView = scrollIntoView;
    loads.loadTopProducts.mockResolvedValueOnce(top('1', '2'));
    await render(page(A));
    await flush();
    await click(byLabel('이름2 일별 추이 보기'));
    expect(scrollIntoView).toHaveBeenCalledWith({ behavior: 'smooth', block: 'start' });
    expect(text()).toContain('이름2 일별 추이로 옮겼습니다.');
    delete (Element.prototype as { scrollIntoView?: unknown }).scrollIntoView;
  });

  it('읽은 이름은 기간을 바꿔도 다시 읽지 않고, 실패한 이름만 다시 부른다', async () => {
    nameTable = { '2': { kind: 'failed' } };
    loads.loadTopProducts
      .mockResolvedValueOnce(top('1', '2'))
      .mockResolvedValueOnce(top('1', '2', '3'));
    await render(page(A));
    await flush();
    expect(nameLoads.loadProductNames.mock.calls.map(([ids]) => ids)).toEqual([['1', '2']]);
    // 읽지 못한 이름은 "상품 {아이디}" — 버튼 이름도 같다
    expect(byLabel('상품 2 일별 추이 보기')).toBeTruthy();
    expect(text()).toContain('이름을 불러오지 못함');

    await click(buttonNamed('이름 다시 불러오기'));
    await flush();
    expect(nameLoads.loadProductNames.mock.calls.at(-1)?.[0]).toEqual(['2']);

    nameTable = {};
    await render(page(B));
    await flush();
    expect(nameLoads.loadProductNames.mock.calls.at(-1)?.[0]).toEqual(['2', '3']);
    expect(text()).toContain('이름2');
    expect(container.textContent).not.toContain('이름 다시 불러오기');
  });

  it('순위가 권한 없음이면 AccessNotice 만 보인다(기간 선택 없음)', async () => {
    loads.loadTopProducts.mockResolvedValueOnce({ kind: 'denied', denied: 'forbidden' });
    await render(page(A));
    await flush();
    expect(text()).toContain(FORBIDDEN_TITLE);
    expect(container.querySelector('[aria-label="빠른 선택"]')).toBeNull();
    expect(loads.loadDailyViews).not.toHaveBeenCalled();
  });

  it('일별 400 기간 · 400 상품 · 그 밖 실패를 각각 안내한다', async () => {
    const cases: [AnalyticsLoad<DailyViews>, string][] = [
      [{ kind: 'invalidPeriod' }, PERIOD_REJECTED_TEXT],
      [{ kind: 'invalidProduct' }, INVALID_PRODUCT_TEXT],
      [{ kind: 'failed' }, LOAD_FAILED],
    ];
    for (const [result, message] of cases) {
      loads.loadTopProducts.mockResolvedValueOnce(top('1'));
      loads.loadDailyViews.mockResolvedValueOnce(result);
      await render(<VisitAnalytics key={message} period={A} today={TODAY} adjusted={false} />);
      await flush();
      expect(text()).toContain(message);
    }
    // 실패는 다시 불러오기로 일별만 다시 부른다
    const before = loads.loadDailyViews.mock.calls.length;
    await click(buttonNamed('다시 불러오기'));
    await flush();
    expect(loads.loadDailyViews.mock.calls.length).toBe(before + 1);
    expect(text()).not.toContain(LOAD_FAILED);
  });
});

/** React 가 값을 알아채게 네이티브 setter 로 바꾸고 input 이벤트를 보낸다 */
const typeDate = (input: HTMLInputElement, value: string) =>
  act(async () => {
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(input, value);
    input.dispatchEvent(new Event('input', { bubbles: true }));
  });

describe('PeriodPicker', () => {
  const dateInputs = () => [...container.querySelectorAll<HTMLInputElement>('input[type="date"]')];

  it('검사에 실패하면 주소를 바꾸지 않고 안내하며, 날짜를 고치면 안내를 지운다', async () => {
    await render(<PeriodPicker period={A} today={TODAY} />);
    const [from, to] = dateInputs() as [HTMLInputElement, HTMLInputElement];
    await typeDate(from, '2026-11-20');
    await typeDate(to, '2026-11-10');
    await click(buttonNamed('조회'));
    expect(push).not.toHaveBeenCalled();
    expect(text()).toContain(PERIOD_ERROR_TEXT.inverted);
    expect(from.getAttribute('aria-invalid')).toBe('true');
    expect(to.getAttribute('aria-invalid')).toBe('true');

    await typeDate(to, '2026-11-30');
    expect(text()).not.toContain(PERIOD_ERROR_TEXT.inverted);
    expect(to.getAttribute('aria-invalid')).toBeNull();
    await click(buttonNamed('조회'));
    expect(push).not.toHaveBeenCalled();
    expect(text()).toContain(PERIOD_ERROR_TEXT.future);

    await typeDate(to, '2026-11-25');
    await click(buttonNamed('조회'));
    expect(push).toHaveBeenCalledWith('/analytics?from=2026-11-20&to=2026-11-25', {
      scroll: false,
    });
  });

  it('빠른 선택은 그 기간의 주소로 간다', async () => {
    await render(<PeriodPicker period={A} today={TODAY} />);
    await click(buttonNamed('최근 7일'));
    await click(buttonNamed('최근 30일'));
    await click(buttonNamed('지난 달'));
    expect(push.mock.calls.map(([href]) => href)).toEqual([
      '/analytics?from=2026-11-23&to=2026-11-29',
      '/analytics?from=2026-10-31&to=2026-11-29',
      '/analytics?from=2026-10-01&to=2026-10-31',
    ]);
  });

  it('현재 기간을 다시 선택하면 잘못된 입력을 되돌리고 날짜 안내와 초점을 유지한다', async () => {
    loads.loadTopProducts.mockResolvedValue(top('42'));
    await render(page(A));
    const [from, to] = dateInputs() as [HTMLInputElement, HTMLInputElement];
    const hintId = from.getAttribute('aria-describedby')!;
    expect(document.getElementById(hintId)?.textContent).toContain('한국 날짜');
    await typeDate(to, '2026-11-10');
    await typeDate(from, '2026-11-20');
    await click(buttonNamed('조회'));
    expect(text()).toContain(PERIOD_ERROR_TEXT.inverted);
    expect(to.getAttribute('aria-describedby')?.split(' ')).toHaveLength(2);

    const activeRange = buttonNamed('이번 달');
    activeRange.focus();
    await click(activeRange);
    expect(document.activeElement).toBe(activeRange);
    expect(from.value).toBe(A.from);
    expect(to.value).toBe(A.to);
    expect(to.getAttribute('aria-describedby')).toBe(hintId);
    expect(text()).not.toContain(PERIOD_ERROR_TEXT.inverted);
    expect(push).toHaveBeenCalledWith('/analytics?from=2026-11-01&to=2026-11-29', {
      scroll: false,
    });
  });

  it('다른 기간이 적용되기 전에 현재 기간을 고르면 마지막 선택도 주소로 보낸다', async () => {
    await render(<PeriodPicker period={A} today={TODAY} />);
    await click(buttonNamed('최근 7일'));
    await click(buttonNamed('이번 달'));
    expect(push.mock.calls).toEqual([
      ['/analytics?from=2026-11-23&to=2026-11-29', { scroll: false }],
      ['/analytics?from=2026-11-01&to=2026-11-29', { scroll: false }],
    ]);
  });

  it('적용 기간 변경과 이전 주소 복원에도 같은 기간 컨트롤에 초점이 남는다', async () => {
    loads.loadTopProducts.mockResolvedValue(top('42'));
    await render(page(A));
    const preset = buttonNamed('최근 7일');
    preset.focus();
    await click(preset);
    expect(push).toHaveBeenCalledWith('/analytics?from=2026-11-23&to=2026-11-29', {
      scroll: false,
    });
    await render(page(B));
    expect(document.activeElement).toBe(preset);
    expect(preset.getAttribute('aria-pressed')).toBe('true');
    expect(dateInputs().map(({ value }) => value)).toEqual([B.from, B.to]);
    expect(
      container.querySelector('section[aria-label="기간"] [role="status"]')?.textContent,
    ).toContain('2026년 11월 23일');

    const [from] = dateInputs() as [HTMLInputElement];
    from.focus();
    await render(page(A));
    expect(document.activeElement).toBe(from);
    expect(preset.getAttribute('aria-pressed')).toBe('false');
    expect(dateInputs().map(({ value }) => value)).toEqual([A.from, A.to]);
  });

  it('같은 기간에 맞는 빠른 선택은 모두 눌림이다(7일의 이번 달 = 최근 7일)', async () => {
    await render(
      <PeriodPicker period={{ from: '2026-11-01', to: '2026-11-07' }} today="2026-11-07" />,
    );
    const pressed = (name: string) => buttonNamed(name).getAttribute('aria-pressed');
    expect(pressed('최근 7일')).toBe('true');
    expect(pressed('이번 달')).toBe('true');
    expect(pressed('최근 30일')).toBe('false');
    expect(pressed('지난 달')).toBe('false');
  });
});

describe('DailyViewsChart 상호작용', () => {
  const DAYS = fillDailyViews({ from: '2026-11-01', to: '2026-11-07' }, [
    { day: '2026-11-02', views: 4 },
    { day: '2026-11-05', views: 3 },
  ]);
  function Chart() {
    const [table, setTable] = useState(false);
    return <DailyViewsChart days={DAYS} label="치마" table={table} onTableChange={setTable} />;
  }
  const live = () => container.querySelector('[aria-live]')?.textContent;
  const group = () => container.querySelector<HTMLElement>('[role="group"]')!;
  const key = (name: string) =>
    act(async () => {
      group().dispatchEvent(new KeyboardEvent('keydown', { key: name, bubbles: true }));
    });
  const pointer = (
    target: EventTarget,
    type: string,
    pointerType: string,
    relatedTarget: EventTarget | null = null,
  ) =>
    act(async () => {
      const event = new Event(type, { bubbles: true });
      Object.defineProperties(event, {
        pointerType: { value: pointerType },
        relatedTarget: { value: relatedTarget },
      });
      target.dispatchEvent(event);
    });
  const hits = () => [...container.querySelectorAll('[data-hit]')];

  it('포커스하면 마지막 날, ← → · Home · End 로 옮기며 live 문구로 읽고, 포커스가 나가면 닫는다', async () => {
    await render(<Chart />);
    await act(async () => group().focus());
    expect(live()).toBe('11월 7일 · 0회');
    await key('ArrowLeft');
    expect(live()).toBe('11월 6일 · 0회');
    await key('Home');
    expect(live()).toBe('11월 1일 · 0회');
    await key('ArrowLeft');
    expect(live()).toBe('11월 1일 · 0회');
    await key('ArrowRight');
    expect(live()).toBe('11월 2일 · 4회');
    await key('End');
    expect(live()).toBe('11월 7일 · 0회');
    await key('ArrowRight');
    expect(live()).toBe('11월 7일 · 0회');
    await act(async () => group().blur());
    expect(live()).toBe('');
  });

  it('마우스는 올리면 보이고 벗어나면 닫는다', async () => {
    await render(<Chart />);
    await pointer(hits()[4]!, 'pointerover', 'mouse', document.body);
    expect(live()).toBe('11월 5일 · 3회');
    await pointer(hits()[4]!, 'pointerout', 'mouse', document.body);
    expect(live()).toBe('');
  });

  it('터치로 누른 말풍선은 손을 떼도 남고, 차트 밖을 누르면 닫는다', async () => {
    await render(<Chart />);
    await pointer(hits()[1]!, 'pointerdown', 'touch');
    expect(live()).toBe('11월 2일 · 4회');
    await pointer(hits()[1]!, 'pointerout', 'touch', document.body);
    expect(live()).toBe('11월 2일 · 4회');
    await pointer(hits()[4]!, 'pointerdown', 'touch');
    expect(live()).toBe('11월 5일 · 3회');
    await pointer(document.body, 'pointerdown', 'touch');
    expect(live()).toBe('');
  });
});
