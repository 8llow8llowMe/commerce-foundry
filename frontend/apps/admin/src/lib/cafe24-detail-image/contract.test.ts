import { describe, expect, it } from 'vitest';
import {
  APPLY_PATH,
  applyJobPath,
  isDetailImagePost,
  readApplyJob,
  readImageViews,
  readTransferJob,
  TRANSFER_PATH,
  transferJobPath,
} from './contract';

const JOB = '4611686018427387905';
const sha = (n: number) => String(n).padStart(64, '0');
const image = (n: number, patch: object = {}) => ({
  sourceSha256: sha(n),
  contentType: 'image/jpeg',
  url: `https://staging.example.test/${n}?X-Amz-Signature=synthetic${n}`,
  ...patch,
});
const body = (patch: object = {}) => ({
  transferJobId: JOB,
  expiresAt: '2026-12-03T03:01:00Z',
  images: [
    image(1),
    image(2, { contentType: 'image/png' }),
    image(3, { contentType: 'image/webp' }),
  ],
  ...patch,
});
const read = (value: unknown, protocol = 'https:') => readImageViews(value, JOB, protocol);

describe('readImageViews', () => {
  it('순서를 지켜 해시와 주소만 남긴다', () => {
    expect(read(body())).toEqual({
      expiresAt: Date.parse('2026-12-03T03:01:00Z'),
      images: [1, 2, 3].map((n) => ({ sha: sha(n), url: image(n).url })),
    });
  });

  it('바이트가 같은 이미지는 주소가 같을 수 있다', () => {
    expect(
      read(body({ images: [image(1), image(2, { url: image(1).url })] }))?.images,
    ).toHaveLength(2);
  });

  it('이미 지난 만료 시각도 받는다', () => {
    expect(read(body({ expiresAt: '2000-01-01T00:00:00.123456789Z' }))).not.toBeNull();
  });

  it.each([
    ['null', null],
    ['다른 취득 작업', body({ transferJobId: '4611686018427387906' })],
    ['숫자 작업 아이디', body({ transferJobId: 1 })],
    ['빈 목록', body({ images: [] })],
    ['목록 없음', body({ images: undefined })],
    ['시각 형식', body({ expiresAt: '2026-12-03 03:01' })],
    ['없는 시각', body({ expiresAt: '2026-13-41T03:01:00Z' })],
    ['중복 해시', body({ images: [image(1), image(1)] })],
    ['대문자 해시', body({ images: [image(1, { sourceSha256: 'A'.repeat(64) })] })],
    ['짧은 해시', body({ images: [image(1, { sourceSha256: 'abc' })] })],
    ['허용하지 않는 형식', body({ images: [image(1, { contentType: 'image/svg+xml' })] })],
    ['한 장만 잘못됨', body({ images: [image(1), image(2, { url: 'data:image/png;base64,AA' })] })],
    ['상대 주소', body({ images: [image(1, { url: '/image' })] })],
    ['자격증명', body({ images: [image(1, { url: 'https://id:pw@staging.example.test/1' })] })],
    ['hash', body({ images: [image(1, { url: 'https://staging.example.test/1#x' })] })],
    ['잘못된 주소', body({ images: [image(1, { url: 'https://[' })] })],
  ])('%s 이면 전체를 거절한다', (_, value) => {
    expect(read(value)).toBeNull();
  });

  it('http 주소는 http 로 연 화면에서만 받는다', () => {
    const local = body({ images: [image(1, { url: 'http://127.0.0.1:9000/1?sig=synthetic' })] });
    expect(read(local)).toBeNull();
    expect(read(local, 'http:')).not.toBeNull();
  });
});

it('취득 작업 조회는 같은 작업의 상품 아이디만 준다', () => {
  expect(readTransferJob({ jobId: JOB, productId: '7301' }, JOB)).toBe('7301');
  for (const value of [
    null,
    [],
    { jobId: '4611686018427387906', productId: '7301' },
    { productId: '7301' },
    { jobId: JOB },
    ...[7301, '', '0', 'abc', '9223372036854775808'].map((productId) => ({
      jobId: JOB,
      productId,
    })),
  ]) {
    expect(readTransferJob(value, JOB)).toBeNull();
  }
});

describe('readApplyJob', () => {
  const APPLY_JOB = '4611686018427387906';
  const applied = {
    jobId: APPLY_JOB,
    productId: '7301',
    transferJobId: JOB,
    approvedImages: 2,
    outcome: { code: 'REPLACED', name: '본문에 반영됨', description: '합성 안내' },
    replacedImages: 0,
  };
  const known = {
    productId: '7301',
    transferJobId: JOB,
    approvedImages: 2,
    outcome: { name: '본문에 반영됨', description: '합성 안내' },
    replacedImages: 0,
  };

  it('조회 값을 읽고 결과 코드는 버린다', () => {
    expect(readApplyJob(applied, APPLY_JOB)).toEqual(known);
  });

  it.each([
    ['productId', ['0', 'abc', 7301, undefined]],
    ['transferJobId', ['0', 'abc', null, undefined]],
    ['approvedImages', [-1, 1.5, '2', NaN, undefined]],
    ['replacedImages', [-1, 1.5, '2', NaN, undefined]],
    [
      'outcome',
      [undefined, null, 'REPLACED', {}, { name: '', description: '' }, { name: '반영됨' }],
    ],
  ])('%s 가 계약과 다르면 그 칸만 비운다', (field, values) => {
    for (const value of values) {
      expect(readApplyJob({ ...applied, [field]: value }, APPLY_JOB)).toEqual({
        ...known,
        [field]: null,
      });
    }
  });

  it('다른 작업의 응답은 읽지 않는다', () => {
    for (const value of [null, 'x', {}, { ...applied, jobId: JOB }]) {
      expect(readApplyJob(value, APPLY_JOB)).toBeNull();
    }
  });
});

describe('isDetailImagePost', () => {
  it('세 POST 와 그 아래만 고른다', () => {
    for (const path of [TRANSFER_PATH, APPLY_PATH, `${TRANSFER_PATH}/${JOB}/image-views`]) {
      expect(isDetailImagePost('POST', path)).toBe(true);
      expect(isDetailImagePost('GET', path)).toBe(false);
    }
    expect(isDetailImagePost('GET', transferJobPath(JOB))).toBe(false);
    expect(isDetailImagePost('GET', applyJobPath(JOB))).toBe(false);
    expect(isDetailImagePost('POST', `${TRANSFER_PATH}-other`)).toBe(false);
    expect(isDetailImagePost('POST', `/api/v1/admin/jobs/${JOB}/result-download`)).toBe(false);
    expect(isDetailImagePost('POST', null)).toBe(false);
  });
});
