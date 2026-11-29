import { ApiError } from '@cf/api-client';
import { describe, expect, it, vi } from 'vitest';
import type { CategoryRow } from '@/lib/category/tree';
import { draftFixture } from './test-fixtures';
import {
  appliedProductHref,
  canApply,
  canGenerate,
  canRefreshResult,
  canRegenerate,
  canReject,
  CATEGORY_MISSING,
  CATEGORY_UNKNOWN,
  categoryLabel,
  filledFacts,
  formatDraftTime,
  generationLine,
  loadDraftCategoryName,
  loadProductDraft,
  REFERENCE_ONLY,
  statusNote,
  warningPhrase,
} from './detail';

const status = (code: string) => ({ code, name: code, description: '' });

describe('상태 판정', () => {
  it.each([
    ['REQUESTED', true],
    ['GENERATING', true],
    ['READY', true],
    ['FAILED', true],
    ['APPLIED', false],
    ['REJECTED', false],
    ['EXPIRED', false],
  ])('%s 거절 가능 = %s', (code, expected) => {
    expect(canReject(status(code))).toBe(expected);
  });

  it('생성 대기 · 생성 중은 결과가 아직 없다고 정직하게 안내한다', () => {
    expect(statusNote(status('REQUESTED'))).toContain('"생성 시작"');
    expect(statusNote(status('GENERATING'))).toContain('"결과 확인"');
    expect(statusNote(status('READY'))).toContain('"상품으로 등록하기"');
    expect(statusNote(status('FAILED'))).toContain('"다시 만들기"');
    expect(statusNote(status('READY'))).toContain('"기존 상품에 적용하기"');
    expect(statusNote(status('APPLIED'))).toContain('상품에 적용했습니다');
    expect(statusNote(status('REJECTED'))).toBeNull();
  });
});

describe('다시 만들기 · 적용 판정(#360 PR1)', () => {
  it.each([
    ['READY', true, true],
    ['FAILED', true, true],
    ['READY', false, false],
    ['FAILED', false, false],
    ['GENERATING', true, false],
    ['REQUESTED', true, false],
    ['APPLIED', true, false],
    ['REJECTED', true, false],
    ['EXPIRED', true, false],
  ])('%s · regenerationAvailable=%s → 다시 만들기 %s', (code, available, expected) => {
    expect(canRegenerate({ status: status(code), regenerationAvailable: available })).toBe(
      expected,
    );
  });

  it('상품으로 적용은 검토 대기만', () => {
    expect(canApply(status('READY'))).toBe(true);
    for (const code of ['REQUESTED', 'GENERATING', 'FAILED', 'APPLIED', 'REJECTED', 'EXPIRED']) {
      expect(canApply(status(code))).toBe(false);
    }
  });

  it('회차 안내는 검토 대기 · 실패에서 만든 적이 있을 때만, 못 만들면 그 사실을 더한다', () => {
    const line = (code: string, generationNo: number, regenerationAvailable: boolean) =>
      generationLine({ status: status(code), generationNo, regenerationAvailable });
    expect(line('READY', 1, true)).toBe('1 / 3회 만들었습니다.');
    expect(line('FAILED', 3, false)).toBe('3 / 3회 만들었습니다. 지금은 다시 만들 수 없습니다.');
    expect(line('READY', 0, false)).toBeNull();
    expect(line('GENERATING', 1, false)).toBeNull();
    expect(line('APPLIED', 2, false)).toBeNull();
  });

  it('만든 상품 링크는 적용 뒤 appliedProductId 가 있을 때만', () => {
    expect(appliedProductHref({ appliedProductId: null })).toBeNull();
    expect(appliedProductHref({ appliedProductId: '4611686018427387906' })).toBe(
      '/products/4611686018427387906',
    );
  });
});

describe('운영자 사실 · 카테고리 이름', () => {
  it('입력한 칸만 [이름, 값] 으로 돌려준다', () => {
    const rows = filledFacts(draftFixture().facts, '상의 > 저고리');
    expect(rows).toEqual([
      ['상품명 후보', '린넨 저고리'],
      ['카테고리', '상의 > 저고리'],
      ['소재', '린넨 100%'],
      ['치수 메모', '총장 62cm\n가슴 54cm'],
      ['쓰지 않을 표현', '최고'],
    ]);
  });

  it('카테고리를 고르지 않았으면 부르지 않고, 트리를 못 읽어도 이름 없음 문구다', async () => {
    const load = vi.fn();
    expect(await loadDraftCategoryName({ categoryId: null }, load)).toBeNull();
    expect(load).not.toHaveBeenCalled();
    const failing = vi.fn().mockRejectedValue(new ApiError('server', 500, null, null));
    expect(await loadDraftCategoryName({ categoryId: '12' }, failing)).toBe(CATEGORY_UNKNOWN);
  });

  it('참고 문구는 저장되지 않는다는 것을 말한다', () => {
    expect(REFERENCE_ONLY).toContain('저장되지 않는');
  });
});

describe('loadProductDraft', () => {
  it('형식이 틀린 아이디는 부르지 않고 없는 초안이다', async () => {
    const load = vi.fn();
    expect(await loadProductDraft('0', load)).toEqual({ kind: 'notFound' });
    expect(await loadProductDraft('abc', load)).toEqual({ kind: 'notFound' });
    expect(load).not.toHaveBeenCalled();
  });

  it('BFF 경로로 읽는다', async () => {
    const draft = draftFixture();
    const load = vi.fn().mockResolvedValue(draft);
    expect(await loadProductDraft('42', load)).toEqual({ kind: 'ok', draft });
    expect(load).toHaveBeenCalledWith('/api/v1/admin/product-drafts/42');
  });

  it.each([
    [new ApiError('notFound', 404, 'PRODUCT_DRAFT_001', null), { kind: 'notFound' }],
    [new ApiError('validation', 400, 'PRODUCT_DRAFT_127', null), { kind: 'notFound' }],
    [new ApiError('forbidden', 403, null, null), { kind: 'denied', denied: 'forbidden' }],
    [new ApiError('unauthorized', 401, null, null), { kind: 'denied', denied: 'unauthorized' }],
    [new ApiError('server', 500, null, null), { kind: 'failed' }],
  ])('실패 %#', async (cause, expected) => {
    expect(await loadProductDraft('42', vi.fn().mockRejectedValue(cause))).toEqual(expected);
  });
});

describe('categoryLabel', () => {
  const rows = [
    { node: { categoryId: '12' }, path: ['상의', '저고리'] },
  ] as unknown as CategoryRow[];

  it('경로 이름을 보이고 아이디 원문은 보이지 않는다', () => {
    expect(categoryLabel(null, rows)).toBeNull();
    expect(categoryLabel('12', rows)).toBe('상의 > 저고리');
    expect(categoryLabel('99', rows)).toBe(CATEGORY_MISSING);
    expect(categoryLabel('12', null)).toBe(CATEGORY_UNKNOWN);
  });
});

describe('formatDraftTime', () => {
  it('한국 시각으로 보이고 없거나 틀리면 대시', () => {
    expect(formatDraftTime('2026-11-01T03:00:00Z')).toContain('12:00');
    expect(formatDraftTime(null)).toBe('—');
    expect(formatDraftTime('nope')).toBe('—');
  });
});

describe('생성 시작 · 결과 확인 · 경고', () => {
  it('생성 시작은 REQUESTED, 결과 확인은 GENERATING 에서만', () => {
    expect(canGenerate(status('REQUESTED'))).toBe(true);
    expect(canGenerate(status('GENERATING'))).toBe(false);
    expect(canGenerate(status('FAILED'))).toBe(false);
    expect(canRefreshResult(status('GENERATING'))).toBe(true);
    expect(canRefreshResult(status('READY'))).toBe(false);
  });

  it('경고 순번으로 꼭 넣을 · 쓰지 않을 표현을 찾고, 범위 밖이면 null', () => {
    const facts = { ...draftFixture().facts, mustInclude: ['수제'], mustAvoid: ['최고'] };
    const warning = (code: string, index: number) => ({ code, name: '', description: '', index });
    expect(warningPhrase(warning('MUST_INCLUDE_MISSING', 0), facts)).toBe('수제');
    expect(warningPhrase(warning('MUST_AVOID_USED', 0), facts)).toBe('최고');
    expect(warningPhrase(warning('MUST_AVOID_USED', 3), facts)).toBeNull();
    expect(warningPhrase(warning('OTHER', 0), facts)).toBeNull();
  });
});
