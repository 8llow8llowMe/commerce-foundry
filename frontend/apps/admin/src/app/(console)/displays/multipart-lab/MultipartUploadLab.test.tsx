import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import type { MultipartSession } from '@/lib/upload/multipart-upload';
import { MultipartUploadStatus } from './MultipartUploadLab';

const uploaded: MultipartSession = {
  sessionId: 'e8710a16-d024-434c-988c-8f51088aff58',
  status: 'UPLOADED',
  contentType: 'image/png',
  contentLength: 512,
  partSize: 33_554_432,
  partCount: 1,
  expiresAt: '2027-01-01T00:00:00Z',
};

describe('멀티파트 검사 상태', () => {
  it.each([
    ['READY', '검사 통과 (READY)'],
    ['REJECTED', '검사 거부 (REJECTED)'],
    [null, '검사 결과 미확인'],
  ] as const)('격리 완료 세션의 검사 결과 %s를 표시한다', (scanStatus, label) => {
    const html = renderToStaticMarkup(
      <MultipartUploadStatus session={{ ...uploaded, scanStatus }} />,
    );

    expect(html).toContain('비공개 격리 완료');
    expect(html).toContain(label);
  });

  it('이전 응답에 검사 결과 필드가 없으면 미확인으로 표시한다', () => {
    const html = renderToStaticMarkup(<MultipartUploadStatus session={uploaded} />);

    expect(html).toContain('검사 결과 미확인');
    expect(html).not.toContain('검사 통과');
  });

  it('조립 중에는 검사 결과를 표시하지 않는다', () => {
    const html = renderToStaticMarkup(
      <MultipartUploadStatus session={{ ...uploaded, status: 'COMPLETING' }} />,
    );

    expect(html).toContain('저장소 조립 중');
    expect(html).not.toContain('검사');
  });
});
