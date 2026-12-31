import type { ImageViews } from './contract';

/** 주소 계약의 최대 수명. 서버가 더 긴 시각을 줘도 이보다 오래 믿지 않는다 */
const VIEW_TTL_MS = 60_000;

/**
 * 이미지 한 장. 불러온 이미지는 주소가 만료돼도 그대로 둔다 — 응답이 `no-store` 라 다시 그리면 만료된 주소로 다시 요청해 깨진다.
 * 불러오지 못한 이미지의 주소는 바로 버린다.
 */
export type ReviewItem = {
  sha: string;
  generation: number;
  /** 이 이미지의 주소를 쓸 수 있는 마지막 시각(ms). 다른 이미지를 다시 발급해도 밀리지 않는다 */
  deadline: number;
  checked: boolean;
} & ({ state: 'loading' | 'loaded'; url: string } | { state: 'failed'; url: null });

export type Review = {
  /** 발급한 횟수. 이전 주소에서 늦게 온 이벤트를 버리는 데 쓴다 */
  generation: number;
  items: ReviewItem[];
};

function openReview(views: ImageViews, startedAt: number, generation: number): Review {
  const deadline = Math.min(startedAt + VIEW_TTL_MS, views.expiresAt);
  return {
    generation,
    items: views.images.map(({ sha, url }) => ({
      sha,
      url,
      generation,
      deadline,
      checked: false,
      state: 'loading',
    })),
  };
}

/**
 * 발급 응답을 화면 상태에 합친다. 다시 발급이면 못 불러온 이미지만 새 주소로 바꾼다.
 * 이미지 목록이 처음과 다르면 확인 표시까지 버리고 처음부터 본다.
 *
 * @param startedAt 발급을 요청한 시각
 */
export function mergeViews(review: Review | null, views: ImageViews, startedAt: number): Review {
  const next = openReview(views, startedAt, (review?.generation ?? 0) + 1);
  if (
    !review ||
    review.items.length !== next.items.length ||
    review.items.some(({ sha }, index) => sha !== next.items[index]?.sha)
  ) {
    return next;
  }
  return {
    ...next,
    items: next.items.map((fresh, index) => {
      const item = review.items[index]!;
      return needsNewUrl(item, startedAt) ? fresh : item;
    }),
  };
}

function needsNewUrl(item: ReviewItem, now: number): boolean {
  return item.state === 'failed' || (item.state === 'loading' && now >= item.deadline);
}

/** 다시 발급할 이미지 수. 0 이면 다시 발급하지 않는다 */
export function reissueCount(review: Review, now: number): number {
  return review.items.filter((item) => needsNewUrl(item, now)).length;
}

/** 불러오는 중인 이미지에 남은 가장 이른 마감. 없으면 null */
export function nextDeadline(review: Review, now: number): number | null {
  const left = review.items
    .filter((item) => item.state === 'loading' && item.deadline > now)
    .map((item) => item.deadline);
  return left.length > 0 ? Math.min(...left) : null;
}

function changeItem(
  review: Review,
  sha: string,
  generation: number,
  change: (item: ReviewItem) => ReviewItem,
): Review {
  const item = review.items.find((each) => each.sha === sha && each.generation === generation);
  if (!item) return review;
  const changed = change(item);
  if (changed === item) return review;
  return { ...review, items: review.items.map((each) => (each === item ? changed : each)) };
}

export function imageLoaded(
  review: Review,
  sha: string,
  generation: number,
  naturalWidth: number,
): Review {
  if (naturalWidth <= 0) return imageFailed(review, sha, generation);
  return changeItem(review, sha, generation, (item) =>
    item.state === 'loading' ? { ...item, state: 'loaded' } : item,
  );
}

export function imageFailed(review: Review, sha: string, generation: number): Review {
  return changeItem(review, sha, generation, (item) =>
    item.state === 'failed' ? item : { ...item, state: 'failed', url: null, checked: false },
  );
}

export function checkImage(
  review: Review,
  sha: string,
  generation: number,
  checked: boolean,
): Review {
  return changeItem(review, sha, generation, (item) =>
    item.state === 'loaded' ? { ...item, checked } : item,
  );
}

/** 반영할 이미지의 해시. 화면 순서이고, 불러와서 체크한 것만 든다 */
export function selectedShas(review: Review | null): string[] {
  return (review?.items ?? [])
    .filter((item) => item.state === 'loaded' && item.checked)
    .map((item) => item.sha);
}

/** 지금 고른 이미지가 `shas` 와 같은가(순서는 보지 않는다). 빈 목록은 어떤 선택과도 같지 않다 */
export function sameSelection(review: Review | null, shas: readonly string[] | undefined): boolean {
  if (!shas?.length) return false;
  const selected = selectedShas(review);
  return selected.length === shas.length && selected.every((sha) => shas.includes(sha));
}
