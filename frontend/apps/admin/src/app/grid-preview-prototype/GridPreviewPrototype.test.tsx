// @vitest-environment jsdom
import { apiFetch, errorEnvelope } from '@cf/api-client';
import { act, StrictMode, type ReactNode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import AdminPageDocument from '@/app/(console)/displays/pages/[pageId]/page';
import {
  GridDraftEditor,
  GridPreviewPrototype,
} from '@/app/grid-preview-prototype/GridPreviewPrototype';
import {
  DRAFT_CONFLICT,
  DRAFT_PATH,
  DRAFT_VERSIONS_PATH,
} from '@/app/grid-preview-prototype/grid-preview-draft';
import {
  sampleBlocks,
  toDocument,
  updateBlockSpan,
  updateTextMark,
  type Block,
  type EditorBlock,
  type PageDocument,
} from '@/app/grid-preview-prototype/grid-preview-model';
import { PAGE_DOCUMENT_WRITE_REJECTIONS } from '@/app/grid-preview-prototype/page-document-write-errors';
import { createSyntheticDraftFetch } from '@/app/grid-preview-prototype/synthetic-draft-fetch';

const replace = vi.hoisted(() => vi.fn());
vi.mock('next/navigation', () => ({ useRouter: () => ({ replace }) }));
const flags = vi.hoisted(() => ({ pageImageBlock: false }));
vi.mock('@/lib/env', () => ({
  get pageImageBlockEnabled() {
    return flags.pageImageBlock;
  },
}));

let host: HTMLDivElement;
let root: Root;

beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  host = document.createElement('div');
  document.body.append(host);
  root = createRoot(host);
});

afterEach(async () => {
  await act(async () => root.unmount());
  host.remove();
  vi.unstubAllGlobals();
  flags.pageImageBlock = false;
});

async function render(element: ReactNode) {
  await act(async () => root.render(element));
}

function button(label: string, within: ParentNode = host) {
  const result = [...within.querySelectorAll('button')].find(
    (button) => (button.getAttribute('aria-label') ?? button.textContent)?.trim() === label,
  );
  if (!result) throw new Error(`${label} 버튼이 없습니다.`);
  return result;
}

function spanControl(label = '상품 참조 PC 칸 수') {
  const result = host.querySelector<HTMLSelectElement>(`select[aria-label="${label}"]`);
  if (!result) throw new Error(`${label} 칸 수 조작이 없습니다.`);
  return result;
}

async function changeSpan(value: string, label?: string) {
  const select = spanControl(label);
  await act(async () => {
    select.value = value;
    select.dispatchEvent(new Event('change', { bubbles: true }));
  });
}

function textField(label = '소개 문구 텍스트 1') {
  const result = [...host.querySelectorAll('textarea')].find(
    (field) => field.labels?.[0]?.textContent?.trim() === label,
  );
  if (!result) throw new Error('입력이 없습니다. ' + label);
  return result;
}

function markCheckbox(label: string) {
  const result = host.querySelector<HTMLInputElement>(
    `input[type="checkbox"][aria-label="${label}"]`,
  );
  if (!result) throw new Error('서식 입력이 없습니다. ' + label);
  return result;
}

async function changeText(value: string, label?: string) {
  const field = textField(label);
  await act(async () => {
    Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value')!.set!.call(
      field,
      value,
    );
    field.dispatchEvent(new Event('input', { bubbles: true }));
  });
}

async function click(label: string) {
  await act(async () => button(label).click());
}

function methods(fetchImpl: ReturnType<typeof vi.fn<typeof fetch>>) {
  return fetchImpl.mock.calls.map(([, init]) => init?.method);
}

function deferRequest() {
  let resolve!: () => void;
  const promise = new Promise<void>((done) => {
    resolve = done;
  });
  return { promise, resolve };
}

it('개발 경로의 합성 조작은 전역 fetch를 사용하지 않고 이동 포커스를 유지한다', async () => {
  const fetchImpl = vi.fn<typeof fetch>();
  vi.stubGlobal('fetch', fetchImpl);
  await render(<GridPreviewPrototype />);
  const list = host.querySelector('[aria-label="최상위 블록 순서"]');
  const up = button('소개 문구 위로');
  const down = button('소개 문구 아래로');

  expect(up.disabled).toBe(true);
  expect(host.querySelectorAll('[data-testid="grid-preview-group-grid"]')).toHaveLength(2);
  down.focus();
  await act(async () => down.click());
  expect(list?.children[1]?.getAttribute('data-block-key')).toBe('intro');
  expect(up.disabled).toBe(false);

  up.focus();
  await act(async () => up.click());
  expect(list?.firstElementChild?.getAttribute('data-block-key')).toBe('intro');
  expect(up.disabled).toBe(true);
  expect(document.activeElement).toBe(down);
  expect(host.querySelector('p[role="status"]')?.textContent).toBe(
    '‘소개 문구’ 블록을 1번째로 옮겼습니다.',
  );
  expect(button('초안 저장').disabled).toBe(true);
  await changeSpan('5');
  await click('초안 저장');
  await click('최신 초안 조회');
  expect(host.textContent).toContain('초안 버전 2');
  expect(spanControl().value).toBe('5');
  expect(fetchImpl).not.toHaveBeenCalled();
});

function renderedDocument() {
  return JSON.parse(
    host.querySelector('[data-testid="grid-preview-document-json"]')?.textContent ?? '',
  );
}

function withDraft(document: PageDocument) {
  const transport = createSyntheticDraftFetch();
  return vi.fn<typeof fetch>(async (input, init) => {
    const response = await transport(input, init);
    const envelope = await response.json();
    return Response.json({
      ...envelope,
      dataBody: { ...envelope.dataBody, documentJson: JSON.stringify(document) },
    });
  });
}

it('서식 체크 상태를 읽기만 할 때는 문서를 바꾸지 않고 조작 때만 초안을 바꾼다', async () => {
  const fetchImpl = vi.fn(createSyntheticDraftFetch());
  await render(<GridDraftEditor fetchImpl={fetchImpl} />);
  const firstBold = markCheckbox('소개 문구 텍스트 1 굵게');
  const secondItalic = markCheckbox('소개 문구 텍스트 2 기울임');
  const childItalic = markCheckbox('샘플 그룹 하위 블록 1 텍스트 1 기울임');
  expect(firstBold.checked).toBe(true);
  expect(secondItalic.checked).toBe(false);
  expect(childItalic.checked).toBe(true);
  expect(renderedDocument()).toEqual(toDocument(sampleBlocks));
  expect(button('초안 저장').disabled).toBe(true);
  expect(methods(fetchImpl)).toEqual(['GET']);

  secondItalic.focus();
  await act(async () => secondItalic.click());
  expect(document.activeElement).toBe(secondItalic);
  expect(renderedDocument().blocks[0].runs).toMatchObject([
    { marks: ['bold'] },
    { marks: ['italic'] },
  ]);
  expect(button('초안 저장').disabled).toBe(false);

  await act(async () => childItalic.click());
  expect(renderedDocument().blocks[3].children[0].runs[0].marks).toEqual([]);
  expect(methods(fetchImpl)).toEqual(['GET']);
});

it('배치 프리셋 전환은 편집한 PC·모바일 칸과 초안 원문을 보존한다', async () => {
  const fetchImpl = vi.fn(createSyntheticDraftFetch());
  await render(<GridDraftEditor fetchImpl={fetchImpl} />);
  const viewport = host.querySelector<HTMLElement>('[data-testid="grid-preview-viewport"]')!;

  await click('1440 px');
  expect(viewport.dataset.previewLayout).toBe('desktop');
  expect(button('초안 저장').disabled).toBe(true);
  await changeSpan('1');
  await click('390 px');
  expect(viewport.dataset.previewLayout).toBe('mobile');
  await changeSpan('12', '상품 참조 모바일 칸 수');
  const edited = renderedDocument();
  expect(edited.blocks.find((block: Block) => block.type === 'product')).toMatchObject({
    desktopSpan: 1,
    mobileSpan: 12,
  });

  await click('768 px');
  expect(viewport.dataset.previewLayout).toBe('desktop');
  expect(button('768 px').getAttribute('aria-pressed')).toBe('true');
  await click('전체 폭');
  expect(viewport.dataset.previewLayout).toBeUndefined();
  expect(spanControl().value).toBe('1');
  expect(spanControl('상품 참조 모바일 칸 수').value).toBe('12');
  expect(renderedDocument()).toEqual(edited);
  expect(button('초안 저장').disabled).toBe(false);
  expect(methods(fetchImpl)).toEqual(['GET']);
});

it('빈 초안에 지원 유형을 추가하고 같은 유형의 기존 행을 보존한다', async () => {
  const fetchImpl = withDraft({ schemaVersion: 1, blocks: [] });
  await render(<GridDraftEditor fetchImpl={fetchImpl} />);
  expect(host.textContent).toContain('초안에 블록이 없습니다.');

  await click('블록 추가');
  expect(document.activeElement).toBe(button('텍스트 추가'));
  await click('텍스트 추가');
  const first = button('소개 문구 순서 바꾸기');
  expect(document.activeElement).toBe(first);
  expect(button('소개 문구 위로').disabled).toBe(true);
  expect(button('소개 문구 아래로').disabled).toBe(true);

  for (const [option, handle] of [
    ['샘플 상품 추가', '상품 참조 순서 바꾸기'],
    ['샘플 룩 추가', '샘플 룩 순서 바꾸기'],
    ['샘플 그룹 추가', '샘플 그룹 순서 바꾸기'],
    ['텍스트 추가', '소개 문구 2 순서 바꾸기'],
  ] as const) {
    await click('블록 추가');
    await click(option);
    expect(document.activeElement).toBe(button(handle));
  }

  expect(button('소개 문구 순서 바꾸기')).toBe(first);
  const newText = {
    type: 'text',
    desktopSpan: 12,
    mobileSpan: 12,
    runs: [{ text: '새 소개 문구', marks: [] }],
  };
  expect(renderedDocument()).toEqual({
    schemaVersion: 1,
    blocks: [
      newText,
      sampleBlocks[1]?.block,
      sampleBlocks[2]?.block,
      { type: 'group', desktopSpan: 12, mobileSpan: 12, children: [newText] },
      newText,
    ],
  });
  expect(methods(fetchImpl)).toEqual(['GET']);
  expect(button('초안 저장').disabled).toBe(false);
});

it('그룹 안팎의 여백 크기와 칸 수를 바꾸고 동일한 스키마로 저장해 다시 연다', async () => {
  const group = {
    ...sampleBlocks[3]!,
    block: {
      type: 'group' as const,
      desktopSpan: 12,
      mobileSpan: 12,
      children: [sampleBlocks[0]!.block],
    },
  };
  const fetchImpl = vi.fn(createSyntheticDraftFetch([group]));
  await render(<GridDraftEditor fetchImpl={fetchImpl} />);

  for (const trigger of ['블록 추가', '샘플 그룹에 하위 블록 추가']) {
    await click(trigger);
    const menu = host.querySelector('[aria-label="추가할 블록 유형"]:not([hidden])')!;
    await act(async () => button('여백 추가', menu).click());
  }

  const sizeControls = () =>
    host.querySelectorAll<HTMLSelectElement>('select[aria-label="여백 크기"]');
  expect(Array.from(sizeControls(), (select) => select.value)).toEqual(['md', 'md']);
  await act(async () => {
    for (const [index, size] of ['lg', 'sm'].entries()) {
      const select = sizeControls()[index]!;
      select.value = size;
      select.dispatchEvent(new Event('change', { bubbles: true }));
    }
  });
  await changeSpan('7', '여백 PC 칸 수');
  await changeSpan('9', '여백 모바일 칸 수');
  await click('여백 위로');

  const expected = {
    schemaVersion: 1,
    blocks: [
      { type: 'spacer', desktopSpan: 7, mobileSpan: 9, size: 'lg' },
      {
        ...group.block,
        children: [
          ...group.block.children,
          { type: 'spacer', desktopSpan: 12, mobileSpan: 12, size: 'sm' },
        ],
      },
    ],
  };
  const previewSpacers = () =>
    Array.from(
      host.querySelectorAll('[data-block-type="spacer"] > [aria-hidden="true"]'),
      (element) => element.className,
    );
  expect(previewSpacers()).toEqual(['h-12', 'h-4']);
  await click('초안 저장');
  await render(null);
  await render(<GridDraftEditor fetchImpl={fetchImpl} />);

  expect(methods(fetchImpl)).toEqual(['GET', 'PUT', 'GET']);
  expect(JSON.parse(String(fetchImpl.mock.calls[1]?.[1]?.body)).documentJson).toBe(
    JSON.stringify(expected),
  );
  expect(renderedDocument()).toEqual(expected);
  expect(previewSpacers()).toEqual(['h-12', 'h-4']);
  expect(Array.from(sizeControls(), (select) => select.value)).toEqual(['lg', 'sm']);
  expect(button('초안 저장').disabled).toBe(true);
});

function nearByteLimit(grouped = false): PageDocument {
  const runs = Array.from({ length: 11 }, (_, index) => ({
    text: (index === 10 ? 'a' : '가').repeat(2048),
    marks: [],
  }));
  const text: Block = { type: 'text', desktopSpan: 12, mobileSpan: 12, runs };
  const block: Block = grouped
    ? { type: 'group', desktopSpan: 12, mobileSpan: 12, children: [text] }
    : text;
  const draft: PageDocument = { schemaVersion: 1, blocks: [block] };
  const encoder = new TextEncoder();
  runs.push({ text: 'a', marks: [] });
  const remaining = 65_536 - encoder.encode(JSON.stringify(draft)).length;
  runs[runs.length - 1] = { text: 'a'.repeat(remaining + 1), marks: [] };
  expect(encoder.encode(JSON.stringify(draft))).toHaveLength(65_536);
  return draft;
}

it.each([
  [
    '중첩 포함 60개',
    () => {
      const children = Array.from({ length: 59 }, (): Block => ({
        type: 'look',
        desktopSpan: 6,
        mobileSpan: 12,
        lookId: '1',
      }));
      return {
        schemaVersion: 1,
        blocks: [{ type: 'group', desktopSpan: 12, mobileSpan: 12, children }],
      } satisfies PageDocument;
    },
    null,
  ],
  ['UTF-8 64 KiB', () => nearByteLimit(true), '샘플 그룹 하위 블록 1 텍스트 11'],
])('%s 한도에서는 추가를 거절하고 기존 문서를 유지한다', async (_, initial, shortenField) => {
  const draft = initial();
  const fetchImpl = withDraft(draft);
  await render(<GridDraftEditor fetchImpl={fetchImpl} />);
  expect(renderedDocument()).toEqual(draft);
  await click('블록 추가');
  await click('텍스트 추가');

  expect(host.textContent).toContain('초안의 블록 수 또는 문서 크기 제한에 도달했습니다.');
  expect(document.activeElement).toBe(button('텍스트 추가'));
  expect(renderedDocument()).toEqual(draft);
  expect(button('초안 저장').disabled).toBe(true);
  expect(methods(fetchImpl)).toEqual(['GET']);
  await click('추가 취소');
  expect(document.activeElement).toBe(button('블록 추가'));

  const addChild = button('샘플 그룹에 하위 텍스트 추가');
  addChild.focus();
  await click('샘플 그룹에 하위 텍스트 추가');
  expect(
    document.getElementById(addChild.getAttribute('aria-describedby') ?? '')?.textContent,
  ).toBe('초안의 블록 수 또는 문서 크기 제한에 도달했습니다.');
  expect(document.activeElement).toBe(addChild);
  expect(renderedDocument()).toEqual(draft);
  expect(button('초안 저장').disabled).toBe(true);
  expect(methods(fetchImpl)).toEqual(['GET']);

  if (shortenField) {
    await changeText('짧은 문구', shortenField);
    expect(addChild.hasAttribute('aria-describedby')).toBe(false);
    expect(host.textContent).not.toContain('초안의 블록 수 또는 문서 크기 제한에 도달했습니다.');
    await click('샘플 그룹에 하위 텍스트 추가');
    const added = textField('샘플 그룹 하위 블록 2 텍스트 1');
    expect(added.value).toBe('새 소개 문구');
    expect(document.activeElement).toBe(added);
    expect(methods(fetchImpl)).toEqual(['GET']);
  }
});

it('그룹 바로 아래 블록의 칸 수와 텍스트를 저장하고 기존 중첩 구조를 재조회한다', async () => {
  const [intro, product, look, group] = sampleBlocks;
  if (!intro || !product || !look || group?.block.type !== 'group') {
    throw new Error('합성 문서에 필요한 블록이 없습니다.');
  }
  const existingGroup = {
    ...group.block,
    children: [...group.block.children, product.block, look.block],
  };
  const fetchImpl = vi.fn(createSyntheticDraftFetch([intro, { ...group, block: existingGroup }]));
  await render(<GridDraftEditor fetchImpl={fetchImpl} />);

  await click('샘플 그룹에 하위 텍스트 추가');
  const addedField = textField('샘플 그룹 하위 블록 5 텍스트 1');
  expect(document.activeElement).toBe(addedField);
  expect(addedField.value).toBe('새 소개 문구');
  await changeText('기존 서식이 있는 문구', '샘플 그룹 하위 블록 1 텍스트 1');
  await changeText('추가한 문구', '샘플 그룹 하위 블록 5 텍스트 1');
  const spans = [
    [5, 9],
    [7, 3],
    [12, 1],
    [1, 4],
    [6, 8],
  ] as const;
  for (const [index, [pc, mobile]] of spans.entries()) {
    await changeSpan(String(pc), `샘플 그룹 하위 블록 ${index + 1} PC 칸 수`);
    await changeSpan(String(mobile), `샘플 그룹 하위 블록 ${index + 1} 모바일 칸 수`);
  }
  const [text, nestedGroup] = existingGroup.children;
  if (text?.type !== 'text') throw new Error('합성 그룹에 텍스트가 없습니다.');
  const expected = {
    schemaVersion: 1,
    blocks: [
      intro.block,
      {
        ...existingGroup,
        children: [
          {
            ...text,
            desktopSpan: 5,
            mobileSpan: 9,
            runs: [{ text: '기존 서식이 있는 문구', marks: ['italic'] }, ...text.runs.slice(1)],
          },
          { ...nestedGroup, desktopSpan: 7, mobileSpan: 3 },
          { ...product.block, desktopSpan: 12, mobileSpan: 1 },
          { ...look.block, desktopSpan: 1, mobileSpan: 4 },
          {
            type: 'text',
            desktopSpan: 6,
            mobileSpan: 8,
            runs: [{ text: '추가한 문구', marks: [] }],
          },
        ],
      },
    ],
  };
  expect(renderedDocument()).toEqual(expected);
  await click('초안 저장');
  await click('최신 초안 조회');
  expect(methods(fetchImpl)).toEqual(['GET', 'PUT', 'GET']);
  expect(JSON.parse(String(fetchImpl.mock.calls[1]?.[1]?.body))).toEqual({
    expectedVersion: 1,
    title: '페이지 그리드 샘플',
    documentJson: JSON.stringify(expected),
  });
  expect(host.textContent).toContain('초안 버전 2');
  expect(host.textContent).toContain('최신 초안을 확인했습니다.');
  expect(renderedDocument()).toEqual(expected);
  expect(textField('샘플 그룹 하위 블록 5 텍스트 1')).toBe(addedField);
  expect(button('초안 저장').disabled).toBe(true);
});

it('그룹 텍스트 오류를 저장 전에 막고 대기 중인 재조회 전후에 입력과 안내를 유지한다', async () => {
  const gate = deferRequest();
  const transport = createSyntheticDraftFetch();
  const fetchImpl = vi.fn<typeof fetch>(async (input, init) => {
    if (fetchImpl.mock.calls.length === 2) await gate.promise;
    return transport(input, init);
  });
  await render(<GridDraftEditor fetchImpl={fetchImpl} />);
  const label = '샘플 그룹 하위 블록 1 텍스트 1';
  await changeText('<문구>', label);
  const field = textField(label);
  const errorId = field.getAttribute('aria-describedby') ?? '';
  const select = spanControl('샘플 그룹 하위 블록 1 PC 칸 수');
  const add = button('샘플 그룹에 하위 텍스트 추가');
  expect(field.getAttribute('aria-invalid')).toBe('true');
  expect(document.getElementById(errorId)?.textContent).toContain('꺾쇠');
  expect(host.textContent).toContain('텍스트 입력 오류를 수정한 뒤 초안을 저장해 주세요.');
  expect(button('초안 저장').disabled).toBe(true);
  await click('초안 저장');
  expect(methods(fetchImpl)).toEqual(['GET']);

  await click('최신 초안 조회');
  expect(field.readOnly).toBe(true);
  expect(select.disabled).toBe(true);
  expect(add.disabled).toBe(true);
  await act(async () => gate.resolve());
  expect(methods(fetchImpl)).toEqual(['GET', 'GET']);
  expect(field.value).toBe('<문구>');
  expect(field.getAttribute('aria-describedby')).toBe(errorId);
  expect(field.readOnly).toBe(false);
  expect(select.disabled).toBe(false);
  expect(add.disabled).toBe(false);
  await changeText('수정한 문구', label);
  expect(document.getElementById(errorId)).toBeNull();
  expect(button('초안 저장').disabled).toBe(false);
});

it.each([
  ['', '텍스트를 입력'],
  ['😀'.repeat(1024) + 'a', '2,048개 이하'],
  ['<문구>', '꺾쇠'],
  ['두\n줄', '제어·서식 문자'],
  ['문\u200D구', '제어·서식 문자'],
  ['문\uD800구', '서로게이트'],
])('텍스트 입력 오류(%#)를 표시하고 입력 및 기존 서식을 보존한다', async (value, message) => {
  const fetchImpl = vi.fn(createSyntheticDraftFetch());
  await render(<GridDraftEditor fetchImpl={fetchImpl} />);

  await changeText(value);
  const field = textField();
  expect(field.value).toBe(value);
  expect(field.getAttribute('aria-invalid')).toBe('true');
  const errorId = field.getAttribute('aria-describedby') ?? '';
  expect(document.getElementById(errorId)?.textContent).toContain(message);
  expect(renderedDocument().blocks[0].runs[0]).toEqual({ text: value, marks: ['bold'] });
  expect(button('초안 저장').disabled).toBe(true);
  await click('초안 저장');
  expect(methods(fetchImpl)).toEqual(['GET']);

  await changeText('😀'.repeat(1024));
  expect(textField()).toBe(field);
  expect(field.hasAttribute('aria-invalid')).toBe(false);
  expect(document.getElementById(errorId)).toBeNull();
  expect(button('초안 저장').disabled).toBe(false);
});

it('잘못된 문구가 있어도 한도 안에서 블록을 추가하고 재조회 후 입력을 유지한다', async () => {
  const fetchImpl = vi.fn(createSyntheticDraftFetch());
  await render(<GridDraftEditor fetchImpl={fetchImpl} />);
  expect(host.querySelectorAll('fieldset[aria-label="소개 문구 편집"] textarea')).toHaveLength(2);
  await changeText('<문구>');
  await click('블록 추가');
  await click('텍스트 추가');
  expect(document.activeElement).toBe(button('소개 문구 2 순서 바꾸기'));
  expect(textField('소개 문구 2 텍스트 1').value).toBe('새 소개 문구');

  await click('최신 초안 조회');
  expect(textField().value).toBe('<문구>');
  expect(textField().getAttribute('aria-invalid')).toBe('true');
  expect(button('초안 저장').disabled).toBe(true);
  expect(methods(fetchImpl)).toEqual(['GET', 'GET']);
});

it('유효한 문구 편집으로 UTF-8 문서 상한을 넘으면 저장을 막는다', async () => {
  const fetchImpl = withDraft(nearByteLimit());
  await render(<GridDraftEditor fetchImpl={fetchImpl} />);
  await changeText('가' + 'a'.repeat(2047), '소개 문구 텍스트 11');

  expect(textField('소개 문구 텍스트 11').hasAttribute('aria-invalid')).toBe(false);
  expect(host.textContent).toContain('초안 문서는 UTF-8 기준 64 KiB 이하여야 합니다.');
  await click('초안 저장');
  expect(methods(fetchImpl)).toEqual(['GET']);
});

it('조회 버전과 제목으로 편집된 v1 문서를 한 번 저장하고 명시적으로 다시 조회한다', async () => {
  const transport = createSyntheticDraftFetch();
  const pendingRead = deferRequest();
  const pendingWrite = deferRequest();
  const fetchImpl = vi.fn<typeof fetch>(async (input, init) => {
    await (init?.method === 'GET' ? pendingRead.promise : pendingWrite.promise);
    return transport(input, init);
  });
  await render(
    <StrictMode>
      <GridDraftEditor fetchImpl={fetchImpl} />
    </StrictMode>,
  );
  expect(methods(fetchImpl)).toEqual(['GET']);
  expect(button('최신 초안 조회').disabled).toBe(true);
  expect(button('초안 저장').disabled).toBe(true);
  await click('초안 저장');
  await act(async () => pendingRead.resolve());
  expect(host.textContent).toContain('초안 버전 1');
  expect(button('초안 저장').disabled).toBe(true);

  const existingProductSpan = spanControl();
  const existingTextField = textField();
  const existingBold = markCheckbox('소개 문구 텍스트 1 굵게');
  const introText = '  새 기획전 e\u0301 😀  ';
  const detailText = '   ';
  await changeText(introText);
  await changeText(detailText, '소개 문구 텍스트 2');
  const introPreview = host.querySelector(
    '[data-testid="grid-preview-grid"] [data-block-key="intro"]',
  );
  expect(introPreview?.querySelector('strong')?.textContent).toBe(introText);
  expect(introPreview?.textContent).toBe(introText + detailText);
  await click('상품 참조 아래로');
  await changeSpan('5');
  await changeSpan('3', '상품 참조 모바일 칸 수');
  await act(async () => {
    button('초안 저장').click();
    button('초안 저장').click();
    button('최신 초안 조회').click();
  });
  expect(methods(fetchImpl)).toEqual(['GET', 'PUT']);
  expect(button('초안 저장').disabled).toBe(true);
  expect(spanControl().disabled).toBe(true);
  expect(existingTextField.readOnly).toBe(true);
  expect(existingBold.disabled).toBe(true);
  await act(async () => existingBold.click());
  expect(existingBold.checked).toBe(true);
  expect(button('블록 추가').getAttribute('aria-disabled')).toBe('true');

  const [path, write] = fetchImpl.mock.calls[1] ?? [];
  const original = toDocument(sampleBlocks);
  const doc = {
    schemaVersion: 1,
    blocks: [
      {
        type: 'text',
        desktopSpan: 12,
        mobileSpan: 12,
        runs: [
          { text: introText, marks: ['bold'] },
          { text: detailText, marks: [] },
        ],
      },
      original.blocks[2],
      { type: 'product', desktopSpan: 5, mobileSpan: 3, productId: '9007199254740993' },
      original.blocks[3],
    ],
  };
  expect(path).toBe(DRAFT_PATH);
  expect(write?.credentials).toBe('same-origin');
  expect(JSON.parse(String(write?.body))).toEqual({
    expectedVersion: 1,
    title: '페이지 그리드 샘플',
    documentJson: JSON.stringify(doc),
  });

  await act(async () => pendingWrite.resolve());
  expect(host.textContent).toContain('초안 버전 2');
  expect(host.textContent).toContain('초안을 저장했습니다.');
  expect(button('초안 저장').disabled).toBe(true);
  await click('최신 초안 조회');
  expect(methods(fetchImpl)).toEqual(['GET', 'PUT', 'GET']);
  expect(fetchImpl.mock.calls[2]).toEqual([
    DRAFT_PATH,
    expect.objectContaining({ cache: 'no-store' }),
  ]);
  expect(host.textContent).toContain('최신 초안을 확인했습니다.');
  expect(spanControl()).toBe(existingProductSpan);
  expect(spanControl().value).toBe('5');
  expect(textField()).toBe(existingTextField);
  expect(existingBold.disabled).toBe(false);
  expect(existingBold.checked).toBe(true);
  expect(textField().value).toBe(introText);
  expect(textField('소개 문구 텍스트 2').value).toBe(detailText);
  expect(textField().readOnly).toBe(false);
  expect(
    JSON.parse(host.querySelector('[data-testid="grid-preview-document-json"]')?.textContent ?? ''),
  ).toEqual(doc);
  await changeSpan('7');
  expect(host.textContent).not.toContain('초안을 저장했습니다.');
  expect(host.textContent).toContain('저장되지 않은 편집이 있습니다.');
});

it('정확한 버전 충돌에서 최신 초안을 한 번 조회하고 적용 뒤 새 편집만 저장한다', async () => {
  const transport = createSyntheticDraftFetch();
  const fetchImpl = vi.fn(transport);
  await render(<GridDraftEditor fetchImpl={fetchImpl} />);
  await changeText('  편집 중인 문구  ');
  await changeSpan('2');
  await apiFetch(
    DRAFT_PATH,
    {
      method: 'PUT',
      json: {
        expectedVersion: 1,
        title: '다른 편집의 제목',
        documentJson: JSON.stringify(toDocument(sampleBlocks)),
      },
    },
    transport,
  );

  await click('초안 저장');
  expect(methods(fetchImpl)).toEqual(['GET', 'PUT', 'GET']);
  expect(host.textContent).toContain('다른 저장 요청과 충돌했습니다.');
  expect(host.textContent).toContain('최신 버전 2');
  expect(host.textContent).toContain('페이지 그리드 샘플');
  expect(spanControl().value).toBe('2');
  expect(spanControl().disabled).toBe(true);
  expect(textField().value).toBe('  편집 중인 문구  ');
  expect(textField().readOnly).toBe(true);
  await click('초안 저장');
  expect(methods(fetchImpl)).toEqual(['GET', 'PUT', 'GET']);

  await click('최신 초안 적용');
  expect(document.activeElement).toBe(button('최신 초안 조회'));
  expect(host.textContent).toContain('다른 편집의 제목');
  expect(host.textContent).toContain('초안 버전 2');
  expect(spanControl().value).toBe('6');
  expect(textField().value).toBe('봄 기획전');
  expect(textField().readOnly).toBe(false);
  expect(button('초안 저장').disabled).toBe(true);
  await changeSpan('7');
  await click('초안 저장');
  expect(methods(fetchImpl)).toEqual(['GET', 'PUT', 'GET', 'PUT']);
  expect(JSON.parse(String(fetchImpl.mock.calls[3]?.[1]?.body))).toMatchObject({
    expectedVersion: 2,
    title: '다른 편집의 제목',
  });
  expect(host.textContent).toContain('초안 버전 3');
});

it.each([
  { status: 200, error: '저장 결과를 확인하지 못했습니다.' },
  { status: 401, error: '초안을 저장하려면 로그인해 주세요.' },
  { status: 403, error: '초안을 저장할 권한이 없습니다.' },
  { status: 409, error: '저장 결과를 확인하지 못했습니다.' },
])(
  '신뢰할 수 없는 저장 응답 $status 뒤 최신 버전을 확인할 때까지 다시 저장하지 않는다',
  async ({ status, error }) => {
    const transport = createSyntheticDraftFetch();
    let writes = 0;
    const fetchImpl = vi.fn<typeof fetch>(async (input, init) => {
      if (init?.method !== 'PUT' || ++writes > 1) return transport(input, init);
      if (status === 200) {
        // 요청이 반영된 뒤 응답 본문을 잃은 경우를 재현한다.
        await transport(input, init);
        return new Response('{}', { status });
      }
      return Response.json(errorEnvelope('PAGE_DOCUMENT_020', '오류'), { status });
    });
    await render(<GridDraftEditor fetchImpl={fetchImpl} />);
    await changeSpan('5');
    await click('초안 저장');
    expect(host.textContent).toContain(error);
    expect(spanControl().value).toBe('5');
    expect(button('초안 저장').disabled).toBe(true);
    await click('초안 저장');
    expect(methods(fetchImpl)).toEqual(['GET', 'PUT']);

    await click('최신 초안 조회');
    expect(methods(fetchImpl)).toEqual(['GET', 'PUT', 'GET']);
    if (status === 200) {
      expect(button('초안 저장').disabled).toBe(true);
      await click('최신 초안 적용');
      expect(host.textContent).toContain('초안 버전 2');
      expect(spanControl().value).toBe('5');
      expect(button('초안 저장').disabled).toBe(true);
    } else {
      expect(host.textContent).toContain('초안 버전 1');
      expect(host.textContent).toContain('최신 초안을 확인했습니다.');
      expect(spanControl().value).toBe('5');
      expect(button('초안 저장').disabled).toBe(false);
      await click('초안 저장');
      expect(methods(fetchImpl)).toEqual(['GET', 'PUT', 'GET', 'PUT']);
      expect(fetchImpl.mock.calls[3]?.[1]?.body).toBe(fetchImpl.mock.calls[1]?.[1]?.body);
      expect(host.textContent).toContain('초안 버전 2');
    }
  },
);

it('저장 요청 제한 시간 동안 편집을 유지하고 다음 저장을 직접 눌러야 한다', async () => {
  const transport = createSyntheticDraftFetch();
  let writes = 0;
  const fetchImpl = vi.fn<typeof fetch>(async (input, init) => {
    if (init?.method !== 'PUT' || ++writes > 1) return transport(input, init);
    return Response.json(errorEnvelope('GATEWAY_006', '요청이 너무 많습니다.'), {
      status: 429,
      headers: { 'retry-after': '2' },
    });
  });
  await render(<GridDraftEditor fetchImpl={fetchImpl} />);
  await changeSpan('5');
  vi.useFakeTimers();
  try {
    await click('초안 저장');
    expect(host.textContent).toContain('요청이 너무 많습니다.');
    expect(spanControl().value).toBe('5');
    expect(spanControl().disabled).toBe(false);
    await act(async () => {
      vi.advanceTimersByTime(1_999);
    });
    expect(button('초안 저장').disabled).toBe(true);
    await click('초안 저장');
    await act(async () => {
      vi.advanceTimersByTime(1);
    });
    expect(button('초안 저장').disabled).toBe(false);
    expect(methods(fetchImpl)).toEqual(['GET', 'PUT']);
    await click('초안 저장');
    expect(methods(fetchImpl)).toEqual(['GET', 'PUT', 'PUT']);
    expect(fetchImpl.mock.calls[2]?.[1]?.body).toBe(fetchImpl.mock.calls[1]?.[1]?.body);
    expect(host.textContent).toContain('초안 버전 2');
  } finally {
    vi.useRealTimers();
  }
});

it.each([
  ['공백', (raw: string) => `${raw}\n`],
  [
    '중복 키',
    (raw: string) => raw.replace('"schemaVersion":1', '"schemaVersion":2,"schemaVersion":1'),
  ],
] as const)(
  '저장 응답에 추가된 %s로 원문이 다르면 재조회와 적용을 요구한다',
  async (_, changeRaw) => {
    const transport = createSyntheticDraftFetch();
    const fetchImpl = vi.fn<typeof fetch>(async (input, init) => {
      const response = await transport(input, init);
      if (init?.method !== 'PUT') return response;
      const envelope = await response.json();
      return Response.json({
        ...envelope,
        dataBody: { ...envelope.dataBody, documentJson: changeRaw(envelope.dataBody.documentJson) },
      });
    });
    await render(<GridDraftEditor fetchImpl={fetchImpl} />);
    await changeSpan('5');
    await click('초안 저장');
    expect(host.textContent).toContain('저장 결과를 확인하지 못했습니다.');
    expect(host.textContent).toContain('초안 버전 1');
    expect(button('초안 저장').disabled).toBe(true);
    expect(methods(fetchImpl)).toEqual(['GET', 'PUT']);

    await click('최신 초안 조회');
    expect(host.textContent).toContain('최신 버전 2');
    expect(button('초안 저장').disabled).toBe(true);
    await click('최신 초안 적용');
    expect(host.textContent).toContain('초안 버전 2');
    expect(spanControl().value).toBe('5');
    expect(methods(fetchImpl)).toEqual(['GET', 'PUT', 'GET']);
  },
);

it('조회 원문의 공백을 편집으로 세지 않고 같은 버전에서 원문이 달라진 응답을 거부한다', async () => {
  const transport = createSyntheticDraftFetch();
  let reads = 0;
  const fetchImpl = vi.fn<typeof fetch>(async (input, init) => {
    const response = await transport(input, init);
    const envelope = await response.json();
    reads += 1;
    return Response.json({
      ...envelope,
      dataBody: {
        ...envelope.dataBody,
        documentJson: `${envelope.dataBody.documentJson}\n${reads === 1 ? '' : ' '}`,
      },
    });
  });
  await render(<GridDraftEditor fetchImpl={fetchImpl} />);
  expect(host.textContent).toContain('초안 버전 1');
  expect(button('초안 저장').disabled).toBe(true);
  await changeSpan('5');
  await click('최신 초안 조회');
  expect(host.textContent).toContain('최신 초안을 조회하지 못했습니다.');
  expect(button('초안 저장').disabled).toBe(true);
  expect(spanControl().value).toBe('5');
  expect(methods(fetchImpl)).toEqual(['GET', 'GET']);
});

it.each([undefined, 0, 1.5, '1', 2_147_483_648])(
  '조회 버전 %s를 신뢰하지 않고 저장을 막는다',
  async (version) => {
    const transport = createSyntheticDraftFetch();
    const fetchImpl = vi.fn<typeof fetch>(async (input, init) => {
      const response = await transport(input, init);
      const envelope = await response.json();
      return Response.json({ ...envelope, dataBody: { ...envelope.dataBody, version } });
    });
    await render(<GridDraftEditor fetchImpl={fetchImpl} />);
    expect(host.textContent).toContain('최신 초안을 조회하지 못했습니다.');
    expect(button('초안 저장').disabled).toBe(true);
    await click('초안 저장');
    expect(methods(fetchImpl)).toEqual(['GET']);
  },
);

it('합성 문서 이력을 페이지별로 보고 과거 원문을 열어도 현재 편집을 바꾸지 않는다', async () => {
  const transport = createSyntheticDraftFetch();
  const original = JSON.stringify(toDocument(sampleBlocks));
  for (let version = 1; version <= 20; version += 1) {
    await apiFetch(
      DRAFT_PATH,
      {
        method: 'PUT',
        json: {
          expectedVersion: version,
          title: `합성 문서 ${version + 1}`,
          documentJson: original,
        },
      },
      transport,
    );
  }
  const fetchImpl = vi.fn(transport);
  await render(<GridDraftEditor fetchImpl={fetchImpl} />);
  await changeSpan('7');
  const edited = renderedDocument();
  await click('버전 이력 조회');
  expect(host.querySelector('[aria-label="저장된 문서 버전"]')?.children).toHaveLength(20);
  expect(host.textContent).toContain('21번 버전 · 합성 문서 21');
  expect(host.textContent).not.toContain('1번 버전 · 페이지 그리드 샘플');
  expect(button('이전 페이지').getAttribute('aria-disabled')).toBe('true');
  const next = button('다음 페이지');
  next.focus();
  await click('다음 페이지');
  expect(next.getAttribute('aria-disabled')).toBe('true');
  expect(document.activeElement).toBe(next);
  await click('다음 페이지');
  expect(host.textContent).toContain('1번 버전 · 페이지 그리드 샘플');
  await click('1번 버전 문서 보기');
  expect([...host.querySelectorAll('pre')].some((pre) => pre.textContent === original)).toBe(true);
  expect(renderedDocument()).toEqual(edited);
  expect(host.textContent).toContain('초안 버전 21');
  expect(button('초안 저장').disabled).toBe(false);
  expect(fetchImpl.mock.calls.map(([path, init]) => [path, init?.method, init?.cache])).toEqual([
    [DRAFT_PATH, 'GET', 'no-store'],
    [`${DRAFT_VERSIONS_PATH}?page=0&size=20`, 'GET', 'no-store'],
    [`${DRAFT_VERSIONS_PATH}?page=1&size=20`, 'GET', 'no-store'],
    [`${DRAFT_VERSIONS_PATH}/1`, 'GET', 'no-store'],
  ]);
});

it.each([
  [401, '문서 버전 이력을 조회하려면 로그인해 주세요.'],
  [403, '문서 버전 이력을 조회할 권한이 없습니다.'],
  [404, '페이지 또는 요청한 문서 버전을 찾을 수 없습니다.'],
] as const)('이력 조회 %d를 표시하고 초안 편집은 유지한다', async (status, message) => {
  const transport = createSyntheticDraftFetch();
  const fetchImpl = vi.fn<typeof fetch>((path, init) =>
    String(path).startsWith(DRAFT_VERSIONS_PATH)
      ? Promise.resolve(Response.json(errorEnvelope('SYNTHETIC_ERROR', '합성 오류'), { status }))
      : transport(path, init),
  );
  await render(<GridDraftEditor fetchImpl={fetchImpl} />);
  await changeSpan('7');
  await click('버전 이력 조회');
  expect(host.textContent).toContain(message);
  expect(spanControl().value).toBe('7');
  expect(button('초안 저장').disabled).toBe(false);
  expect(methods(fetchImpl)).toEqual(['GET', 'GET']);
});

it.each([
  [{ pageId: '5' }, false],
  [{ slug: 'other-page' }, false],
  [{ version: 2 }, false],
  [{ schemaVersion: 2 }, true],
] as const)('상세 응답 %j의 식별자와 읽기 계약을 확인한다', async (overrides, acceptsStoredRaw) => {
  const raw = '{"schemaVersion":2,"blocks":[{"type":"legacy","raw":"<script>synthetic</script>"}]}';
  const transport = createSyntheticDraftFetch();
  const fetchImpl = vi.fn<typeof fetch>(async (path, init) => {
    const response = await transport(path, init);
    if (path !== `${DRAFT_VERSIONS_PATH}/1`) return response;
    const envelope = await response.json();
    return Response.json({
      ...envelope,
      dataBody: { ...envelope.dataBody, documentJson: raw, ...overrides },
    });
  });
  await render(<GridDraftEditor fetchImpl={fetchImpl} />);
  await click('버전 이력 조회');
  await click('1번 버전 문서 보기');
  expect([...host.querySelectorAll('pre')].some((pre) => pre.textContent === raw)).toBe(
    acceptsStoredRaw,
  );
  expect(host.querySelector('script')).toBeNull();
  expect(host.textContent?.includes('문서 버전 이력을 조회하지 못했습니다.')).toBe(
    !acceptsStoredRaw,
  );
});

it('이력을 열어 둔 채 같은 버전의 409 잠금 경합을 받으면 편집을 보존하고 수동 재시도만 허용한다', async () => {
  const transport = createSyntheticDraftFetch();
  let attempted = false;
  const fetchImpl = vi.fn<typeof fetch>((path, init) => {
    if (init?.method === 'PUT' && !attempted) {
      attempted = true;
      return Promise.resolve(
        Response.json(errorEnvelope(DRAFT_CONFLICT, '합성 경합'), { status: 409 }),
      );
    }
    return transport(path, init);
  });
  await render(<GridDraftEditor fetchImpl={fetchImpl} />);
  await click('버전 이력 조회');
  await click('1번 버전 문서 보기');
  await changeSpan('7');
  await click('초안 저장');
  expect(host.textContent).toContain('최신 버전은 그대로입니다.');
  expect(host.textContent).toContain('1번 버전 문서 · 페이지 그리드 샘플');
  expect(host.textContent).not.toContain('최신 초안 적용');
  expect(spanControl().value).toBe('7');
  expect(methods(fetchImpl)).toEqual(['GET', 'GET', 'GET', 'PUT', 'GET']);
  expect(button('초안 저장').disabled).toBe(false);
  await click('초안 저장');
  expect(host.textContent).toContain('초안 버전 2');
  const writes = fetchImpl.mock.calls.filter(([, init]) => init?.method === 'PUT');
  expect(writes).toHaveLength(2);
  expect(writes[0]?.[1]?.body).toBe(writes[1]?.[1]?.body);
});

const LIVE_PAGE_ID = '9223372036854775806';
const LIVE_PATH = `/api/v1/admin/pages/${LIVE_PAGE_ID}`;
const RECORD_TIME = '2026-01-01T00:00:00.123456Z';
const SOURCE_DOCUMENT = JSON.stringify(toDocument(sampleBlocks));

function liveDraft(version: number, documentJson = SOURCE_DOCUMENT) {
  return {
    pageId: LIVE_PAGE_ID,
    slug: 'existing-grid-page',
    version,
    title: '저장된 합성 페이지',
    schemaVersion: 1,
    authoredBy: '9007199254740995',
    createdAt: RECORD_TIME,
    documentJson,
  };
}

function publication(version: number) {
  return {
    pageId: LIVE_PAGE_ID,
    version,
    publishedBy: '9007199254740995',
    publishedAt: RECORD_TIME,
  };
}

function ok(dataBody: unknown) {
  return Response.json({
    dataHeader: { success: true, resultCode: null, resultMessage: null, fieldErrors: null },
    dataBody,
  });
}

function historyPage(contents: unknown[]) {
  return ok({
    contents,
    page: 0,
    size: 20,
    totalElements: contents.length,
    totalPages: contents.length ? 1 : 0,
  });
}

function liveEditor(fetchImpl: typeof fetch) {
  return <GridDraftEditor fetchImpl={fetchImpl} publicationPageId={LIVE_PAGE_ID} />;
}

function referenceField(label: string) {
  const field = [...host.querySelectorAll('input')].find(
    (input) => input.labels?.[0]?.textContent?.trim() === label,
  );
  if (!field) throw new Error(`${label} 입력란이 없습니다.`);
  return field;
}

async function fillReference(label: string, referenceId: string) {
  const field = referenceField(label);
  await act(async () => {
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(
      field,
      referenceId,
    );
    field.dispatchEvent(new Event('input', { bubbles: true }));
  });
}

const REFERENCES = [
  { type: 'product', name: '상품', idField: 'productId', missingCode: 'PAGE_DOCUMENT_106' },
  { type: 'look', name: '룩', idField: 'lookId', missingCode: 'PAGE_DOCUMENT_107' },
] as const;

const PRODUCT_CATALOG = '/api/v1/admin/products';
const LOOK_CATALOG = '/api/v1/admin/looks';
const CATALOG_ID = '9223372036854775807';

function productCatalog(contents: unknown[], totalPages = 1) {
  return ok({ contents, totalPages });
}

function catalogOptions(type: '상품' | '룩') {
  return [...host.querySelectorAll<HTMLButtonElement>(`[aria-label="${type} 카탈로그"] li button`)];
}

async function openReferenceCatalog(name: '상품' | '룩') {
  await click('블록 추가');
  await click(`${name} 참조 추가`);
  await click(`${name} 목록에서 찾기`);
}

it('상품 검색과 페이지 이동은 어드민 목록 계약을 사용하고 선택한 ID만 입력한다', async () => {
  const row = { productId: CATALOG_ID, name: '<b>합성 상품</b>', visible: false };
  const fetchImpl = vi.fn<typeof fetch>(async (path) => {
    if (path === LIVE_PATH) return ok(liveDraft(1));
    const { pathname, searchParams } = new URL(String(path), 'https://admin.example');
    expect(pathname).toBe(PRODUCT_CATALOG);
    if (searchParams.get('page') === '1') return productCatalog([], 1);
    return productCatalog([row, { ...row, productId: '7', visible: true }], 2);
  });
  await render(<StrictMode>{liveEditor(fetchImpl)}</StrictMode>);
  await openReferenceCatalog('상품');

  expect(document.activeElement).toBe(referenceField('상품명 검색'));
  expect(referenceField('상품명 검색').maxLength).toBe(100);
  expect(fetchImpl.mock.calls[1]?.[0]).toBe(`${PRODUCT_CATALOG}?sortType=NEWEST&page=0&size=20`);
  expect(fetchImpl.mock.calls[1]?.[1]).toMatchObject({ method: 'GET', cache: 'no-store' });
  await fillReference('상품명 검색', '  셔츠 & %  ');
  expect(fetchImpl).toHaveBeenCalledTimes(2);
  await click('검색');
  await click('다음 상품 페이지');
  expect(document.activeElement).toBe(referenceField('상품명 검색'));
  const queryParams = ([path]: [RequestInfo | URL, RequestInit?]) =>
    Object.fromEntries(new URL(String(path), 'https://admin.example').searchParams);
  const search = { keyword: '셔츠 & %', sortType: 'NEWEST', size: '20' };
  expect(fetchImpl.mock.calls.slice(2).map(queryParams)).toEqual(
    ['0', '1'].map((page) => ({ ...search, page })),
  );
  expect(host.textContent).toContain('검색 결과가 없습니다.');
  expect(button('다음 상품 페이지').disabled).toBe(true);
  await click('이전 상품 페이지');
  expect(fetchImpl.mock.calls.slice(4).map(queryParams)).toEqual([{ ...search, page: '0' }]);
  const [hidden, visible] = catalogOptions('상품');
  expect(hidden?.textContent).toContain(`ID ${CATALOG_ID} · 숨김`);
  expect(visible?.textContent).toContain('ID 7 · 공개');
  expect(hidden?.textContent).toContain('<b>합성 상품</b>');
  expect(hidden?.querySelector('b, a, img')).toBeNull();
  expect(hidden?.closest('form')).toBeNull();
  await act(async () => hidden?.click());

  const field = referenceField('추가할 상품 ID');
  expect(field.value).toBe(CATALOG_ID);
  expect(document.activeElement).toBe(field);
  expect(catalogOptions('상품')).toEqual([]);
  expect(renderedDocument()).toEqual(JSON.parse(SOURCE_DOCUMENT));
  expect(button('초안 저장').disabled).toBe(true);
  expect(methods(fetchImpl)).toEqual(['GET', 'GET', 'GET', 'GET', 'GET']);

  await fillReference('추가할 상품 ID', '9007199254740996');
  await click('상품 블록 추가');
  expect(renderedDocument().blocks.at(-1)).toMatchObject({
    type: 'product',
    productId: '9007199254740996',
  });
  expect(methods(fetchImpl)).toEqual(['GET', 'GET', 'GET', 'GET', 'GET']);
});

it('룩 제목은 받아 온 목록에서 필터링하고 서버 순서와 숨김 상태를 유지한다', async () => {
  const fetchImpl = vi.fn<typeof fetch>(async (path) =>
    path === LOOK_CATALOG
      ? ok({
          looks: [
            { lookId: CATALOG_ID, title: '봄 LOOK', visible: false },
            { lookId: '10', title: '여름', visible: true },
            { lookId: '51', title: '가을 Look', visible: true },
          ],
        })
      : ok(liveDraft(1)),
  );
  await render(liveEditor(fetchImpl));
  await openReferenceCatalog('룩');
  expect(fetchImpl.mock.calls.map(([path]) => path)).toEqual([LIVE_PATH, LOOK_CATALOG]);
  expect(document.activeElement).toBe(referenceField('룩 제목 필터'));
  await fillReference('룩 제목 필터', '없음');
  expect(host.textContent).toContain('검색 결과가 없습니다.');
  await fillReference('룩 제목 필터', '  look  ');
  const rows = catalogOptions('룩');
  expect(rows.map((row) => row.textContent)).toEqual([
    `봄 LOOKID ${CATALOG_ID} · 숨김`,
    '가을 LookID 51 · 공개',
  ]);
  await act(async () => rows[0]?.click());
  expect(referenceField('추가할 룩 ID').value).toBe(CATALOG_ID);
  expect(document.activeElement).toBe(referenceField('추가할 룩 ID'));
  expect(fetchImpl).toHaveBeenCalledTimes(2);
  expect(renderedDocument()).toEqual(JSON.parse(SOURCE_DOCUMENT));
});

it.each([
  {
    failure: () => Response.json(errorEnvelope('AUTH_001', '합성 인증'), { status: 401 }),
    message: '새 탭에서 어드민에 다시 로그인',
  },
  {
    failure: () => Response.json(errorEnvelope('SECURITY_005', '합성 권한'), { status: 403 }),
    message: '권한이 없어 처리하지 못했습니다.',
  },
  {
    failure: () => Response.json(errorEnvelope('BFF_002', '합성 장애'), { status: 503 }),
    message: '불러오지 못했습니다.',
  },
  {
    failure: () =>
      productCatalog([{ productId: '9223372036854775808', name: '잘못된 ID', visible: true }]),
    message: '불러오지 못했습니다.',
  },
])('목록 오류 $message 뒤 수동 ID와 초안을 유지한 채 재시도한다', async ({ failure, message }) => {
  const row = { productId: CATALOG_ID, name: '합성 상품', visible: true };
  let catalogReads = 0;
  const fetchImpl = vi.fn<typeof fetch>(async (path) => {
    if (path === LIVE_PATH) return ok(liveDraft(1));
    return catalogReads++ === 0 ? failure() : productCatalog([row]);
  });
  await render(liveEditor(fetchImpl));
  await changeText('편집 중인 문구');
  await openReferenceCatalog('상품');
  await fillReference('추가할 상품 ID', '33');
  expect(host.querySelector('[role="alert"]')?.textContent).toContain(message);
  expect(catalogOptions('상품')).toEqual([]);
  await click('다시 시도');
  expect(document.activeElement).toBe(referenceField('상품명 검색'));
  expect(catalogOptions('상품')).toHaveLength(1);
  expect(fetchImpl.mock.calls[1]?.[0]).toBe(fetchImpl.mock.calls[2]?.[0]);
  expect(referenceField('추가할 상품 ID').value).toBe('33');
  expect(textField().value).toBe('편집 중인 문구');
  expect(button('초안 저장').disabled).toBe(false);
  expect(replace).not.toHaveBeenCalled();
});

it('검색 교체, 목록 닫기와 추가 취소는 늦은 카탈로그 응답을 무시한다', async () => {
  const gates = [deferRequest(), deferRequest(), deferRequest()];
  const signals: (AbortSignal | null | undefined)[] = [];
  const fetchImpl = vi.fn<typeof fetch>(async (path, init) => {
    if (path === LIVE_PATH) return ok(liveDraft(1));
    const gate = gates[signals.length];
    signals.push(init?.signal);
    if (gate) await gate.promise;
    return productCatalog([
      { productId: CATALOG_ID, name: gate ? '오래된 요청' : '현재 요청', visible: true },
    ]);
  });
  await render(liveEditor(fetchImpl));
  await openReferenceCatalog('상품');
  await fillReference('추가할 상품 ID', '3');
  await fillReference('상품명 검색', '새 검색');
  await click('검색');
  expect(signals[0]?.aborted).toBe(true);
  const field = referenceField('상품명 검색');
  await act(async () =>
    field.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true })),
  );
  expect(signals[1]?.aborted).toBe(true);
  expect(referenceField('추가할 상품 ID').value).toBe('3');
  expect(document.activeElement).toBe(referenceField('추가할 상품 ID'));
  await click('상품 목록에서 찾기');
  await click('추가 취소');
  expect(signals[2]?.aborted).toBe(true);
  expect(document.activeElement).toBe(button('블록 추가'));
  await openReferenceCatalog('상품');
  expect(referenceField('추가할 상품 ID').value).toBe('');
  expect(referenceField('상품명 검색').value).toBe('');
  await act(async () => gates.forEach((gate) => gate.resolve()));
  expect(catalogOptions('상품').map((row) => row.textContent)).toEqual([
    `현재 요청ID ${CATALOG_ID} · 공개`,
  ]);
});

it('실제 편집기에서 409를 검토할 때 목록을 닫고 최신 초안을 적용할 때까지 변경을 유지한다', async () => {
  const pendingCatalog = deferRequest();
  let catalogReads = 0;
  let version = 1;
  const fetchImpl = vi.fn<typeof fetch>(async (path, init) => {
    if (path === LIVE_PATH) {
      if (init?.method === 'PUT') {
        version = 2;
        return Response.json(errorEnvelope(DRAFT_CONFLICT, '합성 버전 충돌'), { status: 409 });
      }
      return ok(liveDraft(version));
    }
    expect(path).toBe(LOOK_CATALOG);
    const first = catalogReads++ === 0;
    if (first) await pendingCatalog.promise;
    return ok({
      looks: [{ lookId: CATALOG_ID, title: first ? '오래된 룩' : '현재 룩', visible: true }],
    });
  });
  await render(liveEditor(fetchImpl));
  await changeText('저장할 초안 변경');
  await openReferenceCatalog('룩');
  await fillReference('추가할 룩 ID', '5');
  await click('초안 저장');
  expect(fetchImpl.mock.calls[1]?.[1]?.signal?.aborted).toBe(true);
  expect(host.textContent).toContain('다른 저장 요청과 충돌했습니다.');
  expect(host.textContent).toContain('최신 버전 2');
  expect(textField().value).toBe('저장할 초안 변경');
  expect(referenceField('추가할 룩 ID').value).toBe('5');
  expect(referenceField('추가할 룩 ID').readOnly).toBe(true);
  expect(catalogOptions('룩')).toEqual([]);
  await act(async () => pendingCatalog.resolve());
  await click('최신 초안 적용');
  expect(host.textContent).toContain('초안 버전 2');
  expect(textField().value).toBe('봄 기획전');
  expect(referenceField('추가할 룩 ID').readOnly).toBe(false);
  expect(button('룩 목록에서 찾기').getAttribute('aria-expanded')).toBe('false');
  await click('룩 목록에서 찾기');
  expect(catalogOptions('룩')[0]?.textContent).toContain('현재 룩');
  expect(methods(fetchImpl)).toEqual(['GET', 'GET', 'PUT', 'GET', 'GET']);
});

it.each(REFERENCES)(
  '실제 편집기에서 $name 참조를 추가하고 거부된 ID를 수정해 저장한 버전만 게시한다',
  async ({ type, name, idField, missingCode }) => {
    const missingId = '9007199254740996';
    const referenceId = '9223372036854775807';
    const addLabel = `추가할 ${name} ID`;
    const editLabel = `${name} 참조 ID`;
    const addButton = `${name} 블록 추가`;
    const source = { schemaVersion: 1, blocks: [sampleBlocks[0]!.block] };
    let draft = liveDraft(1, JSON.stringify(source));
    const fetchImpl = vi.fn<typeof fetch>(async (path, init) => {
      if (path === LIVE_PATH && init?.method === 'GET') return ok(draft);
      if (path === LIVE_PATH && init?.method === 'PUT') {
        const request = JSON.parse(String(init.body));
        if (JSON.parse(request.documentJson).blocks[1][idField] === missingId) {
          return Response.json(errorEnvelope(missingCode, '합성 참조 없음'), { status: 400 });
        }
        draft = liveDraft(2, request.documentJson);
        return ok(draft);
      }
      if (path === `${LIVE_PATH}/publication` && init?.method === 'POST') {
        return ok(publication(draft.version));
      }
      throw new Error(`예상 밖 요청: ${init?.method} ${String(path)}`);
    });
    await render(liveEditor(fetchImpl));

    await click('블록 추가');
    await click(`${name} 참조 추가`);
    expect(host.textContent).toContain(
      type === 'look'
        ? '룩 기능이 켜져 있을 때 공개 상태인 룩이 공개 페이지에 표시됩니다.'
        : '공개 페이지에는 공개 상태인 상품이 표시됩니다.',
    );
    expect(document.activeElement).toBe(referenceField(addLabel));
    expect(button(addButton).disabled).toBe(true);
    await fillReference(addLabel, 'https://example.invalid/image');
    expect(referenceField(addLabel).getAttribute('aria-invalid')).toBe('true');
    expect(button(addButton).disabled).toBe(true);
    expect(renderedDocument()).toEqual(source);
    expect(methods(fetchImpl)).toEqual(['GET']);

    await fillReference(addLabel, missingId);
    await click(addButton);
    expect(document.activeElement).toBe(button(`${name} 참조 순서 바꾸기`));
    expect(button('초안 1번 게시').disabled).toBe(true);
    for (const invalidId of ['', '0', '-1', '01', ' 1', '1 ', '1e2', '9223372036854775808']) {
      await fillReference(editLabel, invalidId);
      expect(referenceField(editLabel).getAttribute('aria-invalid')).toBe('true');
      expect(button('초안 저장').disabled).toBe(true);
    }
    expect(methods(fetchImpl)).toEqual(['GET']);

    await changeSpan('7', `${name} 참조 PC 칸 수`);
    expect(spanControl(`${name} 참조 모바일 칸 수`).value).toBe('12');
    await changeSpan('5', `${name} 참조 모바일 칸 수`);
    await changeText('저장 중인 소개 문구');
    await fillReference(editLabel, missingId);
    await click('초안 저장');
    expect(host.textContent).toContain(
      `참조한 ${name}을 찾을 수 없습니다. ${name} ID를 확인한 뒤 다시 저장해 주세요.`,
    );
    expect(referenceField(editLabel).value).toBe(missingId);
    expect(referenceField(editLabel).readOnly).toBe(false);
    expect(textField().value).toBe('저장 중인 소개 문구');
    expect(host.textContent).toContain('초안 버전 1');
    expect(button('초안 1번 게시').disabled).toBe(true);
    expect(methods(fetchImpl)).toEqual(['GET', 'PUT']);

    await fillReference(editLabel, referenceId);
    await click('초안 저장');
    await click('최신 초안 조회');
    const saved = {
      schemaVersion: 1,
      blocks: [
        {
          ...source.blocks[0],
          runs: [
            { text: '저장 중인 소개 문구', marks: ['bold'] },
            { text: ' · 상품과 룩을 한 페이지에서 소개합니다.', marks: [] },
          ],
        },
        { type, desktopSpan: 7, mobileSpan: 5, [idField]: referenceId },
      ],
    };
    expect(renderedDocument()).toEqual(saved);
    expect(referenceField(editLabel).value).toBe(referenceId);
    expect(JSON.parse(String(fetchImpl.mock.calls[2]?.[1]?.body))).toEqual({
      expectedVersion: 1,
      title: draft.title,
      documentJson: JSON.stringify(saved),
    });
    await click('초안 2번 게시');
    expect(fetchImpl.mock.calls.at(-1)).toEqual([
      `${LIVE_PATH}/publication`,
      expect.objectContaining({ method: 'POST', body: '{"expectedVersion":2}' }),
    ]);
    expect(methods(fetchImpl)).toEqual(['GET', 'PUT', 'PUT', 'GET', 'POST']);
  },
);

it('중첩 룩 참조를 바꿔 초안을 다시 열어도 고정 미리보기 스타일과 이웃 서식을 유지한다', async () => {
  const text = {
    type: 'text',
    desktopSpan: 5,
    mobileSpan: 8,
    runs: [
      { text: '기존 소개', marks: ['bold'] },
      { text: ' · ', marks: [] },
      { text: '두 단어 강조', marks: ['italic'] },
    ],
  } satisfies Block;
  const look = {
    type: 'look',
    desktopSpan: 7,
    mobileSpan: 4,
    lookId: '9007199254740992',
  } satisfies Block;
  const group = {
    type: 'group',
    desktopSpan: 10,
    mobileSpan: 12,
    children: [text, look],
  } satisfies Block;
  const outerGroup = {
    type: 'group',
    desktopSpan: 12,
    mobileSpan: 12,
    children: [group],
  } satisfies Block;
  const replacementId = '9007199254740993';
  const source: PageDocument = { schemaVersion: 1, blocks: [outerGroup] };
  const expected: PageDocument = {
    ...source,
    blocks: [
      {
        ...outerGroup,
        children: [{ ...group, children: [text, { ...look, lookId: replacementId }] }],
      },
    ],
  };
  let draft = liveDraft(1, JSON.stringify(source));
  const fetchImpl = vi.fn<typeof fetch>(async (path, init) => {
    if (path === LIVE_PATH && init?.method === 'GET') return ok(draft);
    if (path === LIVE_PATH && init?.method === 'PUT') {
      const { documentJson } = JSON.parse(String(init.body));
      draft = liveDraft(2, documentJson);
      return ok(draft);
    }
    throw new Error(`예상 밖 요청: ${init?.method} ${String(path)}`);
  });
  const label = '그룹 하위 블록 1 하위 블록 2 룩 참조 ID';

  function expectPreview(lookId: string) {
    const [previewText, previewLook] = host.querySelectorAll<HTMLElement>(
      '[data-testid="grid-preview-group-grid"] [data-testid="grid-preview-group-grid"] > [data-block-type]',
    );
    expect([previewText?.dataset.blockType, previewLook?.dataset.blockType]).toEqual([
      'text',
      'look',
    ]);
    expect(previewLook?.classList.contains('rounded-none')).toBe(true);
    expect(previewLook?.style.getPropertyValue('--desktop-span')).toBe('7');
    expect(previewLook?.style.getPropertyValue('--mobile-span')).toBe('4');
    expect(previewLook?.textContent).toContain(lookId);
    const body = previewText?.querySelector('p.text-base.leading-normal');
    expect(body?.textContent).toBe('기존 소개 · 두 단어 강조');
    expect(body?.querySelector('strong')?.textContent).toBe('기존 소개');
    expect(body?.querySelector('em')?.textContent).toBe('두 단어 강조');
  }

  await render(liveEditor(fetchImpl));
  expect(referenceField(label).value).toBe(look.lookId);
  expectPreview(look.lookId);

  await fillReference(label, replacementId);
  expectPreview(replacementId);
  await click('초안 저장');
  expect(JSON.parse(String(fetchImpl.mock.calls[1]?.[1]?.body))).toEqual({
    expectedVersion: 1,
    title: draft.title,
    documentJson: JSON.stringify(expected),
  });

  await render(null);
  await render(liveEditor(fetchImpl));
  expect(methods(fetchImpl)).toEqual(['GET', 'PUT', 'GET']);
  expect(host.textContent).toContain('초안 버전 2');
  expect(button('초안 저장').disabled).toBe(true);
  expect(referenceField(label).value).toBe(replacementId);
  expect(renderedDocument()).toEqual(expected);
  expectPreview(replacementId);
});

it.each(REFERENCES)(
  '저장 다음에 $name 참조가 사라져 게시가 거절되면 ID를 고쳐 다시 게시할 수 있다',
  async ({ type, name, idField, missingCode }) => {
    const replacementId = '9223372036854775806';
    const document = toDocument(
      sampleBlocks.filter(({ block }) => block.type === 'text' || block.type === type),
    );
    const updated = {
      ...document,
      blocks: document.blocks.map((block) =>
        block.type === type ? { ...block, [idField]: replacementId } : block,
      ),
    };
    const fetchImpl = vi.fn<typeof fetch>();
    fetchImpl
      .mockResolvedValueOnce(ok(liveDraft(2, JSON.stringify(document))))
      .mockResolvedValueOnce(
        Response.json(errorEnvelope(missingCode, '합성 참조 없음'), { status: 400 }),
      )
      .mockResolvedValueOnce(ok(liveDraft(3, JSON.stringify(updated))))
      .mockResolvedValueOnce(ok(publication(3)));
    await render(liveEditor(fetchImpl));

    await click('초안 2번 게시');
    expect(host.textContent).toContain(`참조한 ${name}을 찾을 수 없어 게시하지 못했습니다.`);
    const editLabel = `${name} 참조 ID`;
    expect(referenceField(editLabel).readOnly).toBe(false);
    expect(renderedDocument()).toEqual(document);
    expect(host.textContent).toContain('초안 버전 2');
    await fillReference(editLabel, replacementId);
    expect(button('초안 2번 게시').disabled).toBe(true);
    await click('초안 저장');
    await click('초안 3번 게시');
    expect(renderedDocument()).toEqual(updated);
    expect(host.textContent).toContain('초안 3번을 게시했습니다.');
    expect(fetchImpl.mock.calls).toEqual([
      [LIVE_PATH, expect.objectContaining({ method: 'GET' })],
      [
        `${LIVE_PATH}/publication`,
        expect.objectContaining({ method: 'POST', body: '{"expectedVersion":2}' }),
      ],
      [
        LIVE_PATH,
        expect.objectContaining({
          method: 'PUT',
          body: JSON.stringify({
            expectedVersion: 2,
            title: liveDraft(2).title,
            documentJson: JSON.stringify(updated),
          }),
        }),
      ],
      [
        `${LIVE_PATH}/publication`,
        expect.objectContaining({ method: 'POST', body: '{"expectedVersion":3}' }),
      ],
    ]);
  },
);

it.each([
  { status: 409, code: DRAFT_CONFLICT, message: '다른 저장 요청과 충돌했습니다.' },
  { status: 503, code: 'BFF_002', message: '저장 결과를 확인하지 못했습니다.' },
])('룩 편집에서 저장 $status 후 입력과 초안 버전을 보존한다', async ({ status, code, message }) => {
  const initialDocument = JSON.stringify(toDocument(sampleBlocks));
  const draft = liveDraft(1, initialDocument);
  const fetchImpl = vi.fn<typeof fetch>();
  fetchImpl
    .mockResolvedValueOnce(ok(draft))
    .mockResolvedValueOnce(Response.json(errorEnvelope(code, '합성 저장 실패'), { status }))
    .mockResolvedValueOnce(ok(draft));
  await render(liveEditor(fetchImpl));

  const editLabel = '룩 참조 ID';
  const editedId = '9007199254740993';
  await fillReference(editLabel, editedId);
  await changeSpan('8', '룩 참조 PC 칸 수');
  await changeSpan('3', '룩 참조 모바일 칸 수');
  await click('초안 저장');

  expect(host.textContent).toContain(message);
  expect(host.textContent).toContain('초안 버전 1');
  expect(referenceField(editLabel).value).toBe(editedId);
  expect(spanControl('룩 참조 PC 칸 수').value).toBe('8');
  expect(spanControl('룩 참조 모바일 칸 수').value).toBe('3');
  if (status === 503) {
    expect(methods(fetchImpl)).toEqual(['GET', 'PUT']);
    expect(referenceField(editLabel).readOnly).toBe(true);
    expect(button('초안 저장').disabled).toBe(true);
    await click('최신 초안 조회');
  }
  expect(methods(fetchImpl)).toEqual(['GET', 'PUT', 'GET']);
  expect(host.textContent).toContain('초안 버전 1');
  expect(referenceField(editLabel).value).toBe(editedId);
  expect(referenceField(editLabel).readOnly).toBe(false);
  expect(button('초안 저장').disabled).toBe(false);
});

it('실제 페이지 ID로 게시한 뒤 과거 게시본을 새 초안으로 복원하고 다시 게시한다', async () => {
  const original = toDocument(sampleBlocks);
  const italic = updateTextMark(sampleBlocks, 'intro', 0, 'italic', true);
  const unbolded = updateTextMark(italic, 'intro', 0, 'bold', false);
  const second = toDocument(updateBlockSpan(unbolded, 'intro', 'desktopSpan', 3));
  let draft = liveDraft(2, JSON.stringify(second));
  const records = [publication(1)];
  const mutations: [path: string, body: unknown][] = [];
  const fetchImpl = vi.fn<typeof fetch>(async (path, init) => {
    if (path === LIVE_PATH && init?.method === 'GET') return ok(draft);
    if (path === `${LIVE_PATH}/publications?page=0&size=20` && init?.method === 'GET') {
      expect(init.cache).toBe('no-store');
      return historyPage(records);
    }
    if (path === `${LIVE_PATH}/versions/1` && init?.method === 'GET') {
      expect(init.cache).toBe('no-store');
      return ok(liveDraft(1));
    }
    if (init?.method === 'POST' && typeof path === 'string') {
      mutations.push([path, JSON.parse(String(init.body))]);
      if (path === `${LIVE_PATH}/publication`) {
        const record = publication(draft.version);
        records.unshift(record);
        return ok(record);
      }
      if (path === `${LIVE_PATH}/publications/1/restoration`) {
        draft = liveDraft(3);
        return ok(draft);
      }
    }
    throw new Error(`예상 밖 요청: ${init?.method} ${String(path)}`);
  });
  await render(liveEditor(fetchImpl));
  expect(host.querySelector('main')).toBeNull();
  await click('블록 추가');
  expect(host.textContent).not.toContain('샘플 상품 추가');
  expect(host.textContent).not.toContain('샘플 룩 추가');
  expect(button('그룹 추가').disabled).toBe(false);
  await click('추가 취소');
  await click('게시 이력 조회');
  expect(host.textContent).toContain('최근 확인한 게시본 1번');
  await changeSpan('5', '소개 문구 PC 칸 수');
  await click('1번 게시본 복원 검토');
  expect(button('초안 2번 게시').disabled).toBe(true);
  expect(button('1번 게시본을 초안으로 복원').disabled).toBe(true);
  await click('복원 취소');
  expect(document.activeElement).toBe(button('1번 게시본 복원 검토'));
  expect(spanControl('소개 문구 PC 칸 수').value).toBe('5');
  expect(mutations).toHaveLength(0);
  await changeSpan('3', '소개 문구 PC 칸 수');

  await click('초안 2번 게시');
  expect(host.textContent).toContain('최근 확인한 게시본 2번');
  expect(renderedDocument()).toEqual(second);
  await click('768 px');
  const draftPreview = host.querySelector<HTMLElement>(
    'section:has([aria-label="미리보기 폭"]) [data-testid="grid-preview-viewport"]',
  );
  expect(draftPreview?.dataset.previewLayout).toBe('desktop');
  await click('게시 이력 조회');
  await click('1번 게시본 복원 검토');
  expect(mutations).toHaveLength(1);
  await click('모바일');
  const restorationPreview = host.querySelector<HTMLElement>(
    'section:has([aria-label="복원 미리보기 배치"]) [data-testid="grid-preview-viewport"]',
  );
  expect(restorationPreview?.dataset.previewLayout).toBe('mobile');
  expect(restorationPreview?.style.width).toBe('390px');
  expect(restorationPreview?.querySelector('strong')?.textContent).toBe('봄 기획전');
  expect(markCheckbox('소개 문구 텍스트 1 굵게').checked).toBe(false);
  expect(markCheckbox('소개 문구 텍스트 1 기울임').checked).toBe(true);
  expect(draftPreview?.dataset.previewLayout).toBe('desktop');
  expect(renderedDocument()).toEqual(second);
  await click('1번 게시본을 초안으로 복원');
  expect(host.textContent).toContain('초안 버전 3');
  expect(host.textContent).toContain('최근 확인한 게시본 2번');
  expect(renderedDocument()).toEqual(original);
  expect(markCheckbox('소개 문구 텍스트 1 굵게').checked).toBe(true);
  expect(markCheckbox('소개 문구 텍스트 1 기울임').checked).toBe(false);
  expect(draftPreview?.dataset.previewLayout).toBe('desktop');
  expect(button('768 px').getAttribute('aria-pressed')).toBe('true');
  expect(button('초안 저장').disabled).toBe(true);
  await click('초안 3번 게시');
  expect(host.textContent).toContain('최근 확인한 게시본 3번');
  expect(mutations).toEqual([
    [`${LIVE_PATH}/publication`, { expectedVersion: 2 }],
    [`${LIVE_PATH}/publications/1/restoration`, { expectedVersion: 2 }],
    [`${LIVE_PATH}/publication`, { expectedVersion: 3 }],
  ]);
});

it('복원 POST의 409는 최신 GET만 실행하고 새 버전을 적용할 때까지 복원을 막는다', async () => {
  const fetchImpl = vi.fn<typeof fetch>();
  fetchImpl
    .mockResolvedValueOnce(ok(liveDraft(2)))
    .mockResolvedValueOnce(historyPage([publication(1)]))
    .mockResolvedValueOnce(ok(liveDraft(1)))
    .mockResolvedValueOnce(
      Response.json(errorEnvelope(DRAFT_CONFLICT, '합성 경합'), { status: 409 }),
    )
    .mockResolvedValueOnce(ok(liveDraft(3)))
    .mockResolvedValueOnce(historyPage([publication(1)]))
    .mockResolvedValueOnce(ok(liveDraft(1)))
    .mockResolvedValueOnce(ok(liveDraft(4)));
  await render(liveEditor(fetchImpl));
  await click('게시 이력 조회');
  await click('1번 게시본 복원 검토');
  await click('1번 게시본을 초안으로 복원');
  expect(methods(fetchImpl)).toEqual(['GET', 'GET', 'GET', 'POST', 'GET']);
  expect(host.textContent).toContain('다른 복원 요청과 충돌했습니다.');
  expect(host.textContent).toContain('최신 버전 3');
  expect(button('1번 게시본 복원 검토').disabled).toBe(true);
  expect(button('초안 2번 게시').disabled).toBe(true);
  await click('게시 이력 조회');
  expect(host.textContent).toContain('다른 복원 요청과 충돌했습니다.');
  await click('최신 초안 적용');
  expect(host.querySelector('[data-preview-layout]')).toBeNull();
  await click('1번 게시본 복원 검토');
  expect(host.textContent).toContain('저장된 초안 3번을 기준으로 복원합니다.');
  await click('1번 게시본을 초안으로 복원');
  expect(fetchImpl.mock.calls.at(-1)).toEqual([
    `${LIVE_PATH}/publications/1/restoration`,
    expect.objectContaining({ method: 'POST', body: '{"expectedVersion":3}' }),
  ]);
  expect(host.textContent).toContain('초안 버전 4');
});

it.each([
  [401, '로그인이 만료되었습니다.'],
  [403, '이 기능을 사용할 권한이 없습니다.'],
])('초안 조회가 %i면 게시 조작을 표시하지 않는다', async (status, message) => {
  const fetchImpl = vi
    .fn<typeof fetch>()
    .mockResolvedValue(Response.json(errorEnvelope('SECURITY', '원본 메시지'), { status }));
  await render(liveEditor(fetchImpl));
  expect(host.textContent).toContain(message);
  expect(host.textContent).not.toContain('게시 및 복원');
  expect(methods(fetchImpl)).toEqual(['GET']);
});

it.each([
  [401, '로그인이 만료되어 게시하지 못했습니다.'],
  [403, '게시할 권한이 없습니다.'],
])(
  '게시 요청이 %i면 편집 데이터를 보존하고 재조회 전 다시 쓰지 않는다',
  async (status, message) => {
    const fetchImpl = vi
      .fn<typeof fetch>()
      .mockResolvedValueOnce(ok(liveDraft(2)))
      .mockResolvedValueOnce(Response.json(errorEnvelope('SECURITY', '원본 메시지'), { status }));
    await render(liveEditor(fetchImpl));
    await click('초안 2번 게시');
    expect(host.textContent).toContain(message);
    expect(host.textContent).not.toContain('최근 확인한 게시본');
    expect(renderedDocument()).toEqual(toDocument(sampleBlocks));
    expect(button('초안 2번 게시').disabled).toBe(true);
    expect(methods(fetchImpl)).toEqual(['GET', 'POST']);
  },
);

it('이미 최신인 게시본의 복원 응답은 초안 버전을 올리지 않는다', async () => {
  const fetchImpl = vi
    .fn<typeof fetch>()
    .mockResolvedValueOnce(ok(liveDraft(2)))
    .mockResolvedValueOnce(historyPage([publication(2)]))
    .mockResolvedValueOnce(ok(liveDraft(2)))
    .mockResolvedValueOnce(ok(liveDraft(2)));
  await render(liveEditor(fetchImpl));
  await click('게시 이력 조회');
  await click('2번 게시본 복원 검토');
  await click('2번 게시본을 초안으로 복원');
  expect(host.textContent).toContain('선택한 게시본이 이미 최신 초안입니다.');
  expect(host.textContent).toContain('초안 버전 2');
  expect(host.textContent).toContain('최근 확인한 게시본 2번');
});

it.each([
  ['다른 페이지', { ...liveDraft(3), pageId: '1' }],
  ['선택 원문과 다른 문서', liveDraft(3, JSON.stringify({ schemaVersion: 1, blocks: [] }))],
  ['선택 제목과 다른 제목', { ...liveDraft(3), title: '다른 합성 제목' }],
])('%s의 복원 응답은 편집 초안에 적용하지 않는다', async (_reason, response) => {
  const fetchImpl = vi
    .fn<typeof fetch>()
    .mockResolvedValueOnce(ok(liveDraft(2)))
    .mockResolvedValueOnce(historyPage([publication(1)]))
    .mockResolvedValueOnce(ok(liveDraft(1)))
    .mockResolvedValueOnce(ok(response));
  await render(liveEditor(fetchImpl));
  await click('게시 이력 조회');
  await click('1번 게시본 복원 검토');
  await click('1번 게시본을 초안으로 복원');
  expect(host.textContent).toContain('복원 결과를 확인하지 못했습니다.');
  expect(host.textContent).toContain('초안 버전 2');
  expect(button('초안 2번 게시').disabled).toBe(true);
  expect(methods(fetchImpl)).toEqual(['GET', 'GET', 'GET', 'POST']);
});

it.each([
  [401, '로그인이 만료되었습니다.'],
  [403, '게시본 문서를 조회할 권한이 없습니다.'],
])('복원 대상 문서 조회가 %i면 확인과 쓰기를 열지 않는다', async (status, message) => {
  const fetchImpl = vi
    .fn<typeof fetch>()
    .mockResolvedValueOnce(ok(liveDraft(2)))
    .mockResolvedValueOnce(historyPage([publication(1)]))
    .mockResolvedValueOnce(Response.json(errorEnvelope('SECURITY', '원본 메시지'), { status }));
  await render(liveEditor(fetchImpl));

  await click('게시 이력 조회');
  await click('1번 게시본 복원 검토');
  expect(host.textContent).toContain(message);
  expect(document.activeElement?.textContent).toBe('게시 및 복원');
  expect(host.querySelector('[data-preview-layout]')).toBeNull();
  expect(host.textContent).not.toContain('최근 확인한 게시본');
  expect(button('초안 2번 게시').disabled).toBe(true);
  expect(renderedDocument()).toEqual(toDocument(sampleBlocks));
  expect(methods(fetchImpl)).toEqual(['GET', 'GET', 'GET']);
});

it.each([
  [401, '로그인이 만료되어 복원하지 못했습니다.'],
  [403, '복원할 권한이 없습니다.'],
])('복원 확인 POST가 %i면 보고 있던 초안을 보존하고 재요청을 막는다', async (status, message) => {
  const fetchImpl = vi
    .fn<typeof fetch>()
    .mockResolvedValueOnce(ok(liveDraft(2)))
    .mockResolvedValueOnce(historyPage([publication(1)]))
    .mockResolvedValueOnce(ok(liveDraft(1)))
    .mockResolvedValueOnce(Response.json(errorEnvelope('SECURITY', '원본 메시지'), { status }));
  await render(liveEditor(fetchImpl));

  await click('게시 이력 조회');
  await click('1번 게시본 복원 검토');
  await click('1번 게시본을 초안으로 복원');
  expect(host.textContent).toContain(message);
  expect(host.querySelector('[data-preview-layout]')).toBeNull();
  expect(host.textContent).toContain('초안 버전 2');
  expect(renderedDocument()).toEqual(toDocument(sampleBlocks));
  expect(button('초안 2번 게시').disabled).toBe(true);
  expect(methods(fetchImpl)).toEqual(['GET', 'GET', 'GET', 'POST']);
});

it('현재 빌더가 해석할 수 없는 게시본은 확인 버튼을 열지 않는다', async () => {
  const fetchImpl = vi
    .fn<typeof fetch>()
    .mockResolvedValueOnce(ok(liveDraft(2)))
    .mockResolvedValueOnce(historyPage([publication(1)]))
    .mockResolvedValueOnce(
      ok({ ...liveDraft(1), schemaVersion: 3, documentJson: '{"schemaVersion":3,"blocks":[]}' }),
    );
  await render(liveEditor(fetchImpl));

  await click('게시 이력 조회');
  await click('1번 게시본 복원 검토');
  expect(host.textContent).toContain('이 게시본은 현재 빌더에서 미리볼 수 없습니다.');
  expect(document.activeElement?.textContent).toBe('게시 및 복원');
  expect(host.querySelector('[data-preview-layout]')).toBeNull();
  expect(host.textContent).not.toContain('초안으로 복원');
  expect(methods(fetchImpl)).toEqual(['GET', 'GET', 'GET']);
});

it('열린 초안의 재조회 권한이 사라지면 편집을 보존하고 게시 조작을 막는다', async () => {
  const fetchImpl = vi
    .fn<typeof fetch>()
    .mockResolvedValueOnce(ok(liveDraft(2)))
    .mockResolvedValueOnce(
      Response.json(errorEnvelope('SECURITY_005', '원본 메시지'), { status: 403 }),
    );
  await render(liveEditor(fetchImpl));
  await changeSpan('5');
  const edited = renderedDocument();
  await click('최신 초안 조회');
  expect(host.textContent).toContain('최신 초안을 조회할 권한이 없습니다.');
  expect(renderedDocument()).toEqual(edited);
  expect(button('초안 2번 게시').disabled).toBe(true);
});

it('실제 페이지의 문서 버전 이력과 게시 이력을 다른 경로에서 조회한다', async () => {
  const current = liveDraft(2);
  const previous = liveDraft(1);
  const fetchImpl = vi
    .fn<typeof fetch>()
    .mockResolvedValueOnce(ok(current))
    .mockResolvedValueOnce(historyPage([current, previous]))
    .mockResolvedValueOnce(ok(previous))
    .mockResolvedValueOnce(historyPage([publication(1)]));
  await render(liveEditor(fetchImpl));
  await click('버전 이력 조회');
  await click('1번 버전 문서 보기');
  expect(host.textContent).toContain('1번 버전 문서 · 저장된 합성 페이지');
  await click('게시 이력 조회');
  expect(host.textContent).toContain('최근 확인한 게시본 1번');
  expect(fetchImpl.mock.calls.map(([path]) => path)).toEqual([
    LIVE_PATH,
    `${LIVE_PATH}/versions?page=0&size=20`,
    `${LIVE_PATH}/versions/1`,
    `${LIVE_PATH}/publications?page=0&size=20`,
  ]);
  expect(
    fetchImpl.mock.calls.every(([, init]) => init?.method === 'GET' && init.cache === 'no-store'),
  ).toBe(true);
});

it.each(['목록', '상세'] as const)(
  '실제 페이지 전환 뒤 이전 페이지의 늦은 버전 이력 %s 응답을 반영하지 않는다',
  async (pending) => {
    function textDocument(text: string, desktopSpan: number, mobileSpan: number): PageDocument {
      return {
        schemaVersion: 1,
        blocks: [{ type: 'text', desktopSpan, mobileSpan, runs: [{ text, marks: [] }] }],
      };
    }

    const first = {
      ...liveDraft(4, JSON.stringify(textDocument('첫 페이지 초안 문구', 10, 6))),
      slug: 'first-grid-page',
      title: '첫 페이지 초안 제목',
    };
    const firstVersion = {
      ...first,
      version: 3,
      title: '첫 페이지의 저장 제목',
      documentJson: JSON.stringify(textDocument('첫 페이지의 저장 문구', 8, 3), null, 2),
    };
    const secondDocument = textDocument('둘째 페이지 초안 문구', 7, 5);
    const second = {
      ...liveDraft(8, JSON.stringify(secondDocument)),
      pageId: '9223372036854775807',
      slug: 'second-grid-page',
      title: '둘째 페이지 초안 제목',
    };
    const secondVersion = {
      ...second,
      version: 6,
      title: '둘째 페이지의 저장 제목',
      documentJson: JSON.stringify(textDocument('둘째 페이지의 저장 문구', 9, 4), null, 2) + '\n',
    };
    const late = deferRequest();
    const lateList = pending === '목록';
    const fetchImpl = vi
      .fn<typeof fetch>()
      .mockResolvedValueOnce(ok(first))
      .mockResolvedValueOnce(historyPage([first, firstVersion]))
      .mockResolvedValueOnce(ok(firstVersion))
      .mockImplementationOnce(async () => {
        // 취소된 신호와 별도로 응답을 전달하는 전송을 재현한다.
        await late.promise;
        return lateList ? historyPage([first, firstVersion]) : ok(firstVersion);
      })
      .mockResolvedValueOnce(ok(second))
      .mockResolvedValueOnce(historyPage([second, secondVersion]))
      .mockResolvedValueOnce(ok(secondVersion));
    vi.stubGlobal('fetch', fetchImpl);

    async function openPage(pageId: string) {
      await render(
        await AdminPageDocument({
          params: Promise.resolve({ pageId }),
          searchParams: Promise.resolve({}),
        }),
      );
    }

    function history() {
      const section = button('버전 이력 조회').closest('section');
      if (!section) throw new Error('문서 버전 이력 영역이 없습니다.');
      return section;
    }
    const versionList = '[aria-label="저장된 문서 버전"]';
    const preview = '[data-testid="grid-preview-viewport"]';

    await openPage(first.pageId);
    await click('버전 이력 조회');
    await click('3번 버전 문서 보기');
    expect(history().querySelector('pre')?.textContent).toBe(firstVersion.documentJson);
    expect(history().querySelector(preview)?.textContent).toBe('첫 페이지의 저장 문구');
    const firstHistory = history();
    await click(lateList ? '버전 이력 조회' : '3번 버전 문서 보기');
    const oldSignal = fetchImpl.mock.calls[3]?.[1]?.signal;
    expect(oldSignal?.aborted).toBe(false);
    expect(history().querySelector(versionList)?.textContent).toContain(firstVersion.title);

    await openPage(second.pageId);
    expect(oldSignal?.aborted).toBe(true);
    expect(history()).not.toBe(firstHistory);
    expect(history().querySelector(versionList)).toBeNull();
    expect(history().querySelector(`h3, pre, ${preview}`)).toBeNull();
    await click('버전 이력 조회');
    await click('6번 버전 문서 보기');

    function expectSecondHistory() {
      const section = history();
      expect(
        [...section.querySelectorAll(`${versionList} li p`)].map((row) => row.textContent),
      ).toEqual(['8번 버전 · 둘째 페이지 초안 제목', '6번 버전 · 둘째 페이지의 저장 제목']);
      expect(section.querySelector('h3')?.textContent).toBe(
        '6번 버전 문서 · 둘째 페이지의 저장 제목',
      );
      expect(section.querySelector('pre')?.textContent).toBe(secondVersion.documentJson);
      const block = section.querySelector<HTMLElement>(`${preview} [data-block-type="text"]`);
      expect(block?.textContent).toBe('둘째 페이지의 저장 문구');
      expect(block?.style.getPropertyValue('--desktop-span')).toBe('9');
      expect(block?.style.getPropertyValue('--mobile-span')).toBe('4');
    }

    expectSecondHistory();
    await act(async () => late.resolve());
    expectSecondHistory();
    expect(host.textContent).not.toContain('첫 페이지');
    expect(host.querySelector('header')?.textContent).toContain(second.title);
    expect(host.querySelector('header')?.textContent).toContain('초안 버전 8');
    expect(renderedDocument()).toEqual(secondDocument);

    for (const [preset, layout] of [
      ['1440 px', 'desktop'],
      ['390 px', 'mobile'],
    ] as const) {
      await click(preset);
      const viewport = host.querySelector<HTMLElement>(
        `section:has([aria-label="미리보기 폭"]) ${preview}`,
      );
      const block = viewport?.querySelector<HTMLElement>('[data-block-type="text"]');
      expect(viewport?.dataset.previewLayout).toBe(layout);
      expect(block?.textContent).toBe('둘째 페이지 초안 문구');
      expect(block?.style.getPropertyValue('--desktop-span')).toBe('7');
      expect(block?.style.getPropertyValue('--mobile-span')).toBe('5');
      expectSecondHistory();
    }

    const secondPath = `/api/v1/admin/pages/${second.pageId}`;
    const firstList = `${LIVE_PATH}/versions?page=0&size=20`;
    const firstDetail = `${LIVE_PATH}/versions/3`;
    expect(fetchImpl.mock.calls.map(([path, init]) => [path, init?.method, init?.cache])).toEqual(
      [
        LIVE_PATH,
        firstList,
        firstDetail,
        lateList ? firstList : firstDetail,
        secondPath,
        `${secondPath}/versions?page=0&size=20`,
        `${secondPath}/versions/6`,
      ].map((path) => [path, 'GET', 'no-store']),
    );
  },
);

const MEANINGFUL_ASSET = '0f8fad5b-d9cb-469f-a165-70867728950e';
const DECORATIVE_ASSET = '7c9e6679-7425-40de-944b-e07fc1f90ae7';
const IMAGE_ALT = { ko: '봄 기획전 대표 사진', en: 'Spring collection hero photo' };
const IMAGE_DOCUMENT: PageDocument = {
  schemaVersion: 2,
  blocks: [
    {
      type: 'text',
      desktopSpan: 12,
      mobileSpan: 12,
      runs: [{ text: '이미지 소개', marks: ['bold'] }],
    },
    {
      type: 'image',
      desktopSpan: 6,
      mobileSpan: 12,
      assetId: MEANINGFUL_ASSET,
      decorative: false,
      alt: IMAGE_ALT,
    },
    {
      type: 'group',
      desktopSpan: 12,
      mobileSpan: 12,
      children: [
        {
          type: 'image',
          desktopSpan: 4,
          mobileSpan: 6,
          assetId: DECORATIVE_ASSET,
          decorative: true,
        },
      ],
    },
  ],
};

function imageDraft(version: number, document: PageDocument = IMAGE_DOCUMENT) {
  return { ...liveDraft(version, JSON.stringify(document)), schemaVersion: 2 };
}

/** 이미지 미리보기 GET은 따로 답하고, 그 밖의 요청은 순서대로 준비한 응답을 쓴다 */
function withImages(documentRequests: ReturnType<typeof vi.fn<typeof fetch>>) {
  const assetPaths: string[] = [];
  const fetchImpl = vi.fn<typeof fetch>(async (input, init) => {
    const path = String(input);
    if (path.startsWith(`${LIVE_PATH}/assets/`)) {
      assetPaths.push(path);
      return new Response(new Uint8Array([0x89, 0x50, 0x4e, 0x47]), {
        headers: { 'content-type': 'image/png' },
      });
    }
    return documentRequests(input, init);
  });
  return { fetchImpl, assetPaths };
}

function stubObjectUrls() {
  let next = 0;
  const createObjectURL = vi.fn(() => `blob:page-image-${++next}`);
  const revokeObjectURL = vi.fn<(url: string) => void>();
  vi.stubGlobal('URL', Object.assign(class extends URL {}, { createObjectURL, revokeObjectURL }));
  return { createObjectURL, revokeObjectURL };
}

function previewImages(selector = 'section:has([aria-label="미리보기 폭"])') {
  return [...host.querySelectorAll<HTMLImageElement>(`${selector} img`)].map((image) => [
    image.getAttribute('src'),
    image.getAttribute('alt'),
  ]);
}

const REJECTIONS = [
  { code: 'PAGE_DOCUMENT_104' },
  { code: 'PAGE_DOCUMENT_105' },
  { code: 'PAGE_DOCUMENT_112' },
] as const;

it('스키마 2 초안을 열어 이미지를 미리보고 배치·문구만 바꿔 스키마 2로 저장한다', async () => {
  const objectUrls = stubObjectUrls();
  const updated: PageDocument = {
    schemaVersion: 2,
    blocks: [
      {
        type: 'text',
        desktopSpan: 12,
        mobileSpan: 12,
        runs: [{ text: '바꾼 소개', marks: ['bold'] }],
      },
      { ...IMAGE_DOCUMENT.blocks[1]!, desktopSpan: 3 },
      IMAGE_DOCUMENT.blocks[2]!,
    ],
  };
  const documentRequests = vi
    .fn<typeof fetch>()
    .mockResolvedValueOnce(ok(imageDraft(2)))
    .mockResolvedValueOnce(ok(imageDraft(3, updated)));
  const { fetchImpl, assetPaths } = withImages(documentRequests);
  await render(liveEditor(fetchImpl));

  expect(host.textContent).toContain('초안 버전 2');
  expect(assetPaths).toEqual([
    `${LIVE_PATH}/assets/${MEANINGFUL_ASSET}`,
    `${LIVE_PATH}/assets/${DECORATIVE_ASSET}`,
  ]);
  expect(previewImages()).toEqual([
    ['blob:page-image-1', IMAGE_ALT.ko],
    ['blob:page-image-2', ''],
  ]);
  const imageInfo = host.querySelector('[aria-label="이미지 정보"]');
  expect(imageInfo?.textContent).toContain('의미 있는 이미지');
  expect(imageInfo?.textContent).toContain(IMAGE_ALT.ko);
  expect(imageInfo?.textContent).toContain(IMAGE_ALT.en);
  expect(imageInfo?.querySelector('input, textarea, select')).toBeNull();
  expect(host.querySelector('[aria-label="그룹 하위 블록 1 정보"]')?.textContent).toContain(
    '장식 이미지(대체 텍스트 없음)',
  );
  expect(renderedDocument()).toEqual(IMAGE_DOCUMENT);
  expect(button('초안 저장').disabled).toBe(true);

  await changeSpan('3', '이미지 PC 칸 수');
  await changeText('바꾼 소개');
  expect(renderedDocument()).toEqual(updated);
  await click('초안 저장');

  expect(host.textContent).toContain('초안을 저장했습니다.');
  expect(host.textContent).toContain('초안 버전 3');
  expect(documentRequests.mock.calls[1]).toEqual([
    LIVE_PATH,
    expect.objectContaining({
      method: 'PUT',
      body: JSON.stringify({
        expectedVersion: 2,
        title: liveDraft(2).title,
        documentJson: JSON.stringify(updated),
      }),
    }),
  ]);
  // 같은 자산은 저장 뒤에도 다시 받지 않는다
  expect(assetPaths).toHaveLength(2);
  expect(objectUrls.createObjectURL).toHaveBeenCalledTimes(2);
  await act(async () => root.unmount());
  expect(objectUrls.revokeObjectURL.mock.calls.map(([url]) => url)).toEqual([
    'blob:page-image-1',
    'blob:page-image-2',
  ]);
  root = createRoot(host);
});

it.each(REJECTIONS)(
  '초안 저장이 400 $code로 거절되면 결과 모름 대신 열린 상태와 편집을 유지한다',
  async ({ code }) => {
    stubObjectUrls();
    const documentRequests = vi
      .fn<typeof fetch>()
      .mockResolvedValueOnce(ok(imageDraft(2)))
      .mockResolvedValueOnce(Response.json(errorEnvelope(code, '합성 거절'), { status: 400 }));
    const { fetchImpl } = withImages(documentRequests);
    await render(liveEditor(fetchImpl));

    await changeSpan('5', '이미지 모바일 칸 수');
    await changeText('고친 소개');
    await click('초안 저장');

    expect(host.textContent).toContain(PAGE_DOCUMENT_WRITE_REJECTIONS.저장[code]);
    expect(host.textContent).not.toContain('저장 결과를 확인하지 못했습니다.');
    expect(host.textContent).toContain('초안 버전 2');
    expect(host.textContent).toContain('저장되지 않은 편집이 있습니다.');
    expect(spanControl('이미지 모바일 칸 수').value).toBe('5');
    expect(textField().value).toBe('고친 소개');
    expect(textField().readOnly).toBe(false);
    expect(button('초안 저장').disabled).toBe(false);
    expect(host.textContent).not.toContain('최신 초안 적용');
    expect(methods(documentRequests)).toEqual(['GET', 'PUT']);
  },
);

it.each(REJECTIONS)(
  '게시가 400 $code로 거절되면 초안을 유지하고 같은 버전을 다시 게시할 수 있다',
  async ({ code }) => {
    stubObjectUrls();
    const documentRequests = vi
      .fn<typeof fetch>()
      .mockResolvedValueOnce(ok(imageDraft(2)))
      .mockResolvedValueOnce(Response.json(errorEnvelope(code, '합성 거절'), { status: 400 }))
      .mockResolvedValueOnce(ok(publication(2)));
    const { fetchImpl } = withImages(documentRequests);
    await render(liveEditor(fetchImpl));

    await click('초안 2번 게시');
    expect(host.textContent).toContain(PAGE_DOCUMENT_WRITE_REJECTIONS.게시[code]);
    expect(host.textContent).not.toContain('게시 결과를 확인하지 못했습니다.');
    expect(host.textContent).toContain('초안 버전 2');
    expect(renderedDocument()).toEqual(IMAGE_DOCUMENT);
    expect(button('초안 2번 게시').disabled).toBe(false);
    await click('초안 2번 게시');
    expect(host.textContent).toContain('초안 2번을 게시했습니다.');
    expect(methods(documentRequests)).toEqual(['GET', 'POST', 'POST']);
  },
);

it('스키마 2 게시본 복원이 105로 닫혀 있으면 이력을 남겨 스키마 1 게시본을 복원할 수 있다', async () => {
  stubObjectUrls();
  const documentRequests = vi
    .fn<typeof fetch>()
    .mockResolvedValueOnce(ok(imageDraft(3)))
    .mockResolvedValueOnce(historyPage([publication(2), publication(1)]))
    .mockResolvedValueOnce(ok(imageDraft(2)))
    .mockResolvedValueOnce(
      Response.json(errorEnvelope('PAGE_DOCUMENT_105', '합성 게이트'), { status: 400 }),
    )
    .mockResolvedValueOnce(ok(liveDraft(1)))
    .mockResolvedValueOnce(ok(liveDraft(4)));
  const { fetchImpl, assetPaths } = withImages(documentRequests);
  await render(liveEditor(fetchImpl));

  await click('게시 이력 조회');
  await click('2번 게시본 복원 검토');
  const review = 'section:has([aria-label="복원 미리보기 배치"])';
  expect(previewImages(review)).toEqual([
    ['blob:page-image-1', IMAGE_ALT.ko],
    ['blob:page-image-2', ''],
  ]);
  // 편집 중 초안과 같은 자산은 한 번만 받는다
  expect(assetPaths).toHaveLength(2);
  await click('2번 게시본을 초안으로 복원');

  expect(host.textContent).toContain(PAGE_DOCUMENT_WRITE_REJECTIONS.복원.PAGE_DOCUMENT_105);
  expect(host.textContent).toContain('초안 버전 3');
  expect(renderedDocument()).toEqual(IMAGE_DOCUMENT);
  expect(button('1번 게시본 복원 검토').disabled).toBe(false);

  await click('1번 게시본 복원 검토');
  await click('1번 게시본을 초안으로 복원');
  expect(host.textContent).toContain('1번 게시본을 초안 4번으로 복원했습니다.');
  expect(renderedDocument()).toEqual(toDocument(sampleBlocks));
  expect(renderedDocument().schemaVersion).toBe(1);
  expect(documentRequests.mock.calls.map(([path, init]) => [init?.method, path])).toEqual([
    ['GET', LIVE_PATH],
    ['GET', `${LIVE_PATH}/publications?page=0&size=20`],
    ['GET', `${LIVE_PATH}/versions/2`],
    ['POST', `${LIVE_PATH}/publications/2/restoration`],
    ['GET', `${LIVE_PATH}/versions/1`],
    ['POST', `${LIVE_PATH}/publications/1/restoration`],
  ]);
});

it('스키마 2 문서 버전 이력도 이미지와 함께 미리본다', async () => {
  stubObjectUrls();
  const documentRequests = vi
    .fn<typeof fetch>()
    .mockResolvedValueOnce(ok(liveDraft(2)))
    .mockResolvedValueOnce(historyPage([liveDraft(2), imageDraft(1)]))
    .mockResolvedValueOnce(ok(imageDraft(1)));
  const { fetchImpl, assetPaths } = withImages(documentRequests);
  await render(liveEditor(fetchImpl));
  expect(assetPaths).toEqual([]);

  await click('버전 이력 조회');
  await click('1번 버전 문서 보기');
  const history = 'section:has([aria-label="저장된 문서 버전"])';
  expect(previewImages(history)).toEqual([
    ['blob:page-image-1', IMAGE_ALT.ko],
    ['blob:page-image-2', ''],
  ]);
  expect(renderedDocument()).toEqual(toDocument(sampleBlocks));
});

const NEW_ASSET = '3c2b1a09-8f7e-4d6c-9b5a-0123456789ab';
const UPLOAD_KEY = '0e7b3a9c-5d21-4f6a-8b3e-2c1d9f0a7b64.png';
const SIGNED_URL =
  'https://storage.example.invalid/uploads/page-media/x.png?X-Amz-Signature=secret';

function imageEditor(fetchImpl: typeof fetch) {
  return <GridDraftEditor fetchImpl={fetchImpl} publicationPageId={LIVE_PAGE_ID} imageEditing />;
}

/** 발급·PUT·확정·미리보기는 따로 답하고, 그 밖의 요청은 순서대로 준비한 응답을 쓴다 */
function withUploads(
  documentRequests: ReturnType<typeof vi.fn<typeof fetch>>,
  confirm: () => Promise<Response> | Response = () =>
    ok({ assetId: NEW_ASSET, contentType: 'image/png', contentLength: 4 }),
) {
  const uploadPaths: string[] = [];
  const { fetchImpl: withPreview, assetPaths } = withImages(documentRequests);
  const fetchImpl = vi.fn<typeof fetch>(async (input, init) => {
    const path = String(input);
    if (path === `${LIVE_PATH}/image-uploads`) {
      uploadPaths.push(path);
      return Response.json(
        {
          dataHeader: { success: true, resultCode: null, resultMessage: null, fieldErrors: null },
          dataBody: {
            uploadKey: UPLOAD_KEY,
            uploadUrl: SIGNED_URL,
            method: 'PUT',
            headers: { 'Content-Type': 'image/png' },
            expiresAt: '2026-12-17T03:05:00Z',
          },
        },
        { status: 201 },
      );
    }
    if (path === SIGNED_URL) {
      uploadPaths.push('PUT');
      return new Response(null, { status: 200 });
    }
    if (path === `${LIVE_PATH}/image-uploads/${UPLOAD_KEY}/confirm`) {
      uploadPaths.push('confirm');
      return confirm();
    }
    return withPreview(input, init);
  });
  return { fetchImpl, assetPaths, uploadPaths };
}

async function pickFile(label: string) {
  const input = referenceField(label);
  const file = new File([new Uint8Array(4)], 'hero.png', { type: 'image/png' });
  Object.defineProperty(input, 'files', { configurable: true, value: [file] });
  await act(async () => {
    input.dispatchEvent(new Event('change', { bubbles: true }));
  });
}

function hasButton(label: string) {
  return [...host.querySelectorAll('button')].some(
    (candidate) =>
      (candidate.getAttribute('aria-label') ?? candidate.textContent)?.trim() === label,
  );
}

it('이미지 편집이 꺼져 있거나 합성 프로토타입이면 이미지 추가가 없다', async () => {
  stubObjectUrls();
  const documentRequests = vi.fn<typeof fetch>().mockResolvedValueOnce(ok(imageDraft(2)));
  const { fetchImpl } = withImages(documentRequests);
  await render(liveEditor(fetchImpl));
  await click('블록 추가');
  expect(hasButton('이미지 추가')).toBe(false);
  expect(host.querySelector('input[type="file"]')).toBeNull();
  expect(host.querySelector('[aria-label="이미지 정보"]')).not.toBeNull();

  await act(async () => root.unmount());
  root = createRoot(host);
  await render(<GridPreviewPrototype />);
  await click('블록 추가');
  expect(hasButton('이미지 추가')).toBe(false);
});

it('플래그가 켜진 실제 페이지 경로는 이미지 추가와 편집을 보인다', async () => {
  flags.pageImageBlock = true;
  stubObjectUrls();
  const documentRequests = vi.fn<typeof fetch>().mockResolvedValueOnce(ok(imageDraft(2)));
  const { fetchImpl } = withImages(documentRequests);
  vi.stubGlobal('fetch', fetchImpl);
  await render(
    await AdminPageDocument({
      params: Promise.resolve({ pageId: LIVE_PAGE_ID }),
      searchParams: Promise.resolve({}),
    }),
  );
  expect(host.querySelector('[aria-label="이미지 이미지 편집"]')).not.toBeNull();
  expect(host.querySelector('[aria-label="이미지 정보"]')).toBeNull();
  expect(host.querySelector('[aria-label="그룹 하위 블록 1 이미지 편집"]')).not.toBeNull();
  await click('블록 추가');
  expect(hasButton('이미지 추가')).toBe(true);
});

it('히어로를 추가하고 제목·스팬을 저장한 뒤 스키마 1로 다시 연다', async () => {
  const fetchImpl = vi.fn(createSyntheticDraftFetch([]));
  await render(<GridDraftEditor fetchImpl={fetchImpl} />);
  await click('블록 추가');
  await click('히어로 추가');
  expect(button('초안 저장').disabled).toBe(true);

  await fillReference('히어로 국문 제목', '봄 기획전');
  await fillReference('히어로 영문 제목', '<b>Spring</b>');
  expect(button('초안 저장').disabled).toBe(true);
  expect(referenceField('히어로 영문 제목').getAttribute('aria-invalid')).toBe('true');
  await fillReference('히어로 영문 제목', 'Spring collection');
  expect(renderedDocument().blocks[0].title.en).toBe('Spring collection');
  const heroHeading = () => host.querySelector('[data-block-type="hero"] h2');
  expect(heroHeading()?.textContent).toBe('봄 기획전');
  await click('영문');
  expect(heroHeading()?.textContent).toBe('Spring collection');
  expect(heroHeading()?.getAttribute('lang')).toBe('en');
  await fillReference('히어로 영문 제목', '  ');
  expect(button('초안 저장').disabled).toBe(true);
  await fillReference('히어로 영문 제목', '\ufeff');
  expect(button('초안 저장').disabled).toBe(true);
  await fillReference('히어로 영문 제목', '');
  expect(heroHeading()?.textContent).toBe('봄 기획전');
  expect(heroHeading()?.getAttribute('lang')).toBe('ko');
  await changeSpan('8', '히어로 PC 칸 수');
  const expected = {
    schemaVersion: 1,
    blocks: [{ type: 'hero', desktopSpan: 8, mobileSpan: 12, title: { ko: '봄 기획전' } }],
  };
  await click('초안 저장');
  await render(null);
  await render(<GridDraftEditor fetchImpl={fetchImpl} />);

  expect(methods(fetchImpl)).toEqual(['GET', 'PUT', 'GET']);
  expect(JSON.parse(String(fetchImpl.mock.calls[1]?.[1]?.body)).documentJson).toBe(
    JSON.stringify(expected),
  );
  expect(renderedDocument()).toEqual(expected);
  expect(referenceField('히어로 영문 제목').value).toBe('');
  expect(host.querySelector('[data-block-type="hero"] h2')?.textContent).toBe('봄 기획전');
  expect(host.querySelector('[aria-label="히어로 이미지"]')).toBeNull();
});

it('히어로에 선택한 관리 이미지는 원본 블록을 지워도 저장과 재조회 후 유지된다', async () => {
  stubObjectUrls();
  const image = { assetId: MEANINGFUL_ASSET, decorative: false, alt: IMAGE_ALT } as const;
  const saved: PageDocument = {
    schemaVersion: 2,
    blocks: [
      IMAGE_DOCUMENT.blocks[0]!,
      IMAGE_DOCUMENT.blocks[2]!,
      {
        type: 'hero',
        desktopSpan: 12,
        mobileSpan: 12,
        title: { ko: '봄 기획전', en: 'Spring collection' },
        image,
      },
    ],
  };
  const documentRequests = vi
    .fn<typeof fetch>()
    .mockResolvedValueOnce(ok(imageDraft(1)))
    .mockResolvedValueOnce(ok(imageDraft(2, saved)))
    .mockResolvedValueOnce(ok(imageDraft(2, saved)));
  const { fetchImpl, assetPaths, uploadPaths } = withUploads(documentRequests);
  await render(imageEditor(fetchImpl));
  await click('블록 추가');
  await click('히어로 추가');
  await fillReference('히어로 국문 제목', '봄 기획전');
  await fillReference('히어로 영문 제목', 'Spring collection');

  const picker = () => host.querySelector<HTMLSelectElement>('select[aria-label="히어로 이미지"]');
  expect(Array.from(picker()!.options, ({ value }) => value)).toEqual([
    '',
    MEANINGFUL_ASSET,
    DECORATIVE_ASSET,
  ]);
  await act(async () => {
    const select = picker()!;
    select.value = MEANINGFUL_ASSET;
    select.dispatchEvent(new Event('change', { bubbles: true }));
  });
  await click('이미지 삭제');
  expect(picker()?.value).toBe(MEANINGFUL_ASSET);
  expect(previewImages('[data-block-type="hero"]')[0]?.[1]).toBe(IMAGE_ALT.ko);
  expect(assetPaths.filter((path) => path.endsWith(MEANINGFUL_ASSET))).toHaveLength(1);
  expect(renderedDocument()).toEqual(saved);

  await click('초안 저장');
  await render(null);
  await render(imageEditor(fetchImpl));
  expect(JSON.parse(String(documentRequests.mock.calls[1]?.[1]?.body)).documentJson).toBe(
    JSON.stringify(saved),
  );
  expect(picker()?.value).toBe(MEANINGFUL_ASSET);
  expect(previewImages('[data-block-type="hero"]')[0]?.[1]).toBe(IMAGE_ALT.ko);
  await click('영문');
  expect(previewImages('[data-block-type="hero"]')[0]?.[1]).toBe(IMAGE_ALT.en);
  await click('국문');
  expect(uploadPaths).toEqual([]);

  await click('블록 추가');
  await click('히어로 추가');
  const second = host.querySelector<HTMLSelectElement>('select[aria-label="히어로 2 이미지"]')!;
  expect(Array.from(second.options, ({ value }) => value)).toContain(MEANINGFUL_ASSET);
  await act(async () => {
    second.value = MEANINGFUL_ASSET;
    second.dispatchEvent(new Event('change', { bubbles: true }));
  });
  expect(renderedDocument().blocks.at(-1).image).toEqual(image);

  await render(liveEditor(fetchImpl));
  expect(picker()).toBeNull();
  expect(referenceField('히어로 국문 제목').readOnly).toBe(false);
  expect(previewImages('[data-block-type="hero"]')[0]?.[1]).toBe(IMAGE_ALT.ko);
});

const LOCALIZED_BODY_BLOCKS = [
  { type: 'story', name: '스토리' },
  { type: 'detail', name: '디테일' },
] as const;

it.each(LOCALIZED_BODY_BLOCKS)(
  '그룹 $name의 문단과 독립적인 언어 대체를 미리보고 저장 후 같은 스키마로 연다',
  async ({ type, name }) => {
    const group = sampleBlocks[3]!;
    if (group.block.type !== 'group') throw new Error('합성 그룹이 없습니다.');
    const fetchImpl = vi.fn(createSyntheticDraftFetch([group]));
    await render(<GridDraftEditor fetchImpl={fetchImpl} />);
    await click('샘플 그룹에 하위 블록 추가');
    const options = host.querySelector('[aria-label="추가할 블록 유형"]:not([hidden])')!;
    await act(async () => button(`${name} 추가`, options).click());
    const label = '샘플 그룹 하위 블록 3';
    await fillReference(`${label} 국문 제목`, '봄 이야기');
    expect(button('초안 저장').disabled).toBe(true);
    await fillReference(`${label} 영문 제목`, 'Spring story');
    await changeText('첫 단락\n\n두 번째 단락', `${label} 국문 본문`);
    await click('영문');

    const preview = () => host.querySelector(`[data-page-document-${type}]`);
    expect(preview()?.querySelector('h2')?.textContent).toBe('Spring story');
    expect(preview()?.querySelector('p')?.textContent).toBe('첫 단락\n\n두 번째 단락');
    expect(preview()?.querySelector('p')?.getAttribute('lang')).toBe('ko');
    await changeText('\ufeff', `${label} 영문 본문`);
    expect(textField(`${label} 영문 본문`).getAttribute('aria-invalid')).toBe('true');
    expect(button('초안 저장').disabled).toBe(true);
    await changeText('First paragraph\n\nSecond paragraph', `${label} 영문 본문`);
    await fillReference(`${label} 영문 제목`, '');
    expect(preview()?.querySelector('h2')?.textContent).toBe('봄 이야기');
    expect(preview()?.querySelector('p')?.textContent).toBe('First paragraph\n\nSecond paragraph');
    await changeSpan('8', `${label} PC 칸 수`);

    const block = {
      type,
      desktopSpan: 8,
      mobileSpan: 12,
      title: { ko: '봄 이야기' },
      body: { ko: '첫 단락\n\n두 번째 단락', en: 'First paragraph\n\nSecond paragraph' },
    };
    const expected = {
      schemaVersion: 1,
      blocks: [{ ...group.block, children: [...group.block.children, block] }],
    };
    await click('초안 저장');
    await render(null);
    await render(<GridDraftEditor fetchImpl={fetchImpl} />);
    expect(methods(fetchImpl)).toEqual(['GET', 'PUT', 'GET']);
    expect(JSON.parse(String(fetchImpl.mock.calls[1]?.[1]?.body)).documentJson).toBe(
      JSON.stringify(expected),
    );
    expect(renderedDocument()).toEqual(expected);
    expect(textField(`${label} 영문 본문`).value).toBe(block.body.en);
    expect(preview()?.querySelector('p')?.textContent).toBe(block.body.ko);
    expect(host.querySelector(`[aria-label="${label} 이미지"]`)).toBeNull();
  },
);

it.each(LOCALIZED_BODY_BLOCKS)(
  '$name의 기존 관리 이미지 참조를 다른 블록에 다시 사용하고 재조회 후 유지한다',
  async ({ type, name }) => {
    stubObjectUrls();
    const image = { assetId: MEANINGFUL_ASSET, decorative: false, alt: IMAGE_ALT } as const;
    const source = {
      type,
      desktopSpan: 12,
      mobileSpan: 12,
      title: { ko: '첫 이야기' },
      body: { ko: '원본 본문' },
      image,
    } as const;
    const initial: PageDocument = { schemaVersion: 2, blocks: [source] };
    const saved: PageDocument = {
      schemaVersion: 2,
      blocks: [{ ...source, title: { ko: '다음 이야기' }, body: { ko: '새 본문' } }],
    };
    const documentRequests = vi
      .fn<typeof fetch>()
      .mockResolvedValueOnce(ok(imageDraft(1, initial)))
      .mockResolvedValueOnce(ok(imageDraft(2, saved)))
      .mockResolvedValueOnce(ok(imageDraft(2, saved)));
    const { fetchImpl, assetPaths, uploadPaths } = withUploads(documentRequests);
    await render(imageEditor(fetchImpl));
    await click('블록 추가');
    await click(`${name} 추가`);
    await fillReference(`${name} 2 국문 제목`, '다음 이야기');
    await changeText('새 본문', `${name} 2 국문 본문`);
    const picker = host.querySelector<HTMLSelectElement>(`select[aria-label="${name} 2 이미지"]`)!;
    expect(Array.from(picker.options, ({ value }) => value)).toEqual(['', MEANINGFUL_ASSET]);
    await act(async () => {
      picker.value = MEANINGFUL_ASSET;
      picker.dispatchEvent(new Event('change', { bubbles: true }));
    });
    await click(`${name} 삭제`);
    expect(previewImages(`[data-block-type="${type}"]`)[0]?.[1]).toBe(IMAGE_ALT.ko);
    expect(assetPaths).toEqual([`${LIVE_PATH}/assets/${MEANINGFUL_ASSET}`]);
    await click('초안 저장');
    await render(null);
    await render(imageEditor(fetchImpl));
    expect(renderedDocument()).toEqual(saved);
    expect(JSON.parse(String(documentRequests.mock.calls[1]?.[1]?.body)).documentJson).toBe(
      JSON.stringify(saved),
    );
    const reopenedPicker = host.querySelector<HTMLSelectElement>(
      `select[aria-label="${name} 이미지"]`,
    );
    expect(reopenedPicker?.value).toBe(MEANINGFUL_ASSET);
    expect(uploadPaths).toEqual([]);
  },
);

it('스키마 1 초안에 이미지를 올려 추가하고 대체 텍스트를 채워 스키마 2로 저장한다', async () => {
  stubObjectUrls();
  let finishConfirm!: () => void;
  const confirmGate = new Promise<void>((resolve) => {
    finishConfirm = resolve;
  });
  const alt = { ko: '봄 기획전 대표 사진', en: 'Spring hero photo' };
  const saved: PageDocument = {
    schemaVersion: 2,
    blocks: [
      ...toDocument(sampleBlocks).blocks,
      {
        type: 'image',
        desktopSpan: 12,
        mobileSpan: 12,
        assetId: NEW_ASSET,
        decorative: false,
        alt,
      },
    ],
  };
  const documentRequests = vi
    .fn<typeof fetch>()
    .mockResolvedValueOnce(ok(liveDraft(2)))
    .mockResolvedValueOnce(ok(imageDraft(3, saved)));
  const { fetchImpl, assetPaths, uploadPaths } = withUploads(documentRequests, async () => {
    await confirmGate;
    return ok({ assetId: NEW_ASSET, contentType: 'image/png', contentLength: 4 });
  });
  await render(imageEditor(fetchImpl));
  expect(renderedDocument().schemaVersion).toBe(1);

  await click('블록 추가');
  await click('이미지 추가');
  const fileInput = referenceField('추가할 이미지 파일');
  expect(document.activeElement).toBe(fileInput);
  await pickFile('추가할 이미지 파일');

  // 올리는 동안에는 저장·조회·게시를 막는다
  expect(host.textContent).toContain('이미지를 올리는 중입니다.');
  expect(button('최신 초안 조회').disabled).toBe(true);
  expect(button('게시 이력 조회').disabled).toBe(true);
  await act(async () => finishConfirm());

  expect(uploadPaths).toEqual([`${LIVE_PATH}/image-uploads`, 'PUT', 'confirm']);
  expect(host.textContent).toContain('‘이미지’ 블록을 5번째에 추가했습니다.');
  expect(host.textContent).not.toContain('이미지를 올리는 중입니다.');
  expect(renderedDocument()).toEqual({
    schemaVersion: 2,
    blocks: [...saved.blocks.slice(0, 4), { ...saved.blocks[4], alt: { ko: '', en: '' } }],
  });
  expect(assetPaths).toEqual([`${LIVE_PATH}/assets/${NEW_ASSET}`]);
  expect(host.textContent).toContain(
    '이미지의 국문·영문 대체 텍스트를 입력하거나 장식 이미지로 표시한 뒤 초안을 저장해 주세요.',
  );
  expect(button('초안 저장').disabled).toBe(true);

  await fillReference('이미지 국문 대체 텍스트', alt.ko);
  expect(button('초안 저장').disabled).toBe(true);
  await fillReference('이미지 영문 대체 텍스트', alt.en);
  expect(button('초안 저장').disabled).toBe(false);
  await click('초안 저장');

  expect(host.textContent).toContain('초안을 저장했습니다.');
  expect(host.textContent).toContain('초안 버전 3');
  expect(documentRequests.mock.calls[1]).toEqual([
    LIVE_PATH,
    expect.objectContaining({
      method: 'PUT',
      body: JSON.stringify({
        expectedVersion: 2,
        title: liveDraft(2).title,
        documentJson: JSON.stringify(saved),
      }),
    }),
  ]);
  expect(host.innerHTML).not.toContain(UPLOAD_KEY);
});

it('이미지 편집이 켜지면 장식 이미지로 바꿔 저장하고, 112 거절에는 다시 올리기를 안내한다', async () => {
  stubObjectUrls();
  const documentRequests = vi
    .fn<typeof fetch>()
    .mockResolvedValueOnce(ok(imageDraft(2)))
    .mockResolvedValueOnce(
      Response.json(errorEnvelope('PAGE_DOCUMENT_112', '합성 거절'), { status: 400 }),
    );
  const { fetchImpl } = withUploads(documentRequests);
  await render(imageEditor(fetchImpl));

  const decorative = host.querySelector<HTMLInputElement>(
    'input[type="checkbox"][aria-label="이미지 장식 이미지(대체 텍스트 없음)"]',
  );
  await act(async () => decorative!.click());
  expect(renderedDocument().blocks[1]).toEqual({
    type: 'image',
    desktopSpan: 6,
    mobileSpan: 12,
    assetId: MEANINGFUL_ASSET,
    decorative: true,
  });
  expect(host.textContent).not.toContain('국문 대체 텍스트');
  await click('초안 저장');

  expect(host.textContent).toContain('해당 이미지 블록에서 이미지를 다시 올린 뒤 저장해 주세요.');
  expect(host.textContent).not.toContain('게시 이력에서 다른 게시본을 복원해 주세요.');
  expect(host.textContent).toContain('저장되지 않은 편집이 있습니다.');

  // 장식 여부를 되돌리면 직전 대체 텍스트가 되살아난다
  await act(async () => decorative!.click());
  expect(renderedDocument().blocks[1]).toEqual(IMAGE_DOCUMENT.blocks[1]);
});

/** 확정 응답을 붙잡아 두는 문. 연 순서대로 푼다 */
function confirmGates() {
  const releases: Array<() => void> = [];
  const confirm = async () => {
    await new Promise<void>((resolve) => releases.push(resolve));
    return ok({ assetId: NEW_ASSET, contentType: 'image/png', contentLength: 4 });
  };
  return { confirm, release: () => releases.shift()?.() };
}

it('올리는 동안 저장·게시·복원을 막고, 추가 취소와 Esc는 진행 중인 업로드를 취소한다', async () => {
  stubObjectUrls();
  const gates = confirmGates();
  const documentRequests = vi
    .fn<typeof fetch>()
    .mockResolvedValueOnce(ok(liveDraft(2)))
    .mockResolvedValueOnce(historyPage([publication(1)]));
  const { fetchImpl, uploadPaths } = withUploads(documentRequests, gates.confirm);
  await render(imageEditor(fetchImpl));
  await click('게시 이력 조회');
  const actions = ['초안 2번 게시', '1번 게시본 복원 검토', '최신 초안 조회', '게시 이력 조회'];
  for (const label of actions) expect(button(label).disabled).toBe(false);

  await click('블록 추가');
  await click('이미지 추가');
  await pickFile('추가할 이미지 파일');
  expect(uploadPaths).toEqual([`${LIVE_PATH}/image-uploads`, 'PUT', 'confirm']);
  expect(host.textContent).toContain('이미지를 올리는 중입니다.');
  for (const label of [...actions, '초안 저장']) expect(button(label).disabled).toBe(true);

  // 추가 취소는 업로드를 버리고 잠금을 푼다. 늦게 온 확정도 블록을 만들지 않는다
  await click('추가 취소');
  expect(host.textContent).not.toContain('이미지를 올리는 중입니다.');
  for (const label of actions) expect(button(label).disabled).toBe(false);
  expect(document.activeElement).toBe(button('블록 추가'));
  await act(async () => gates.release());
  expect(renderedDocument()).toEqual(toDocument(sampleBlocks));
  expect(host.textContent).not.toContain('저장되지 않은 편집이 있습니다.');

  // Esc도 같다
  await click('블록 추가');
  await click('이미지 추가');
  await pickFile('추가할 이미지 파일');
  expect(host.textContent).toContain('이미지를 올리는 중입니다.');
  const fileInput = referenceField('추가할 이미지 파일');
  await act(async () => {
    fileInput.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
  });
  expect(host.textContent).not.toContain('이미지를 올리는 중입니다.');
  expect(host.querySelector('input[type="file"]')).toBeNull();
  expect(button('초안 2번 게시').disabled).toBe(false);
  await act(async () => gates.release());
  expect(renderedDocument()).toEqual(toDocument(sampleBlocks));
});

it('블록을 끄는 중에 확정이 끝나도 올린 이미지를 추가하고 포커스는 옮기지 않는다', async () => {
  stubObjectUrls();
  // jsdom에는 scrollIntoView가 없다(키보드 끌기 시작이 부른다)
  const scrollIntoView = Element.prototype.scrollIntoView;
  Element.prototype.scrollIntoView = vi.fn();
  try {
    const gates = confirmGates();
    const documentRequests = vi.fn<typeof fetch>().mockResolvedValueOnce(ok(liveDraft(2)));
    const { fetchImpl } = withUploads(documentRequests, gates.confirm);
    await render(imageEditor(fetchImpl));
    await click('블록 추가');
    await click('이미지 추가');
    await pickFile('추가할 이미지 파일');

    // 키보드로 첫 블록을 집는다
    const handle = host.querySelector<HTMLButtonElement>('[data-move-control="handle"]')!;
    handle.focus();
    await act(async () => {
      handle.dispatchEvent(
        new KeyboardEvent('keydown', { code: 'Space', key: ' ', bubbles: true }),
      );
    });
    expect(document.body.textContent).toContain('블록을 집었습니다.');
    expect(referenceField('추가할 이미지 파일').disabled).toBe(true);

    await act(async () => gates.release());
    expect(renderedDocument().schemaVersion).toBe(2);
    expect(renderedDocument().blocks).toHaveLength(5);
    expect(renderedDocument().blocks[4]).toMatchObject({ type: 'image', assetId: NEW_ASSET });
    expect(document.activeElement).toBe(handle);
    expect(host.textContent).not.toContain('이미지를 올리는 중입니다.');
  } finally {
    Element.prototype.scrollIntoView = scrollIntoView;
  }
});

it('블록 수·문서 크기 한도에 이미 닿았으면 이미지 추가를 누를 때 파일 칸을 열지 않는다', async () => {
  stubObjectUrls();
  const draft = nearByteLimit();
  const documentRequests = vi
    .fn<typeof fetch>()
    .mockResolvedValueOnce(ok(liveDraft(2, JSON.stringify(draft))));
  const { fetchImpl, uploadPaths } = withUploads(documentRequests);
  await render(imageEditor(fetchImpl));
  await click('블록 추가');
  await click('이미지 추가');

  expect(host.textContent).toContain('초안의 블록 수 또는 문서 크기 제한에 도달했습니다.');
  expect(host.querySelector('input[type="file"]')).toBeNull();
  expect(uploadPaths).toEqual([]);
  expect(renderedDocument()).toEqual(draft);
});

function announcement() {
  return host.querySelector('p[role="status"]')?.textContent;
}

function savedDocument(fetchImpl: ReturnType<typeof vi.fn<typeof fetch>>) {
  const put = fetchImpl.mock.calls.findLast(([, init]) => init?.method === 'PUT');
  return JSON.parse(JSON.parse(String(put?.[1]?.body)).documentJson);
}

it('위쪽 블록을 지우면 다음(없으면 이전, 없으면 블록 추가)으로 포커스를 옮기고 저장 원문에 반영한다', async () => {
  const fetchImpl = vi.fn(createSyntheticDraftFetch());
  await render(<GridDraftEditor fetchImpl={fetchImpl} />);
  const [intro, , look, group] = sampleBlocks;

  await click('상품 참조 삭제');
  expect(announcement()).toBe('‘상품 참조’ 블록을 삭제했습니다.');
  expect(document.activeElement).toBe(button('샘플 룩 순서 바꾸기'));
  expect(renderedDocument().blocks).toEqual([intro!.block, look!.block, group!.block]);
  expect(
    host.querySelector('[data-testid="grid-preview-grid"] [data-block-key="product"]'),
  ).toBeNull();

  // 하위 블록이 있는 그룹은 함께 지워질 개수를 보이고 한 번 더 확인한다. Esc로 돌아간다
  await click('샘플 그룹 삭제');
  expect(host.textContent).toContain('샘플 그룹의 하위 블록 4개도 함께 삭제됩니다.');
  expect(document.activeElement).toBe(button('샘플 그룹 삭제 확인'));
  expect(renderedDocument().blocks).toHaveLength(3);
  await act(async () => {
    document.activeElement!.dispatchEvent(
      new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }),
    );
  });
  expect(host.textContent).not.toContain('함께 삭제됩니다.');
  expect(document.activeElement).toBe(button('샘플 그룹 삭제'));
  await click('샘플 그룹 삭제');
  await click('삭제 취소');
  expect(document.activeElement).toBe(button('샘플 그룹 삭제'));
  await click('샘플 그룹 삭제');
  await click('샘플 그룹 삭제 확인');
  expect(announcement()).toBe('‘샘플 그룹’ 블록을 하위 블록 4개와 함께 삭제했습니다.');
  expect(document.activeElement).toBe(button('샘플 룩 순서 바꾸기'));

  await click('초안 저장');
  expect(host.textContent).toContain('초안을 저장했습니다.');
  expect(savedDocument(fetchImpl)).toEqual({
    schemaVersion: 1,
    blocks: [intro!.block, look!.block],
  });

  await click('소개 문구 삭제');
  expect(document.activeElement).toBe(button('샘플 룩 순서 바꾸기'));
  await click('샘플 룩 삭제');
  expect(announcement()).toBe('‘샘플 룩’ 블록을 삭제했습니다.');
  expect(document.activeElement).toBe(button('블록 추가'));
  expect(host.textContent).toContain('초안에 블록이 없습니다.');
  // 서버는 빈 루트 배열을 빈 초안으로 받는다
  await click('초안 저장');
  expect(savedDocument(fetchImpl)).toEqual({ schemaVersion: 1, blocks: [] });
});

it('그룹 하위 블록을 지우고 남은 형제로 포커스를 옮기며, 그룹의 마지막 하위 블록은 이유와 함께 막는다', async () => {
  const fetchImpl = vi.fn(createSyntheticDraftFetch());
  await render(<GridDraftEditor fetchImpl={fetchImpl} />);
  const group = sampleBlocks[3]!.block as Extract<Block, { type: 'group' }>;
  const nested = group.children[1] as Extract<Block, { type: 'group' }>;
  const groupBlock = () => renderedDocument().blocks[3];

  await click('샘플 그룹 하위 블록 1 삭제');
  expect(announcement()).toBe('‘샘플 그룹 하위 블록 1’ 블록을 삭제했습니다.');
  expect(groupBlock().children).toEqual([nested]);
  // 앞 형제가 사라진 중첩 그룹이 1번이 되고 포커스를 받는다
  expect(document.activeElement).toBe(spanControl('샘플 그룹 하위 블록 1 PC 칸 수'));

  // 중첩 그룹의 하위 블록은 그 그룹 이름으로 알린다
  await click('샘플 그룹 하위 블록 1 하위 블록 2 삭제');
  expect(announcement()).toBe('‘샘플 그룹 하위 블록 1 하위 블록 2’ 블록을 삭제했습니다.');
  expect(groupBlock().children).toEqual([{ ...nested, children: [nested.children[0]] }]);
  expect(document.activeElement).toBe(spanControl('샘플 그룹 하위 블록 1 하위 블록 1 PC 칸 수'));

  // 하나 남은 하위 블록은 지우지 않고 이유를 잇는다(서버는 빈 그룹을 거절한다)
  for (const label of ['샘플 그룹 하위 블록 1 하위 블록 1 삭제', '샘플 그룹 하위 블록 1 삭제']) {
    const sole = button(label);
    expect(sole.getAttribute('aria-disabled')).toBe('true');
    expect(
      document.getElementById(sole.getAttribute('aria-describedby') ?? '')?.textContent,
    ).toContain('하위 블록이 하나 이상');
    const before = renderedDocument();
    const spoken = announcement();
    sole.focus();
    await act(async () => sole.click());
    expect(renderedDocument()).toEqual(before);
    expect(announcement()).toBe(spoken);
    expect(host.textContent).not.toContain('함께 삭제됩니다');
    expect(document.activeElement).toBe(sole);
  }

  // 새로 더한 하위 블록도 지울 수 있고, 다음이 없으면 이전 형제로 간다
  await click('샘플 그룹에 하위 텍스트 추가');
  expect(groupBlock().children).toHaveLength(2);
  await click('샘플 그룹 하위 블록 2 삭제');
  expect(groupBlock().children).toHaveLength(1);
  expect(document.activeElement).toBe(spanControl('샘플 그룹 하위 블록 1 PC 칸 수'));

  // 같은 자리를 연달아 지워 같은 문구가 이어지면 공백을 번갈아 붙여 다시 읽힌다
  await click('샘플 그룹에 하위 텍스트 추가');
  await click('샘플 그룹에 하위 텍스트 추가');
  await click('샘플 그룹 하위 블록 2 삭제');
  const first = announcement();
  expect(first?.trim()).toBe('‘샘플 그룹 하위 블록 2’ 블록을 삭제했습니다.');
  await click('샘플 그룹 하위 블록 2 삭제');
  expect(announcement()).not.toBe(first);
  expect(announcement()?.trim()).toBe(first?.trim());
  expect(groupBlock().children).toHaveLength(1);

  await click('초안 저장');
  expect(savedDocument(fetchImpl).blocks[3]).toEqual({
    ...group,
    children: [{ ...nested, children: [nested.children[0]] }],
  });
});

it('끌기·저장 중에는 삭제를, 저장 중에는 하위 블록 이동도 막는다', async () => {
  const scrollIntoView = Element.prototype.scrollIntoView;
  Element.prototype.scrollIntoView = vi.fn();
  try {
    const transport = createSyntheticDraftFetch();
    const gate = deferRequest();
    const fetchImpl = vi.fn<typeof fetch>(async (input, init) => {
      if (init?.method === 'PUT') await gate.promise;
      return transport(input, init);
    });
    await render(<GridDraftEditor fetchImpl={fetchImpl} />);
    const deletes = ['상품 참조 삭제', '샘플 그룹 삭제', '샘플 그룹 하위 블록 1 삭제'];
    for (const label of deletes) expect(button(label).disabled).toBe(false);

    const handle = button('소개 문구 순서 바꾸기');
    handle.focus();
    await act(async () => {
      handle.dispatchEvent(
        new KeyboardEvent('keydown', { code: 'Space', key: ' ', bubbles: true }),
      );
    });
    expect(document.body.textContent).toContain('블록을 집었습니다.');
    for (const label of deletes) expect(button(label).disabled).toBe(true);
    await act(async () => {
      await new Promise((resolve) => setTimeout(resolve, 0));
      document.dispatchEvent(new KeyboardEvent('keydown', { code: 'Escape', key: 'Escape' }));
    });
    for (const label of deletes) expect(button(label).disabled).toBe(false);

    await changeSpan('5');
    const childMoves = ['샘플 그룹 하위 블록 1 순서 바꾸기', '샘플 그룹 하위 블록 1 아래로'];
    for (const label of childMoves) expect(button(label).disabled).toBe(false);
    await click('초안 저장');
    for (const label of [...deletes, ...childMoves]) expect(button(label).disabled).toBe(true);
    await act(async () => gate.resolve());
    for (const label of [...deletes, ...childMoves]) expect(button(label).disabled).toBe(false);
  } finally {
    Element.prototype.scrollIntoView = scrollIntoView;
  }
});

const GROUPED_IMAGES: PageDocument = {
  schemaVersion: 2,
  blocks: [
    {
      type: 'group',
      desktopSpan: 12,
      mobileSpan: 12,
      children: [
        { type: 'text', desktopSpan: 12, mobileSpan: 12, runs: [{ text: '소개', marks: [] }] },
        {
          type: 'image',
          desktopSpan: 6,
          mobileSpan: 12,
          assetId: MEANINGFUL_ASSET,
          decorative: false,
          alt: IMAGE_ALT,
        },
        {
          type: 'image',
          desktopSpan: 6,
          mobileSpan: 12,
          assetId: DECORATIVE_ASSET,
          decorative: true,
        },
      ],
    },
  ],
};

it('하위 이미지 교체 중 앞 형제를 지워도 올린 자산은 같은 이미지에 들어가고 미리보기를 다시 부르지 않는다', async () => {
  stubObjectUrls();
  const gates = confirmGates();
  const documentRequests = vi
    .fn<typeof fetch>()
    .mockResolvedValueOnce(ok(imageDraft(2, GROUPED_IMAGES)));
  const { fetchImpl, assetPaths } = withUploads(documentRequests, gates.confirm);
  await render(imageEditor(fetchImpl));
  const [, meaningful, decorative] = (GROUPED_IMAGES.blocks[0] as Extract<Block, { type: 'group' }>)
    .children;
  const previews = [...assetPaths];
  expect(previews).toHaveLength(2);

  await pickFile('그룹 하위 블록 2 이미지 교체');
  expect(host.textContent).toContain('이미지를 올리는 중입니다.');
  // 업로드 중에도 지울 수 있다(다른 편집과 같다)
  expect(button('그룹 하위 블록 1 삭제').disabled).toBe(false);
  await click('그룹 하위 블록 1 삭제');
  expect(host.textContent).toContain('이미지를 올리는 중입니다.');
  expect(assetPaths).toEqual(previews);

  await act(async () => gates.release());
  expect(renderedDocument().blocks[0].children).toEqual([
    { ...meaningful, assetId: NEW_ASSET },
    decorative,
  ]);
  expect(host.textContent).not.toContain('이미지를 올리는 중입니다.');
  expect(assetPaths).toEqual([...previews, `${LIVE_PATH}/assets/${NEW_ASSET}`]);
});

it('교체 업로드 중인 이미지 블록을 지우면 업로드를 취소하고 늦은 결과를 버린다', async () => {
  stubObjectUrls();
  const gates = confirmGates();
  const documentRequests = vi
    .fn<typeof fetch>()
    .mockResolvedValueOnce(ok(imageDraft(2, GROUPED_IMAGES)));
  const { fetchImpl } = withUploads(documentRequests, gates.confirm);
  await render(imageEditor(fetchImpl));
  const [text, , decorative] = (GROUPED_IMAGES.blocks[0] as Extract<Block, { type: 'group' }>)
    .children;

  await pickFile('그룹 하위 블록 2 이미지 교체');
  expect(button('초안 저장').disabled).toBe(true);
  await click('그룹 하위 블록 2 삭제');
  expect(host.textContent).not.toContain('이미지를 올리는 중입니다.');
  expect(document.activeElement).toBe(spanControl('그룹 하위 블록 2 PC 칸 수'));
  await act(async () => gates.release());
  expect(renderedDocument().blocks[0].children).toEqual([text, decorative]);
  expect(button('초안 저장').disabled).toBe(false);
});

it('확인 단계를 연 사이 형제가 지워져 마지막 하위 블록이 되면 확인을 닫고 지우지 않는다', async () => {
  const fetchImpl = vi.fn(createSyntheticDraftFetch());
  await render(<GridDraftEditor fetchImpl={fetchImpl} />);
  const group = sampleBlocks[3]!.block as Extract<Block, { type: 'group' }>;

  // 중첩 그룹(하위 블록 2)의 확인 단계를 연 채 앞 형제(하위 블록 1)를 지운다
  await click('샘플 그룹 하위 블록 2 삭제');
  expect(host.textContent).toContain('샘플 그룹 하위 블록 2의 하위 블록 2개도 함께 삭제됩니다.');
  const confirm = button('샘플 그룹 하위 블록 2 삭제 확인');
  await click('샘플 그룹 하위 블록 1 삭제');
  expect(announcement()).toBe('‘샘플 그룹 하위 블록 1’ 블록을 삭제했습니다.');

  expect(host.textContent).not.toContain('함께 삭제됩니다');
  expect(confirm.isConnected).toBe(false);
  const sole = button('샘플 그룹 하위 블록 1 삭제');
  expect(sole.getAttribute('aria-disabled')).toBe('true');
  expect(document.activeElement).toBe(spanControl('샘플 그룹 하위 블록 1 PC 칸 수'));
  // 떨어져 나간 확인 버튼을 눌러도 지우지 않고 알리지 않는다
  await act(async () => confirm.click());
  expect(renderedDocument().blocks[3].children).toEqual([group.children[1]]);
  expect(announcement()).toBe('‘샘플 그룹 하위 블록 1’ 블록을 삭제했습니다.');
});

it('확인 단계에 포커스가 있을 때 막혀도 포커스는 같은 블록 안에 남는다', async () => {
  const fetchImpl = vi.fn(createSyntheticDraftFetch());
  await render(<GridDraftEditor fetchImpl={fetchImpl} />);
  await click('샘플 그룹 하위 블록 2 삭제');
  expect(document.activeElement).toBe(button('샘플 그룹 하위 블록 2 삭제 확인'));
  // 포커스를 확인 단계에 둔 채 다른 경로(키보드 없이)로 앞 형제를 지운다
  await act(async () => button('샘플 그룹 하위 블록 1 삭제').click());
  expect(host.textContent).not.toContain('함께 삭제됩니다');
  expect(button('샘플 그룹 하위 블록 1 삭제').getAttribute('aria-disabled')).toBe('true');
  // 남은 형제(막힌 중첩 그룹)로 포커스가 간다. 사라진 확인 버튼에 남지 않는다
  expect(document.activeElement).toBe(spanControl('샘플 그룹 하위 블록 1 PC 칸 수'));
});

it('문서를 새로 열면 편집 칸을 다시 마운트해 확정 실패 상태가 다른 이미지로 넘어가지 않는다', async () => {
  stubObjectUrls();
  const replaced: PageDocument = {
    ...IMAGE_DOCUMENT,
    blocks: IMAGE_DOCUMENT.blocks.map((block) =>
      block.type === 'image' ? { ...block, assetId: NEW_ASSET } : block,
    ),
  };
  const documentRequests = vi
    .fn<typeof fetch>()
    .mockResolvedValueOnce(ok(imageDraft(2)))
    .mockResolvedValueOnce(ok(imageDraft(3, replaced)));
  const { fetchImpl, uploadPaths } = withUploads(documentRequests, () =>
    Response.json({ message: 'gateway timeout' }, { status: 504 }),
  );
  await render(imageEditor(fetchImpl));
  await pickFile('이미지 이미지 교체');
  expect(button('이미지 이미지 교체 다시 확인')).toBeDefined();

  await click('최신 초안 조회');
  expect(host.textContent).toContain('초안 버전 3');
  expect(hasButton('이미지 이미지 교체 다시 확인')).toBe(false);
  expect(renderedDocument()).toEqual(replaced);
  expect(uploadPaths.filter((path) => path === 'confirm')).toHaveLength(1);
});

it('그룹에 이미지를 추가하는 중에 그 그룹의 앞 형제를 지워도 같은 그룹에 넣는다', async () => {
  stubObjectUrls();
  const gates = confirmGates();
  const nestedText: Block = {
    type: 'text',
    desktopSpan: 12,
    mobileSpan: 12,
    runs: [{ text: '안쪽', marks: [] }],
  };
  const doc: PageDocument = {
    schemaVersion: 2,
    blocks: [
      {
        type: 'group',
        desktopSpan: 12,
        mobileSpan: 12,
        children: [
          { type: 'text', desktopSpan: 12, mobileSpan: 12, runs: [{ text: '앞', marks: [] }] },
          { type: 'group', desktopSpan: 12, mobileSpan: 12, children: [nestedText] },
        ],
      },
    ],
  };
  const documentRequests = vi.fn<typeof fetch>().mockResolvedValueOnce(ok(imageDraft(2, doc)));
  const { fetchImpl } = withUploads(documentRequests, gates.confirm);
  await render(imageEditor(fetchImpl));

  const addChild = button('그룹 하위 블록 2에 하위 블록 추가');
  await act(async () => addChild.click());
  const addImage = [...addChild.parentElement!.querySelectorAll('button')].find(
    (candidate) => candidate.textContent === '이미지 추가',
  );
  await act(async () => addImage!.click());
  await pickFile('그룹 하위 블록 2에 추가할 이미지 파일');
  await click('그룹 하위 블록 1 삭제');
  expect(host.textContent).toContain('이미지를 올리는 중입니다.');
  await act(async () => gates.release());

  expect(renderedDocument().blocks[0].children).toEqual([
    {
      type: 'group',
      desktopSpan: 12,
      mobileSpan: 12,
      children: [
        nestedText,
        {
          type: 'image',
          desktopSpan: 12,
          mobileSpan: 12,
          assetId: NEW_ASSET,
          decorative: false,
          alt: { ko: '', en: '' },
        },
      ],
    },
  ]);
});

it('스키마 2 문서에서 이미지를 모두 지워도 스키마 2로 저장한다(플래그와 무관)', async () => {
  stubObjectUrls();
  const textOnly: PageDocument = { schemaVersion: 2, blocks: [IMAGE_DOCUMENT.blocks[0]!] };
  const documentRequests = vi
    .fn<typeof fetch>()
    .mockResolvedValueOnce(ok(imageDraft(2)))
    .mockResolvedValueOnce(ok(imageDraft(3, textOnly)));
  const { fetchImpl } = withImages(documentRequests);
  await render(liveEditor(fetchImpl));

  await click('이미지 삭제');
  await click('그룹 삭제');
  await click('그룹 삭제 확인');
  expect(renderedDocument()).toEqual(textOnly);
  await click('초안 저장');
  expect(host.textContent).toContain('초안을 저장했습니다.');
  const body = JSON.parse(String(documentRequests.mock.calls[1]?.[1]?.body));
  expect(JSON.parse(body.documentJson)).toEqual(textOnly);
});

it('최상위 이미지 블록을 교체 업로드 중에 지우면 업로드를 취소한다', async () => {
  stubObjectUrls();
  const gates = confirmGates();
  const documentRequests = vi.fn<typeof fetch>().mockResolvedValueOnce(ok(imageDraft(2)));
  const { fetchImpl } = withUploads(documentRequests, gates.confirm);
  await render(imageEditor(fetchImpl));

  await pickFile('이미지 이미지 교체');
  expect(host.textContent).toContain('이미지를 올리는 중입니다.');
  await click('이미지 삭제');
  expect(host.textContent).not.toContain('이미지를 올리는 중입니다.');
  expect(document.activeElement).toBe(button('그룹 순서 바꾸기'));
  await act(async () => gates.release());
  expect(renderedDocument()).toEqual({
    schemaVersion: 2,
    blocks: [IMAGE_DOCUMENT.blocks[0], IMAGE_DOCUMENT.blocks[2]],
  });
  expect(button('초안 저장').disabled).toBe(false);
});

const PICKED = ['101', '102', '103'];

/** 저장 원문에는 이름이 없어 화면 이름은 `샘플 그룹`, `샘플 그룹 2`다 */
function pickGroup(key: string): EditorBlock {
  return {
    key,
    label: '샘플 그룹',
    block: {
      type: 'group',
      desktopSpan: 12,
      mobileSpan: 12,
      children: PICKED.map((productId) => ({
        type: 'product',
        desktopSpan: 3,
        mobileSpan: 6,
        productId,
      })),
    },
  };
}

function childIds() {
  return renderedDocument().blocks[0].children.map(
    (child: { productId: string }) => child.productId,
  );
}

function previewIds() {
  return [...host.querySelectorAll('[data-testid="grid-preview-group-grid"] p.font-mono')].map(
    (element) => element.textContent,
  );
}

function handle(label: string) {
  return button(`${label} 순서 바꾸기`);
}

async function press(code: string, target: EventTarget = document) {
  await act(async () => {
    target.dispatchEvent(
      new KeyboardEvent('keydown', {
        code,
        key: code === 'Space' ? ' ' : code,
        bubbles: true,
        cancelable: true,
      }),
    );
    // 키보드 센서는 집은 다음 틱에 문서 keydown을 듣는다
    await new Promise((resolve) => setTimeout(resolve, 0));
  });
}

/** jsdom은 좌표가 모두 0이라, 키보드 끌기가 이웃을 찾도록 행 순서대로 좌표를 준다 */
async function withRowRects(run: () => Promise<void>) {
  const scrollIntoView = Element.prototype.scrollIntoView;
  Element.prototype.scrollIntoView = vi.fn();
  const rects = vi.spyOn(Element.prototype, 'getBoundingClientRect').mockImplementation(function (
    this: Element,
  ) {
    const row = this.closest('li');
    const index = row ? [...row.parentElement!.children].indexOf(row) : 0;
    return DOMRect.fromRect({ x: 0, y: index * 100, width: 100, height: 50 });
  });
  try {
    await run();
  } finally {
    rects.mockRestore();
    Element.prototype.scrollIntoView = scrollIntoView;
  }
}

it('상품 픽 그룹의 순서를 버튼으로 바꿔 저장하면 다시 열어도 순서·내용·칸 수가 남는다', async () => {
  const fetchImpl = vi.fn(createSyntheticDraftFetch([pickGroup('picks')]));
  await render(<GridDraftEditor fetchImpl={fetchImpl} />);
  const [first, second, third] = renderedDocument().blocks[0].children;
  expect(previewIds()).toEqual(PICKED);

  await click('샘플 그룹 하위 블록 3 위로');
  expect(announcement()).toBe('‘샘플 그룹 하위 블록 3’ 블록을 2번째로 옮겼습니다.');
  expect(document.activeElement).toBe(button('샘플 그룹 하위 블록 2 위로'));
  expect(childIds()).toEqual(['101', '103', '102']);
  expect(previewIds()).toEqual(['101', '103', '102']);

  await click('초안 저장');
  await render(null);
  await render(<GridDraftEditor fetchImpl={fetchImpl} />);
  expect(renderedDocument().blocks[0].children).toEqual([first, third, second]);
  expect(previewIds()).toEqual(['101', '103', '102']);
});

it('하위 블록 이동은 끝에서 막고 반대 버튼으로 초점을 옮긴다', async () => {
  const fetchImpl = vi.fn(createSyntheticDraftFetch([pickGroup('picks')]));
  await render(<GridDraftEditor fetchImpl={fetchImpl} />);
  expect(button('샘플 그룹 하위 블록 1 위로').disabled).toBe(true);
  expect(button('샘플 그룹 하위 블록 3 아래로').disabled).toBe(true);

  await click('샘플 그룹 하위 블록 2 위로');
  expect(document.activeElement).toBe(button('샘플 그룹 하위 블록 1 아래로'));
  await click('샘플 그룹 하위 블록 2 아래로');
  expect(document.activeElement).toBe(button('샘플 그룹 하위 블록 3 위로'));
  expect(childIds()).toEqual(['102', '103', '101']);
});

it('중첩 그룹 안의 순서와 중첩 그룹 자체의 순서를 바꾸고, 하위가 하나면 옮길 수 없다', async () => {
  const fetchImpl = vi.fn(createSyntheticDraftFetch());
  await render(<GridDraftEditor fetchImpl={fetchImpl} />);
  const [text, nested] = (sampleBlocks[3]!.block as Extract<Block, { type: 'group' }>).children;
  const [one, two] = (nested as Extract<Block, { type: 'group' }>).children;

  await click('샘플 그룹 하위 블록 2 하위 블록 1 아래로');
  expect(announcement()).toBe('‘샘플 그룹 하위 블록 2 하위 블록 1’ 블록을 2번째로 옮겼습니다.');
  expect(document.activeElement).toBe(button('샘플 그룹 하위 블록 2 하위 블록 2 위로'));
  expect(renderedDocument().blocks[3].children).toEqual([
    text,
    { ...nested, children: [two, one] },
  ]);

  await click('샘플 그룹 하위 블록 2 위로');
  expect(document.activeElement).toBe(button('샘플 그룹 하위 블록 1 아래로'));
  expect(renderedDocument().blocks[3].children).toEqual([
    { ...nested, children: [two, one] },
    text,
  ]);

  await click('샘플 그룹 하위 블록 2 삭제');
  expect(button('샘플 그룹 하위 블록 1 위로').disabled).toBe(true);
  expect(button('샘플 그룹 하위 블록 1 아래로').disabled).toBe(true);
});

it('하위 블록을 키보드로 끌어 옮기면 손잡이에 초점이 남고, Esc로 취소하면 그대로다', async () => {
  await withRowRects(async () => {
    const fetchImpl = vi.fn(createSyntheticDraftFetch([pickGroup('picks')]));
    await render(<GridDraftEditor fetchImpl={fetchImpl} />);
    const moving = handle('샘플 그룹 하위 블록 1');
    moving.focus();

    await press('Space', moving);
    await press('ArrowDown');
    await press('Space');
    expect(childIds()).toEqual(['102', '101', '103']);
    expect(document.activeElement).toBe(moving);
    expect(moving.getAttribute('aria-label')).toBe('샘플 그룹 하위 블록 2 순서 바꾸기');

    const saved = renderedDocument();
    await press('Space', moving);
    await press('ArrowDown');
    await press('Escape');
    expect(renderedDocument()).toEqual(saved);
    expect(moving.disabled).toBe(false);
  });
});

it('한 목록을 끄는 동안 다른 목록의 손잡이와 저장을 막고, 끄는 손잡이는 막지 않는다', async () => {
  await withRowRects(async () => {
    const fetchImpl = vi.fn(createSyntheticDraftFetch([pickGroup('picks'), pickGroup('more')]));
    await render(<GridDraftEditor fetchImpl={fetchImpl} />);
    await changeSpan('5', '샘플 그룹 PC 칸 수');
    const others = () => [handle('샘플 그룹'), handle('샘플 그룹 2 하위 블록 1')];

    const child = handle('샘플 그룹 하위 블록 1');
    await press('Space', child);
    for (const other of others()) expect(other.disabled).toBe(true);
    expect(button('샘플 그룹 아래로').disabled).toBe(true);
    expect(child.disabled).toBe(false);
    expect(handle('샘플 그룹 하위 블록 2').disabled).toBe(false);
    expect(button('초안 저장').disabled).toBe(true);
    await press('Escape');
    for (const other of others()) expect(other.disabled).toBe(false);
    expect(button('초안 저장').disabled).toBe(false);

    const top = handle('샘플 그룹');
    await press('Space', top);
    expect(top.disabled).toBe(false);
    expect(handle('샘플 그룹 하위 블록 1').disabled).toBe(true);
    expect(handle('샘플 그룹 2 하위 블록 1').disabled).toBe(true);
    await press('Escape');
    expect(handle('샘플 그룹 하위 블록 1').disabled).toBe(false);
  });
});

it('하위 이미지 교체 중 순서를 바꿔도 올린 자산은 같은 이미지에 들어간다', async () => {
  stubObjectUrls();
  const gates = confirmGates();
  const documentRequests = vi
    .fn<typeof fetch>()
    .mockResolvedValueOnce(ok(imageDraft(2, GROUPED_IMAGES)));
  const { fetchImpl, assetPaths } = withUploads(documentRequests, gates.confirm);
  await render(imageEditor(fetchImpl));
  const [text, meaningful, decorative] = (
    GROUPED_IMAGES.blocks[0] as Extract<Block, { type: 'group' }>
  ).children;
  const previews = [...assetPaths];

  await pickFile('그룹 하위 블록 2 이미지 교체');
  await click('그룹 하위 블록 2 위로');
  expect(host.textContent).toContain('이미지를 올리는 중입니다.');
  expect(assetPaths).toEqual(previews);

  await act(async () => gates.release());
  expect(renderedDocument().blocks[0].children).toEqual([
    { ...meaningful, assetId: NEW_ASSET },
    text,
    decorative,
  ]);
  expect(assetPaths).toEqual([...previews, `${LIVE_PATH}/assets/${NEW_ASSET}`]);
});
