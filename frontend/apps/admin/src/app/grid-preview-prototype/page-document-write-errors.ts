import { ApiError } from '@cf/api-client';

// 페이지 문서 쓰기(초안 저장·게시·복원)를 서버가 입력 오류로 확정 거절한 경우의 안내(#75).
// 어드민은 문구 사전이 없어 한국어 상수를 여기 모은다. 서버 계약은 `backend/docs/page-document-guide.md`의
// 문서 스키마 2와 스키마 2 쓰기 게이트 절이다.
// 이미지 편집(FE-2)은 `ADMIN_PAGE_IMAGE_BLOCK_ENABLED` 플래그로 켠다. 꺼져 있으면 이미지 문제를 이 화면에서 고칠 수 없어
// 지금 할 수 있는 게시본 복원만 권하고, 켜져 있으면 저장·게시의 104·112에 대체 텍스트·장식 여부 확인과 이미지 다시 올리기를 권한다.
// 복원 거절은 고른 게시본의 문제라 플래그와 무관하게 다른 게시본을 고르게 한다.
// 이 거절은 영속 변경이 없다고 확정된 400이라 "결과 모름"으로 다루지 않는다. 편집기는 열린 상태와 입력을 그대로 둔다.

export type PageDocumentWriteAction = '저장' | '게시' | '복원';

/** 문서 구조(이미지 장식 여부·대체 텍스트 포함) */
export const PAGE_DOCUMENT_STRUCTURE = 'PAGE_DOCUMENT_104';
/** 스키마 2 쓰기 게이트가 닫혀 있음 */
export const PAGE_DOCUMENT_SCHEMA_CLOSED = 'PAGE_DOCUMENT_105';
/** 이미지 자산 참조(없거나 다른 페이지의 자산) */
export const PAGE_DOCUMENT_ASSET_REFERENCE = 'PAGE_DOCUMENT_112';

type RejectionCode =
  | typeof PAGE_DOCUMENT_STRUCTURE
  | typeof PAGE_DOCUMENT_SCHEMA_CLOSED
  | typeof PAGE_DOCUMENT_ASSET_REFERENCE;

const KEPT = '편집 내용은 그대로 두었습니다.';
const PUBLIC_KEPT = '공개본은 그대로입니다.';

export const PAGE_DOCUMENT_WRITE_REJECTIONS = {
  저장: {
    [PAGE_DOCUMENT_STRUCTURE]: `문서 구조가 저장 규칙에 맞지 않아 저장하지 못했습니다. ${KEPT} 이미지의 장식 여부·대체 텍스트처럼 이 화면에서 고칠 수 없는 항목일 수 있습니다. 게시 이력에서 다른 게시본을 복원해 주세요.`,
    [PAGE_DOCUMENT_SCHEMA_CLOSED]: `이미지가 들어가는 문서(스키마 2)의 쓰기가 아직 열려 있지 않아 저장하지 못했습니다. ${KEPT} 쓰기가 열린 뒤 다시 저장하거나, 게시 이력에서 스키마 1 게시본을 복원해 다시 게시해 주세요.`,
    [PAGE_DOCUMENT_ASSET_REFERENCE]: `문서의 이미지를 이 페이지에서 찾을 수 없어 저장하지 못했습니다. ${KEPT} 이 화면에서는 이미지를 바꿀 수 없으니 게시 이력에서 다른 게시본을 복원해 주세요.`,
  },
  게시: {
    [PAGE_DOCUMENT_STRUCTURE]: `저장된 문서 구조가 게시 규칙에 맞지 않아 게시하지 못했습니다. ${PUBLIC_KEPT} 이미지의 장식 여부·대체 텍스트처럼 이 화면에서 고칠 수 없는 항목일 수 있습니다. 게시 이력에서 다른 게시본을 복원해 주세요.`,
    [PAGE_DOCUMENT_SCHEMA_CLOSED]: `이미지가 들어가는 문서(스키마 2)의 게시가 아직 열려 있지 않아 게시하지 못했습니다. ${PUBLIC_KEPT} 쓰기가 열린 뒤 다시 게시하거나, 게시 이력에서 스키마 1 게시본을 복원해 다시 게시해 주세요.`,
    [PAGE_DOCUMENT_ASSET_REFERENCE]: `문서의 이미지를 이 페이지에서 찾을 수 없어 게시하지 못했습니다. ${PUBLIC_KEPT} 이 화면에서는 이미지를 바꿀 수 없으니 게시 이력에서 다른 게시본을 복원해 주세요.`,
  },
  복원: {
    [PAGE_DOCUMENT_STRUCTURE]: `선택한 게시본의 문서 구조가 지금의 저장 규칙에 맞지 않아 복원하지 못했습니다. 다른 게시본을 골라 주세요. 현재 초안과 ${PUBLIC_KEPT}`,
    [PAGE_DOCUMENT_SCHEMA_CLOSED]: `선택한 게시본은 이미지가 들어가는 문서(스키마 2)라 지금은 복원할 수 없습니다. 현재 초안과 ${PUBLIC_KEPT} 스키마 1 게시본을 복원해 다시 게시하거나, 쓰기가 열린 뒤 다시 복원해 주세요.`,
    [PAGE_DOCUMENT_ASSET_REFERENCE]: `선택한 게시본의 이미지를 이 페이지에서 찾을 수 없어 복원하지 못했습니다. 다른 게시본을 골라 주세요. 현재 초안과 ${PUBLIC_KEPT}`,
  },
} as const satisfies Record<PageDocumentWriteAction, Record<RejectionCode, string>>;

/** 이미지 편집이 켜졌을 때 저장·게시의 104·112 안내. 그 밖(105, 복원)은 위 표와 같다 */
export const PAGE_DOCUMENT_IMAGE_EDIT_REJECTIONS = {
  저장: {
    [PAGE_DOCUMENT_STRUCTURE]: `문서 구조가 저장 규칙에 맞지 않아 저장하지 못했습니다. ${KEPT} 이미지 블록의 장식 이미지 여부와 국문·영문 대체 텍스트를 확인한 뒤 다시 저장해 주세요.`,
    [PAGE_DOCUMENT_ASSET_REFERENCE]: `문서의 이미지를 이 페이지에서 찾을 수 없어 저장하지 못했습니다. ${KEPT} 해당 이미지 블록에서 이미지를 다시 올린 뒤 저장해 주세요.`,
  },
  게시: {
    [PAGE_DOCUMENT_STRUCTURE]: `저장된 문서 구조가 게시 규칙에 맞지 않아 게시하지 못했습니다. ${PUBLIC_KEPT} 이미지 블록의 장식 이미지 여부와 국문·영문 대체 텍스트를 확인해 초안을 다시 저장한 뒤 게시해 주세요.`,
    [PAGE_DOCUMENT_ASSET_REFERENCE]: `문서의 이미지를 이 페이지에서 찾을 수 없어 게시하지 못했습니다. ${PUBLIC_KEPT} 해당 이미지 블록에서 이미지를 다시 올려 초안을 저장한 뒤 게시해 주세요.`,
  },
} as const satisfies Record<
  Exclude<PageDocumentWriteAction, '복원'>,
  Record<typeof PAGE_DOCUMENT_STRUCTURE | typeof PAGE_DOCUMENT_ASSET_REFERENCE, string>
>;

function isRejectionCode(code: string | null): code is RejectionCode {
  return (
    code === PAGE_DOCUMENT_STRUCTURE ||
    code === PAGE_DOCUMENT_SCHEMA_CLOSED ||
    code === PAGE_DOCUMENT_ASSET_REFERENCE
  );
}

/**
 * 서버가 확정 거절한 400 `PAGE_DOCUMENT_104`·`105`·`112`면 해당 안내를, 그 밖이면 null을 돌려준다.
 * 상태 코드가 400이 아니면(앞단 프록시가 바꾼 응답 등) 결과를 확정할 수 없으므로 null이다.
 * `imageEditing`은 이 화면에서 이미지를 고칠 수 있는지(플래그가 켜진 실제 페이지)다.
 */
export function pageDocumentWriteRejection(
  cause: unknown,
  action: PageDocumentWriteAction,
  imageEditing = false,
): string | null {
  if (!(cause instanceof ApiError) || cause.status !== 400 || !isRejectionCode(cause.code)) {
    return null;
  }
  const { code } = cause;
  if (imageEditing && action !== '복원' && code !== PAGE_DOCUMENT_SCHEMA_CLOSED) {
    return PAGE_DOCUMENT_IMAGE_EDIT_REJECTIONS[action][code];
  }
  return PAGE_DOCUMENT_WRITE_REJECTIONS[action][code];
}
