// @vitest-environment jsdom
import { errorEnvelope } from '@cf/api-client';
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import AdminPageDraftEntry from './page';

const { push, replace } = vi.hoisted(() => ({ push: vi.fn(), replace: vi.fn() }));
vi.mock('next/navigation', () => ({ useRouter: () => ({ push, replace }) }));

const ID = '9223372036854775807';
const TITLE = '봄 기획전 🌷';
const SLUG = 'spring-collection';
const documentJson = '{"schemaVersion":1,"blocks":[]}';
const fetcher = vi.fn<typeof fetch>();
let host: HTMLDivElement;
let root: Root;

beforeEach(async () => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  vi.stubGlobal('fetch', fetcher);
  fetcher.mockReset();
  push.mockReset();
  replace.mockReset();
  host = document.createElement('div');
  document.body.append(host);
  root = createRoot(host);
  await act(async () => root.render(<AdminPageDraftEntry />));
});

afterEach(async () => {
  await act(async () => root.unmount());
  host.remove();
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

function field(label: string): HTMLInputElement {
  const input = [...host.querySelectorAll('input')].find(
    (element) => element.labels?.[0]?.textContent === label,
  );
  if (!input) throw new Error(`입력란 없음: ${label}`);
  return input;
}

async function enter(label: string, value: string) {
  const input = field(label);
  await act(async () => {
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(input, value);
    input.dispatchEvent(new Event('input', { bubbles: true }));
  });
}

function submitButton(formIndex = 0) {
  const button = host.querySelectorAll<HTMLButtonElement>('button[type=submit]').item(formIndex);
  if (!button) throw new Error(`제출 버튼 없음: ${formIndex}`);
  return button;
}

async function submit(formIndex = 0) {
  await act(async () => submitButton(formIndex).click());
}

async function fillDraft() {
  await enter('페이지 제목', TITLE);
  await enter('공개 주소 (slug)', SLUG);
}

function deferredResponse() {
  let resolve!: (response: Response) => void;
  const promise = new Promise<Response>((complete) => {
    resolve = complete;
  });
  return { promise, resolve };
}

function created(overrides: Record<string, unknown> = {}) {
  return Response.json(
    {
      dataHeader: { success: true },
      dataBody: {
        pageId: ID,
        slug: SLUG,
        title: TITLE,
        version: 1,
        schemaVersion: 1,
        documentJson,
        authoredBy: '42',
        createdAt: '2026-01-01T00:00:00Z',
        ...overrides,
      },
    },
    { status: 201, headers: { location: 'https://other.invalid/api/v1/admin/pages/42' } },
  );
}

it('posts one empty draft and opens the editor at the returned Long ID', async () => {
  const pending = deferredResponse();
  fetcher.mockReturnValueOnce(pending.promise);
  await fillDraft();

  await act(async () => {
    const form = submitButton().form!;
    for (let index = 0; index < 2; index++) {
      form.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
    }
  });

  expect(submitButton().disabled).toBe(true);
  expect(submitButton(1).disabled).toBe(true);
  expect(fetcher).toHaveBeenCalledTimes(1);
  const [path, init] = fetcher.mock.calls[0]!;
  expect(path).toBe('/api/v1/admin/pages');
  expect(init?.method).toBe('POST');
  expect(JSON.parse(String(init?.body))).toEqual({ slug: SLUG, title: TITLE, documentJson });
  expect(replace).not.toHaveBeenCalled();

  await act(async () => pending.resolve(created()));
  expect(replace).toHaveBeenCalledExactlyOnceWith(`/displays/pages/${ID}`);
  expect(host.querySelector('a')?.getAttribute('href')).toBe(`/displays/pages/${ID}`);
  expect(host.querySelector('form')).toBeNull();
});

it('does not redirect when a pending creation returns after leaving the form', async () => {
  const pending = deferredResponse();
  fetcher.mockReturnValueOnce(pending.promise);
  await fillDraft();
  await submit();
  await act(async () => root.render(null));
  expect(fetcher.mock.calls[0]?.[1]?.signal?.aborted).toBe(true);

  await act(async () => pending.resolve(created()));
  expect(replace).not.toHaveBeenCalled();
});

it('rejects invalid title and slug locally without sending a request', async () => {
  await enter('페이지 제목', '<기획전>');
  await enter('공개 주소 (slug)', 'Spring--Collection');
  await submit();
  expect(field('페이지 제목').getAttribute('aria-invalid')).toBe('true');
  expect(field('공개 주소 (slug)').getAttribute('aria-invalid')).toBe('true');
  expect(fetcher).not.toHaveBeenCalled();
});

it('rejects overlong creation values without shortening them', async () => {
  const title = '가'.repeat(101);
  const slug = 'a'.repeat(81);
  await enter('페이지 제목', title);
  await enter('공개 주소 (slug)', slug);
  await submit();
  expect(field('페이지 제목').value).toBe(title);
  expect(field('공개 주소 (slug)').value).toBe(slug);
  expect(field('페이지 제목').hasAttribute('maxlength')).toBe(false);
  expect(field('공개 주소 (slug)').hasAttribute('maxlength')).toBe(false);
  expect(fetcher).not.toHaveBeenCalled();
});

it('allows entering an existing Long ID and rejects out-of-range and noncanonical IDs', async () => {
  for (const invalid of ['12345678901234567890', '9223372036854775808', '01', '../versions']) {
    await enter('페이지 ID', invalid);
    await submit(1);
    expect(field('페이지 ID').value).toBe(invalid);
    expect(field('페이지 ID').hasAttribute('maxlength')).toBe(false);
    expect(field('페이지 ID').getAttribute('aria-invalid')).toBe('true');
    expect(push).not.toHaveBeenCalled();
  }
  await enter('페이지 ID', ID);
  await submit(1);
  expect(push).toHaveBeenCalledExactlyOnceWith(`/displays/pages/${ID}`);
  expect(fetcher).not.toHaveBeenCalled();
});

it('keeps both inputs and marks the slug field on a duplicate slug', async () => {
  fetcher.mockResolvedValueOnce(
    Response.json(errorEnvelope('PAGE_DOCUMENT_020', 'duplicate'), { status: 409 }),
  );
  await fillDraft();
  await submit();
  expect(field('페이지 제목').value).toBe(TITLE);
  expect(field('공개 주소 (slug)').value).toBe(SLUG);
  expect(field('공개 주소 (slug)').getAttribute('aria-invalid')).toBe('true');
  expect(host.textContent).toContain('이미 사용 중인 주소입니다');
  expect(submitButton().disabled).toBe(false);
  expect(replace).not.toHaveBeenCalled();
  expect(fetcher).toHaveBeenCalledTimes(1);
});

it('associates API input errors with the returned field', async () => {
  const invalid = errorEnvelope('PRODUCT_100', 'invalid field');
  invalid.dataHeader.fieldErrors = [
    { field: 'title', code: 'PAGE_DOCUMENT_102', message: '제목을 확인해 주세요.' },
  ];
  fetcher.mockResolvedValueOnce(Response.json(invalid, { status: 400 }));
  await fillDraft();
  await submit();
  expect(field('페이지 제목').getAttribute('aria-invalid')).toBe('true');
  expect(host.textContent).toContain('제목을 확인해 주세요.');
  expect(replace).not.toHaveBeenCalled();
});

it.each([
  [401, 'SECURITY_001', '로그인이 만료되어 저장하지 못했습니다'],
  [403, 'SECURITY_005', '페이지를 만들 권한이 없습니다'],
])('preserves the form and distinguishes %i', async (status, code, message) => {
  fetcher.mockResolvedValueOnce(Response.json(errorEnvelope(code, 'denied'), { status }));
  await fillDraft();
  await submit();
  expect(host.textContent).toContain(message);
  expect(field('페이지 제목').value).toBe(TITLE);
  expect(field('공개 주소 (slug)').value).toBe(SLUG);
  expect(replace).not.toHaveBeenCalled();
});

it('waits for Retry-After on a 429 without replaying the request', async () => {
  vi.useFakeTimers();
  fetcher.mockResolvedValueOnce(
    Response.json(errorEnvelope('GATEWAY_006', 'too many requests'), {
      status: 429,
      headers: { 'Retry-After': '2' },
    }),
  );
  await fillDraft();
  await submit();
  expect(host.textContent).toContain('2초 뒤에 다시 시도');
  expect(submitButton().disabled).toBe(true);
  await act(async () => vi.advanceTimersByTime(2000));
  expect(submitButton().disabled).toBe(false);
  expect(fetcher).toHaveBeenCalledTimes(1);
  expect(field('공개 주소 (slug)').value).toBe(SLUG);
});

it.each([
  { pageId: 42 },
  { pageId: '9223372036854775808' },
  { pageId: '../versions' },
  { version: 2 },
  { slug: 'different-page' },
  { title: '다른 제목' },
  { documentJson: '{"schemaVersion":1,"blocks":[null]}' },
])('does not enter an editor on a mismatched creation response %o', async (overrides) => {
  fetcher.mockResolvedValueOnce(created(overrides));
  await fillDraft();
  await submit();
  expect(host.textContent).toContain('생성 결과를 확인하지 못했습니다');
  expect(field('페이지 제목').value).toBe(TITLE);
  expect(fetcher).toHaveBeenCalledTimes(1);
  expect(replace).not.toHaveBeenCalled();
});

it('keeps the inputs and does not replay a network failure with an unknown outcome', async () => {
  fetcher.mockRejectedValueOnce(new TypeError('connection lost'));
  await fillDraft();
  await submit();
  expect(host.textContent).toContain('생성 결과를 확인하지 못했습니다');
  expect(field('공개 주소 (slug)').value).toBe(SLUG);
  expect(fetcher).toHaveBeenCalledTimes(1);
  expect(replace).not.toHaveBeenCalled();
});
