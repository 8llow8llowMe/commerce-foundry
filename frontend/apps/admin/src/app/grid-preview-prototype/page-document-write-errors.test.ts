import { ApiError } from '@cf/api-client';
import { expect, it } from 'vitest';
import {
  PAGE_DOCUMENT_ASSET_REFERENCE,
  PAGE_DOCUMENT_SCHEMA_CLOSED,
  PAGE_DOCUMENT_STRUCTURE,
  PAGE_DOCUMENT_WRITE_REJECTIONS,
  pageDocumentWriteRejection,
} from '@/app/grid-preview-prototype/page-document-write-errors';

const rejected = (code: string | null, status = 400) =>
  new ApiError('server', status, code, '서버 원문');

it.each(['저장', '게시', '복원'] as const)(
  '%s의 확정 거절 세 코드는 각자의 안내를 고른다',
  (action) => {
    const messages = PAGE_DOCUMENT_WRITE_REJECTIONS[action];
    expect(pageDocumentWriteRejection(rejected(PAGE_DOCUMENT_STRUCTURE), action)).toBe(
      messages[PAGE_DOCUMENT_STRUCTURE],
    );
    expect(pageDocumentWriteRejection(rejected(PAGE_DOCUMENT_SCHEMA_CLOSED), action)).toBe(
      messages[PAGE_DOCUMENT_SCHEMA_CLOSED],
    );
    expect(pageDocumentWriteRejection(rejected(PAGE_DOCUMENT_ASSET_REFERENCE), action)).toBe(
      messages[PAGE_DOCUMENT_ASSET_REFERENCE],
    );
    expect(new Set(Object.values(messages)).size).toBe(3);
  },
);

it('구조·자산 오류는 이 화면에서 할 수 있는 게시본 복원을, 게이트는 스키마 1 게시본 경로를 안내한다', () => {
  const save = PAGE_DOCUMENT_WRITE_REJECTIONS.저장;
  for (const action of ['저장', '게시'] as const) {
    const messages = PAGE_DOCUMENT_WRITE_REJECTIONS[action];
    expect(messages[PAGE_DOCUMENT_STRUCTURE]).toContain('게시 이력에서 다른 게시본을 복원');
    expect(messages[PAGE_DOCUMENT_ASSET_REFERENCE]).toContain('게시 이력에서 다른 게시본을 복원');
  }
  expect(save[PAGE_DOCUMENT_SCHEMA_CLOSED]).toContain('스키마 1 게시본을 복원해 다시 게시');
  // 이미지 편집 전이라 할 수 없는 행동(다시 올리기)은 권하지 않는다
  for (const action of ['저장', '게시', '복원'] as const) {
    for (const message of Object.values(PAGE_DOCUMENT_WRITE_REJECTIONS[action])) {
      expect(message).not.toContain('다시 올려');
    }
  }
  for (const message of Object.values(save)) expect(message).toContain('편집 내용은 그대로');
  for (const action of ['게시', '복원'] as const) {
    for (const message of Object.values(PAGE_DOCUMENT_WRITE_REJECTIONS[action])) {
      expect(message).toContain('공개본은 그대로');
    }
  }
});

it.each([
  ['106 상품 참조', rejected('PAGE_DOCUMENT_106')],
  ['다른 상태의 105', rejected(PAGE_DOCUMENT_SCHEMA_CLOSED, 502)],
  ['코드 없는 400', rejected(null)],
  ['409 충돌', rejected('PAGE_DOCUMENT_021', 409)],
  ['ApiError가 아닌 예외', new Error(PAGE_DOCUMENT_STRUCTURE)],
])('%s는 기존 처리에 맡긴다', (_reason, cause) => {
  expect(pageDocumentWriteRejection(cause, '저장')).toBeNull();
});
