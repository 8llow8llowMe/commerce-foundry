import { describe, expect, it } from 'vitest';
import {
  reorderBlocks,
  sampleBlocks,
  toDocument,
  updateBlockSpan,
} from '@/app/grid-preview-prototype/grid-preview-model';

describe('그리드 미리보기 문서', () => {
  it('이동한 최상위 순서와 기존 그룹의 하위 문서를 유지한다', () => {
    const moved = reorderBlocks(sampleBlocks, 3, 1);
    expect(moved.map(({ key }) => key)).toEqual(['intro', 'group', 'product', 'look']);
    expect(sampleBlocks.map(({ key }) => key)).toEqual(['intro', 'product', 'look', 'group']);
    expect(toDocument(moved)).toEqual({
      schemaVersion: 1,
      blocks: [
        sampleBlocks[0]?.block,
        sampleBlocks[3]?.block,
        sampleBlocks[1]?.block,
        sampleBlocks[2]?.block,
      ],
    });
  });

  it('같은 자리나 범위를 벗어난 이동을 무시한다', () => {
    expect(reorderBlocks(sampleBlocks, 0, 0)).toBe(sampleBlocks);
    expect(reorderBlocks(sampleBlocks, 0, -1)).toBe(sampleBlocks);
    expect(reorderBlocks(sampleBlocks, 0, sampleBlocks.length)).toBe(sampleBlocks);
  });

  it('PC와 모바일 칸 수를 각각 바꾸고 참조를 문자열로 직렬화한다', () => {
    const desktop = updateBlockSpan(sampleBlocks, 'product', 'desktopSpan', 1);
    expect(desktop[1]?.block).toMatchObject({ desktopSpan: 1, mobileSpan: 12 });

    const mobile = updateBlockSpan(desktop, 'product', 'mobileSpan', 5);
    const json = JSON.stringify(toDocument(mobile));
    expect(JSON.parse(json).blocks.slice(1, 3)).toEqual([
      { type: 'product', desktopSpan: 1, mobileSpan: 5, productId: '9007199254740993' },
      { type: 'look', desktopSpan: 6, mobileSpan: 12, lookId: '9223372036854775807' },
    ]);
    expect(json).not.toContain('"key"');
    expect(json).not.toContain('"label"');
    expect(sampleBlocks[1]?.block).toMatchObject({ desktopSpan: 6, mobileSpan: 12 });
  });

  it.each([0, 13, 1.5, Number.NaN])('허용 범위 밖 칸 수 %s를 무시한다', (span) => {
    expect(updateBlockSpan(sampleBlocks, 'product', 'desktopSpan', span)).toBe(sampleBlocks);
  });
});
