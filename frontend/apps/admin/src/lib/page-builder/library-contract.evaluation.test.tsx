import { Button } from '@cf/ui';
import { arrayMove } from '@dnd-kit/sortable';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';

// #74의 합성 문서를 비교하기 위한 테스트 모델. 저장 검증의 정본은 product-service다.
type Span = { desktopSpan: number; mobileSpan: number };
type Mark = 'bold' | 'italic';
type Run = { text: string; marks: Mark[] };
type Block = Span &
  (
    | { type: 'group'; children: Block[] }
    | { type: 'text'; runs: Run[] }
    | { type: 'product'; productId: string }
    | { type: 'look'; lookId: string }
  );
type DocumentV1 = { schemaVersion: 1; blocks: Block[] };
type SaveBody = { expectedVersion: number; title: string; documentJson: string };

// Puck Data의 content / props / slot 구조만 사용한다.
type EditorProps = Span & { id: string };
type PuckNode =
  | { type: 'Group'; props: EditorProps & { children: PuckNode[] } }
  | { type: 'Text'; props: EditorProps & { runs: Run[] } }
  | { type: 'Product'; props: EditorProps & { productId: string } }
  | { type: 'Look'; props: EditorProps & { lookId: string } };
type PuckData = { root: { props: Record<string, never> }; content: PuckNode[] };

const productId = '9007199254740993';
const lookId = '9223372036854775807';
const title = '기획전 초안';
const text: Block = {
  type: 'text',
  desktopSpan: 12,
  mobileSpan: 12,
  runs: [
    { text: '봄 기획전', marks: ['bold', 'italic'] },
    { text: '을 소개합니다', marks: [] },
  ],
};
const look: Block = { type: 'look', desktopSpan: 6, mobileSpan: 12, lookId };
const product: Block = { type: 'product', desktopSpan: 6, mobileSpan: 12, productId };
const group = (children: Block[]): Block => ({
  type: 'group',
  desktopSpan: 12,
  mobileSpan: 12,
  children,
});
const sampleDocument: DocumentV1 = { schemaVersion: 1, blocks: [group([text, product, look])] };

function toPuck({ blocks }: DocumentV1): PuckData {
  return {
    root: { props: {} },
    content: blocks.map((block, index) => toPuckNode(block, String(index))),
  };
}

function toPuckNode(block: Block, id: string): PuckNode {
  const layout = { id, desktopSpan: block.desktopSpan, mobileSpan: block.mobileSpan };
  switch (block.type) {
    case 'group':
      return {
        type: 'Group',
        props: {
          ...layout,
          children: block.children.map((child, index) => toPuckNode(child, `${id}-${index}`)),
        },
      };
    case 'text':
      return { type: 'Text', props: { ...layout, runs: block.runs } };
    case 'product':
      return { type: 'Product', props: { ...layout, productId: block.productId } };
    case 'look':
      return { type: 'Look', props: { ...layout, lookId: block.lookId } };
  }
}

function fromPuckNode(node: PuckNode): Block {
  const { desktopSpan, mobileSpan } = node.props;
  const layout = { desktopSpan, mobileSpan };
  switch (node.type) {
    case 'Group':
      return { type: 'group', ...layout, children: node.props.children.map(fromPuckNode) };
    case 'Text':
      return {
        type: 'text',
        ...layout,
        runs: node.props.runs.map(({ text, marks }) => ({ text, marks })),
      };
    case 'Product':
      return { type: 'product', ...layout, productId: node.props.productId };
    case 'Look':
      return { type: 'look', ...layout, lookId: node.props.lookId };
  }
}

function fromPuck({ content }: PuckData): DocumentV1 {
  return { schemaVersion: 1, blocks: content.map(fromPuckNode) };
}

const contentFields = [
  ['group', 'children'],
  ['text', 'runs'],
  ['product', 'productId'],
  ['look', 'lookId'],
] as const;

function requireFields(value: unknown, ...fields: string[]): Record<string, unknown> {
  if (
    typeof value !== 'object' ||
    value === null ||
    Array.isArray(value) ||
    Object.keys(value).length !== fields.length ||
    !fields.every((field) => Object.hasOwn(value, field))
  ) {
    throw new Error('허용되지 않는 문서 필드');
  }
  return value as Record<string, unknown>;
}

function checkBlock(value: unknown) {
  const type = typeof value === 'object' && value !== null && 'type' in value && value.type;
  const content = contentFields.find(([name]) => name === type)?.[1];
  if (!content) throw new Error('지원하지 않는 저장 블록');
  const block = requireFields(value, 'type', 'desktopSpan', 'mobileSpan', content);
  for (const span of [block.desktopSpan, block.mobileSpan]) {
    if (typeof span !== 'number' || !Number.isInteger(span) || span < 1 || span > 12) {
      throw new Error('잘못된 그리드 칸 수');
    }
  }
  if (content === 'children') {
    if (!Array.isArray(block.children) || block.children.length === 0) {
      throw new Error('그룹에는 하위 블록이 필요합니다');
    }
    block.children.forEach(checkBlock);
  }
  if (content === 'runs') {
    if (!Array.isArray(block.runs)) throw new Error('잘못된 서식 구조');
    for (const item of block.runs) {
      const { text, marks } = requireFields(item, 'text', 'marks');
      if (typeof text !== 'string' || /[<>]/u.test(text)) throw new Error('허용되지 않는 텍스트');
      if (!Array.isArray(marks) || marks.some((mark) => mark !== 'bold' && mark !== 'italic')) {
        throw new Error('지원하지 않는 텍스트 서식');
      }
    }
  }
  if ((content === 'productId' || content === 'lookId') && typeof block[content] !== 'string') {
    throw new Error('참조 ID는 문자열이어야 합니다');
  }
}

function checkWriteSample(documentJson: string) {
  if (new TextEncoder().encode(documentJson).byteLength > 65_536) {
    throw new Error('문서 바이트 상한 초과');
  }
  const { schemaVersion, blocks } = requireFields(
    JSON.parse(documentJson),
    'schemaVersion',
    'blocks',
  );
  if (schemaVersion !== 1 || !Array.isArray(blocks)) throw new Error('지원하지 않는 문서 구조');
  blocks.forEach(checkBlock);
}

function saveBody(snapshot: DocumentV1, expectedVersion: number): SaveBody {
  const documentJson = JSON.stringify(snapshot);
  checkWriteSample(documentJson);
  return { expectedVersion, title, documentJson };
}

describe('페이지 빌더 #74 계약 비교', () => {
  it('직접 편집 모델과 Puck의 중첩 슬롯이 같은 PUT 본문을 만든다', () => {
    const latestVersion = 7;
    const puck = toPuck(sampleDocument);
    const parent = puck.content[0];
    if (parent?.type !== 'Group') throw new Error('비교용 Puck 슬롯 누락');

    expect(saveBody(fromPuck(puck), latestVersion)).toEqual(
      saveBody(sampleDocument, latestVersion),
    );

    const direct: DocumentV1 = {
      schemaVersion: 1,
      blocks: [group(arrayMove([text, product, look], 2, 1))],
    };
    const editedPuck: PuckData = {
      ...puck,
      content: [
        { ...parent, props: { ...parent.props, children: arrayMove(parent.props.children, 2, 1) } },
      ],
    };
    const expectedJson = JSON.stringify({
      schemaVersion: 1,
      blocks: [group([text, look, product])],
    });
    const expectedBody = { expectedVersion: latestVersion, title, documentJson: expectedJson };
    const puckBody = saveBody(fromPuck(editedPuck), latestVersion);

    expect(saveBody(direct, latestVersion)).toStrictEqual(expectedBody);
    expect(puckBody).toStrictEqual(expectedBody);
    expect(puckBody.documentJson).toContain(`"productId":"${productId}"`);
    expect(puckBody.documentJson).toContain(`"lookId":"${lookId}"`);
    expect(puckBody.documentJson).not.toMatch(/"(?:id|root|content|props|expectedVersion)":/u);
  });

  it('이동 대안으로 입력 폼을 제출하지 않는 공용 버튼을 SSR 마크업에 그릴 수 있다', () => {
    const markup = renderToStaticMarkup(
      <>
        <Button variant="secondary">위로 이동</Button>
        <Button variant="secondary">아래로 이동</Button>
      </>,
    );

    expect(markup.match(/<button type="button"/gu)).toHaveLength(2);
    expect(markup).toContain('위로 이동');
    expect(markup).toContain('아래로 이동');
  });

  it('빈 #74 루트 문서를 허용하고 GrapesJS 프로젝트 JSON을 거른다', () => {
    const projectData = {
      assets: [],
      styles: [],
      pages: [
        {
          frames: [
            {
              component: {
                type: 'wrapper',
                components: [
                  { type: 'text', components: [{ type: 'textnode', content: '봄 기획전' }] },
                ],
              },
            },
          ],
        },
      ],
    };

    expect(() => checkWriteSample(JSON.stringify({ schemaVersion: 1, blocks: [] }))).not.toThrow();
    expect(() => checkWriteSample(JSON.stringify(projectData))).toThrow('허용되지 않는 문서 필드');
  });

  it.each([
    ['추가 필드', { ...text, editorId: 'text-1' }],
    ['미지원 블록', { ...text, type: 'image' }],
    ['빈 그룹', group([])],
    ['임의 스타일', { ...text, style: { boxShadow: 'none' } }],
    ['HTML 필드', { ...text, html: '<b>봄</b>' }],
    ['HTML 텍스트', { ...text, runs: [{ text: '<b>봄</b>', marks: [] }] }],
    ['미지원 서식', { ...text, runs: [{ text: '봄', marks: ['underline'] }] }],
    ['범위 밖 칸 수', { ...text, mobileSpan: 13 }],
    ['숫자 ID', { ...product, productId: Number(productId) }],
  ])('저장 경계에서 %s 입력을 거른다', (_case, block) => {
    expect(() => checkWriteSample(JSON.stringify({ schemaVersion: 1, blocks: [block] }))).toThrow();
  });

  it('UTF-8 65,536바이트 경계에 원문 문자열 크기를 적용한다', () => {
    const body = JSON.stringify({
      schemaVersion: 1,
      blocks: [
        {
          type: 'text',
          desktopSpan: 12,
          mobileSpan: 12,
          runs: Array.from({ length: 10 }, () => ({ text: '봄'.repeat(2048), marks: [] })),
        },
      ],
    });
    const bytes = new TextEncoder().encode(body).byteLength;
    const boundary = body.padEnd(body.length + 65_536 - bytes);

    expect(boundary.length).toBeLessThan(65_536);
    expect(new TextEncoder().encode(boundary).byteLength).toBe(65_536);
    expect(() => checkWriteSample(boundary)).not.toThrow();
    expect(() => checkWriteSample(`${boundary} `)).toThrow('문서 바이트 상한 초과');
  });

  it('선택한 이력의 원문과 최신 초안의 저장 버전을 구분한다', () => {
    const readHistory = (response: { version: number; documentJson: string }) => ({
      selectedVersion: response.version,
      rawDocumentJson: response.documentJson,
    });
    const history = { version: 2, documentJson: JSON.stringify(sampleDocument, null, 2) };
    const latest = {
      version: 7,
      documentJson: JSON.stringify({ schemaVersion: 1, blocks: [group([text, look, product])] }),
    };
    const selected = readHistory(history);

    expect(selected).toEqual({ selectedVersion: 2, rawDocumentJson: history.documentJson });
    const draftFromHistory: DocumentV1 = JSON.parse(selected.rawDocumentJson);
    const body = saveBody(draftFromHistory, latest.version);
    expect(body).toEqual({
      expectedVersion: 7,
      title,
      documentJson: JSON.stringify(sampleDocument),
    });
    expect(body.documentJson).not.toBe(latest.documentJson);
  });
});
