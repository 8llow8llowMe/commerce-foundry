import { describe, expect, it } from 'vitest';
import type { ImageViews } from './contract';
import {
  checkImage,
  imageFailed,
  imageLoaded,
  mergeViews,
  nextDeadline,
  reissueCount,
  sameSelection,
  selectedShas,
  type Review,
} from './review';

const START = 1_000_000;
const views = (issue: number, shas = ['a', 'b', 'c'], expiresAt = START + 600_000): ImageViews => ({
  expiresAt,
  images: shas.map((sha) => ({ sha, url: `https://staging.example.test/${sha}?issue=${issue}` })),
});
const opened = () => mergeViews(null, views(1), START);
const load = (review: Review, ...shas: string[]) =>
  shas.reduce((current, sha) => imageLoaded(current, sha, current.generation, 100), review);
const deadlines = (review: Review) => review.items.map((item) => item.deadline - START);
const urls = (review: Review) => review.items.map((item) => item.url?.split('issue=')[1] ?? null);

describe('마감', () => {
  it('요청 시작 + 60초와 서버 만료 가운데 이른 시각이다', () => {
    expect(deadlines(opened())).toEqual([60_000, 60_000, 60_000]);
    expect(deadlines(mergeViews(null, views(1, ['a'], START + 5_000), START))).toEqual([5_000]);
    expect(deadlines(mergeViews(null, views(1, ['a'], START - 5_000), START))).toEqual([-5_000]);
  });

  it('이미지를 잇달아 불러와도 밀리지 않는다', () => {
    expect(deadlines(load(opened(), 'a', 'b', 'c'))).toEqual([60_000, 60_000, 60_000]);
  });

  it('다른 이미지를 다시 발급해도 이전 주소로 불러오는 이미지의 마감은 그대로다', () => {
    const review = mergeViews(imageFailed(opened(), 'b', 1), views(2), START + 40_000);
    expect(deadlines(review)).toEqual([60_000, 100_000, 60_000]);
    expect(reissueCount(review, START + 59_999)).toBe(0);
    expect(reissueCount(review, START + 60_000)).toBe(2);
    expect(reissueCount(review, START + 100_000)).toBe(3);
  });

  it('다음 마감은 불러오는 중이고 아직 지나지 않은 것 가운데 가장 이른 시각이다', () => {
    const review = mergeViews(imageFailed(opened(), 'b', 1), views(2), START + 40_000);
    expect(nextDeadline(review, START + 40_000)).toBe(START + 60_000);
    expect(nextDeadline(review, START + 60_000)).toBe(START + 100_000);
    expect(nextDeadline(review, START + 100_000)).toBeNull();
    expect(nextDeadline(load(opened(), 'a', 'b', 'c'), START)).toBeNull();
  });
});

describe('다시 발급', () => {
  it('마감 전에는 실패한 이미지만, 마감 뒤에는 불러오는 중인 이미지까지 바꾼다', () => {
    let review = load(opened(), 'a');
    review = checkImage(review, 'a', 1, true);
    review = imageFailed(review, 'b', 1);
    expect(reissueCount(review, START + 59_999)).toBe(1);
    expect(reissueCount(review, START + 60_000)).toBe(2);

    const early = mergeViews(review, views(2), START + 59_999);
    expect(urls(early)).toEqual(['1', '2', '1']);
    expect(early.items[0]).toBe(review.items[0]);
    expect(early.items[2]).toBe(review.items[2]);
    expect(early.items[1]).toMatchObject({ state: 'loading', generation: 2, checked: false });

    const late = mergeViews(review, views(2), START + 60_000);
    expect(urls(late)).toEqual(['1', '2', '2']);
    expect(late.items[0]).toBe(review.items[0]);
    expect(deadlines(late)).toEqual([60_000, 120_000, 120_000]);
  });

  it('모두 불러왔으면 마감이 지나도 다시 발급할 것이 없다', () => {
    expect(reissueCount(load(opened(), 'a', 'b', 'c'), START + 60_000)).toBe(0);
  });

  it.each([[['a', 'c', 'b']], [['a', 'b']], [['a', 'b', 'd']]])(
    '이미지 목록이 %j 로 달라지면 확인 표시까지 버린다',
    (shas) => {
      const review = checkImage(load(opened(), 'a', 'b', 'c'), 'a', 1, true);
      const next = mergeViews(review, views(2, shas), START + 1);
      expect(next.items.map((item) => item.sha)).toEqual(shas);
      for (const item of next.items) {
        expect(item).toMatchObject({ state: 'loading', checked: false, generation: 2 });
      }
    },
  );
});

describe('이미지 이벤트', () => {
  it('실패하면 주소와 확인 표시를 버린다. 불러온 뒤의 실패도 같다', () => {
    const review = checkImage(load(opened(), 'a'), 'a', 1, true);
    expect(imageFailed(review, 'a', 1).items[0]).toMatchObject({
      state: 'failed',
      url: null,
      checked: false,
    });
  });

  it('크기가 없는 이미지는 불러온 것으로 보지 않는다', () => {
    expect(imageLoaded(opened(), 'a', 1, 0).items[0]?.state).toBe('failed');
  });

  it('이전 주소에서 늦게 온 이벤트는 버린다', () => {
    const review = mergeViews(imageFailed(opened(), 'a', 1), views(2), START + 1);
    expect(imageLoaded(review, 'a', 1, 100)).toBe(review);
    expect(imageFailed(review, 'a', 1)).toBe(review);
  });

  it('불러오기 전에는 확인 표시를 할 수 없다', () => {
    const review = opened();
    expect(checkImage(review, 'a', 1, true)).toBe(review);
  });
});

describe('고르기', () => {
  const pick = (review: Review, ...shas: string[]) =>
    shas.reduce((current, sha) => checkImage(current, sha, current.generation, true), review);

  it('불러와서 체크한 이미지만 화면 순서로 고른다', () => {
    let review = pick(load(opened(), 'a', 'c'), 'c', 'b', 'a');
    expect(selectedShas(review)).toEqual(['a', 'c']);
    review = imageFailed(review, 'a', 1);
    expect(selectedShas(review)).toEqual(['c']);
    expect(selectedShas(checkImage(review, 'c', 1, false))).toEqual([]);
    expect(selectedShas(null)).toEqual([]);
  });

  it('선택은 순서와 고르지 않은 이미지의 변화를 빼고 비교한다', () => {
    const review = pick(load(opened(), 'a', 'b'), 'a', 'b');
    expect(sameSelection(review, ['b', 'a'])).toBe(true);
    expect(sameSelection(load(review, 'c'), ['a', 'b'])).toBe(true);
    expect(sameSelection(imageFailed(review, 'c', 1), ['a', 'b'])).toBe(true);
    for (const shas of [['a'], ['a', 'c'], ['a', 'b', 'c']]) {
      expect(sameSelection(review, shas)).toBe(false);
    }
  });

  it('빈 목록이나 없는 목록은 어떤 선택과도 같지 않다', () => {
    for (const review of [null, opened()]) {
      expect(sameSelection(review, [])).toBe(false);
      expect(sameSelection(review, undefined)).toBe(false);
    }
  });
});
