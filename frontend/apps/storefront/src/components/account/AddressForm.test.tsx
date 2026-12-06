// @vitest-environment jsdom
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import { LocaleProvider } from '@/components/i18n/LocaleProvider';
import { emptyDraft, NO_ADDRESS_ERRORS, type AddressErrors } from '@/lib/account/address-form';
import { countryOptions } from '@/lib/account/countries';
import { openPostcode } from '@/lib/account/postcode';
import { en } from '@/lib/i18n/dictionaries/en';
import { AddressForm } from './AddressForm';

vi.mock('@/lib/account/postcode', () => ({ openPostcode: vi.fn(), preloadPostcode: vi.fn() }));

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const render = (countryCode: string, firstAddress = false) =>
  renderToStaticMarkup(
    <AddressForm
      title="새 배송지"
      initial={emptyDraft(countryCode)}
      countries={countryOptions(['US'], 'ko')}
      showDefault
      firstAddress={firstAddress}
      onSave={async () => null}
      onCancel={() => {}}
    />,
  );

const input = (html: string, name: string) =>
  html.match(new RegExp(`<input[^>]*name="${name}"[^>]*>`))?.[0];

describe('AddressForm', () => {
  it('국내는 우편번호 필수 · 주소 검색이 있고 도시 칸이 없다', () => {
    const html = render('KR');
    expect(input(html, 'postalCode')).toContain('required');
    expect(html).toContain('주소 검색');
    expect(input(html, 'city')).toBeUndefined();
    expect(html).toContain('기본 배송지로 저장');
  });

  it('해외는 도시가 필수이고 우편번호는 선택, 주소 검색이 없다', () => {
    const html = render('US');
    expect(input(html, 'city')).toContain('required');
    expect(input(html, 'postalCode')).not.toContain('required');
    expect(html).not.toContain('주소 검색');
    expect(html).toContain('<option value="US" selected="">미국</option>');
  });

  it('첫 배송지는 기본 지정 체크 대신 안내를 보인다', () => {
    const html = render('KR', true);
    expect(html).toContain('첫 배송지는 기본 배송지가 됩니다.');
    expect(html).not.toContain('기본 배송지로 저장');
  });
});

async function withEnglishForm(
  onSave: () => Promise<AddressErrors | null>,
  verify: (container: HTMLDivElement, choose: (countryCode: string) => void) => Promise<void>,
) {
  const container = document.createElement('div');
  const root = createRoot(container);
  try {
    act(() =>
      root.render(
        <LocaleProvider locale="en" prefix="/en" dict={en}>
          <AddressForm
            title="Edit address"
            initial={emptyDraft('KR')}
            countries={countryOptions(['CA'], 'en')}
            showDefault={false}
            firstAddress={false}
            onSave={onSave}
            onCancel={() => {}}
          />
        </LocaleProvider>,
      ),
    );
    const country = container.querySelector('select')!;
    await verify(container, (code) => {
      act(() => {
        country.value = code;
        country.dispatchEvent(new Event('change', { bubbles: true }));
      });
    });
  } finally {
    act(() => root.unmount());
    vi.mocked(openPostcode).mockReset();
  }
}

describe('AddressForm 국가 전환', () => {
  it('이전 국가의 연락처·우편번호 오류는 지우고 공통 입력 오류는 유지한다', async () => {
    const phoneError = en.account.errors.AUTH_123!;
    const postalError = en.account.errors.AUTH_126!;
    const nameError = en.account.errors.AUTH_121!;
    await withEnglishForm(
      async () => ({
        ...NO_ADDRESS_ERRORS,
        postalCode: [postalError],
        recipientPhone: [phoneError],
        recipientName: [nameError],
      }),
      async (container, choose) => {
        await act(async () => {
          container
            .querySelector('form')!
            .dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
        });
        expect(container.textContent).toContain(postalError);
        expect(container.textContent).toContain(phoneError);

        choose('CA');
        expect(container.textContent).not.toContain(postalError);
        expect(container.textContent).not.toContain(phoneError);
        expect(container.textContent).toContain(nameError);
        expect(container.querySelector<HTMLInputElement>('[name="postalCode"]')?.required).toBe(
          false,
        );
        expect(container.querySelector<HTMLInputElement>('[name="city"]')?.required).toBe(true);
      },
    );
  });

  it('국가를 바꾸면 국내 검색 실패 안내와 늦게 도착한 검색 결과를 적용하지 않는다', async () => {
    const search = vi.mocked(openPostcode);
    search.mockRejectedValueOnce(new Error('synthetic search failure')).mockResolvedValueOnce();
    await withEnglishForm(
      async () => null,
      async (container, choose) => {
        const searchButton = () =>
          [...container.querySelectorAll('button')].find(
            (button) => button.textContent === en.account.address.search,
          )!;
        await act(async () => searchButton().click());
        expect(container.textContent).toContain(en.account.address.searchFailed);
        choose('CA');
        expect(container.textContent).not.toContain(en.account.address.searchFailed);

        choose('KR');
        await act(async () => searchButton().click());
        const result = search.mock.calls[1]![0];
        choose('CA');
        act(() => result({ postalCode: '00000', address: 'Synthetic Road' }));
        expect(container.querySelector<HTMLInputElement>('[name="postalCode"]')?.value).toBe('');
        expect(container.querySelector<HTMLInputElement>('[name="addressLine1"]')?.value).toBe('');
      },
    );
  });

  it('해외를 거쳐 국내로 돌아와도 이전 검색의 늦은 실패를 표시하지 않는다', async () => {
    let failSearch!: (error: Error) => void;
    vi.mocked(openPostcode).mockReturnValueOnce(
      new Promise<void>((_, reject) => {
        failSearch = reject;
      }),
    );
    await withEnglishForm(
      async () => null,
      async (container, choose) => {
        const searchButton = [...container.querySelectorAll('button')].find(
          (button) => button.textContent === en.account.address.search,
        )!;
        act(() => searchButton.click());
        choose('CA');
        choose('KR');
        await act(async () => failSearch(new Error('late synthetic search failure')));
        expect(container.textContent).not.toContain(en.account.address.searchFailed);
      },
    );
  });
});
