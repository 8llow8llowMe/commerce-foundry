import { beforeEach, describe, expect, it, vi } from 'vitest';

type Signal = typeof import('./merge-signal');
let signal: Signal;

beforeEach(async () => {
  // 모듈 상태(완료 횟수 · 진행 중 병합)를 시험마다 새로 시작한다
  vi.resetModules();
  signal = await import('./merge-signal');
});

function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (cause: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

describe('병합 완료 횟수', () => {
  it('완료를 알리면 횟수가 오르고 구독자가 불린다', () => {
    const listener = vi.fn();
    signal.subscribeCartMerged(listener);
    signal.markCartMerged();
    expect(signal.cartMergedCount()).toBe(1);
    expect(listener).toHaveBeenCalledTimes(1);
  });

  it('장바구니 화면이 뜨기 전에 끝난 병합도 마운트 때 읽힌다 — 가입 화면에서 병합이 끝난 경우(#876)', () => {
    signal.markCartMerged();
    const lateListener = vi.fn();
    signal.subscribeCartMerged(lateListener);
    expect(signal.cartMergedCount()).toBe(1);
    expect(lateListener).not.toHaveBeenCalled();
  });

  it('구독을 끊으면 더 불리지 않고, 서버 렌더 스냅숏은 0 이다', () => {
    const listener = vi.fn();
    const unsubscribe = signal.subscribeCartMerged(listener);
    unsubscribe();
    signal.markCartMerged();
    expect(listener).not.toHaveBeenCalled();
    expect(signal.serverCartMergedCount()).toBe(0);
  });
});

describe('afterCartMerge — 회원 장바구니는 진행 중인 병합이 끝난 뒤 읽는다', () => {
  it('진행 중인 병합이 없으면 바로 읽는다', async () => {
    const read = vi.fn().mockResolvedValue('cart');
    await expect(signal.afterCartMerge(read)).resolves.toBe('cart');
    expect(read).toHaveBeenCalledTimes(1);
  });

  it('가입 직후 병합이 진행 중이면 끝날 때까지 읽지 않는다 — 빈 장바구니를 읽지 않게(#876)', async () => {
    const merge = deferred<string>();
    void signal.trackCartMerge(merge.promise);
    const read = vi.fn().mockResolvedValue('merged cart');

    const reading = signal.afterCartMerge(read);
    await Promise.resolve();
    expect(read).not.toHaveBeenCalled();

    merge.resolve('merged');
    await expect(reading).resolves.toBe('merged cart');
    expect(read).toHaveBeenCalledTimes(1);
  });

  it('병합이 실패해도 끝난 뒤 읽는다', async () => {
    const merge = deferred<string>();
    signal.trackCartMerge(merge.promise).catch(() => {});
    const read = vi.fn().mockResolvedValue('cart');

    const reading = signal.afterCartMerge(read);
    merge.reject(new Error('network'));
    await expect(reading).resolves.toBe('cart');
  });

  it('끝난 병합은 진행 중에서 빠져 다음 읽기를 막지 않는다', async () => {
    const merge = deferred<string>();
    void signal.trackCartMerge(merge.promise);
    merge.resolve('merged');
    await merge.promise;
    await Promise.resolve();

    const read = vi.fn().mockResolvedValue('cart');
    const reading = signal.afterCartMerge(read);
    expect(read).toHaveBeenCalledTimes(1);
    await reading;
  });

  it('trackCartMerge 는 받은 병합 결과를 그대로 돌려준다', async () => {
    await expect(signal.trackCartMerge(Promise.resolve('result'))).resolves.toBe('result');
  });
});
