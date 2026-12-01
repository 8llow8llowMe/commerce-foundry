import type { DisplaySectionAdmin, DisplaySectionList, DisplaySectionRequest } from './types';

export const FIRST_PUBLICATION_CONFIRM =
  '저장하면 기본 메인 화면 전체가 지금 노출하는 섹션으로 바뀝니다. 저장할까요?';
export const PUBLICATION_CHECK_FAILED =
  '현재 메인 전시 상태를 확인하지 못했습니다. 잠시 후 다시 저장해 주세요.';
export const PUBLICATION_TARGET_CHANGED =
  '다른 곳에서 이 섹션을 변경했습니다. 편집을 닫고 최신 섹션을 확인해 주세요.';

export type PublicationCheck =
  { kind: 'proceed' | 'cancelled' } | { kind: 'blocked'; message: string };

function hasCodeName(value: unknown): boolean {
  return (
    value !== null &&
    typeof value === 'object' &&
    'code' in value &&
    typeof value.code === 'string' &&
    'name' in value &&
    typeof value.name === 'string'
  );
}

/** 섹션 목록을 상태로 쓰기 전에 행의 필수 구조를 확인한다. */
export function isDisplaySectionList(value: unknown): value is DisplaySectionList {
  if (value === null || typeof value !== 'object' || !('sections' in value)) return false;
  const { sections } = value;
  return (
    Array.isArray(sections) &&
    sections.every(
      (section) =>
        section !== null &&
        typeof section === 'object' &&
        typeof section.sectionId === 'string' &&
        hasCodeName(section.sectionType) &&
        hasCodeName(section.liveStatus) &&
        Array.isArray(section.items) &&
        section.items.every((item: { itemType?: unknown } | null) => hasCodeName(item?.itemType)),
    )
  );
}

/** 스토리의 제목·본문·미디어가 비어 있으면 고객 메인이 해당 섹션을 건너뛴다. */
function emptyStory(
  type: string | undefined,
  title: string | null,
  body: string | null,
  hasMedia: boolean,
): boolean {
  return type === 'STORY' && !title && !body && !hasMedia;
}

export function savedMainMode(
  sections: readonly DisplaySectionAdmin[],
): 'custom' | 'default' | 'unknown' {
  let mode: 'default' | 'unknown' = 'default';
  for (const section of sections) {
    const status = section?.liveStatus?.code;
    if (status === 'LIVE') {
      if (
        !emptyStory(
          section.sectionType?.code,
          section.title,
          section.body,
          section.items.some((item) => item.itemType.code === 'MEDIA' && item.media !== null),
        )
      ) {
        return 'custom';
      }
    } else if (status !== 'HIDDEN' && status !== 'SCHEDULED' && status !== 'ENDED') {
      mode = 'unknown';
    }
  }
  return mode;
}

/** 검증을 끝낸 요청의 노출 기간을 본다. 시작 시각을 포함하고 종료 시각을 제외한다. */
export function isLiveRequest(request: DisplaySectionRequest, now = Date.now()): boolean {
  const { visible, startAt, endAt, sectionType, title, body, items } = request;
  return (
    visible &&
    (startAt === null || Date.parse(startAt) <= now) &&
    (endAt === null || now < Date.parse(endAt)) &&
    !emptyStory(
      sectionType,
      title,
      body,
      items.some((item) => item.itemType === 'MEDIA'),
    )
  );
}
