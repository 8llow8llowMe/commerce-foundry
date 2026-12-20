import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  DEFAULT_CATALOG_CURRENCY,
  getCatalogCurrencyPreference,
  setCatalogCurrency,
} from './currency-preference';

const { cookies, get, set } = vi.hoisted(() => ({
  cookies: vi.fn(),
  get: vi.fn(),
  set: vi.fn(),
}));
vi.mock('next/headers', () => ({ cookies }));

const cookieName = 'cf_catalog_currency';

function formWith(...values: string[]): FormData {
  const form = new FormData();
  for (const value of values) form.append('currency', value);
  return form;
}

beforeEach(() => {
  get.mockReset();
  set.mockReset();
  cookies.mockReset().mockResolvedValue({ get, set });
});
afterEach(() => {
  vi.unstubAllEnvs();
});

describe('표시 통화 설정과 쿠키', () => {
  it.each([undefined, '', 'USD,EUR', 'KRW,'])(
    '비어 있거나 유효하지 않은 허용 목록 %j는 기존 조회를 사용한다',
    async (configured) => {
      vi.stubEnv('STORE_SELECTABLE_CURRENCIES', configured);
      await expect(getCatalogCurrencyPreference()).resolves.toEqual({
        currencies: [],
        currency: undefined,
      });
      await setCatalogCurrency(formWith('USD'));
      expect(cookies).not.toHaveBeenCalled();
    },
  );

  it('허용 목록의 통화를 설정 순서대로 중복 없이 반환한다', async () => {
    vi.stubEnv('STORE_SELECTABLE_CURRENCIES', 'USD,KRW,USD');
    await expect(getCatalogCurrencyPreference()).resolves.toEqual({
      currencies: ['USD', 'KRW'],
      currency: undefined,
    });
  });

  it.each(['USD', 'KRW', 'usd', '', undefined])(
    '쿠키 값 %j가 현재 허용 목록에 있을 때만 조회에 사용한다',
    async (stored) => {
      vi.stubEnv('STORE_SELECTABLE_CURRENCIES', 'USD');
      get.mockReturnValue(stored === undefined ? undefined : { value: stored });
      await expect(getCatalogCurrencyPreference()).resolves.toEqual({
        currencies: ['USD'],
        currency: stored === 'USD' ? 'USD' : undefined,
      });
      expect(get).toHaveBeenCalledWith(cookieName);
    },
  );

  it('허용한 통화를 호스트 전용 HttpOnly 쿠키에 저장하고 기본값 선택으로 만료시킨다', async () => {
    vi.stubEnv('STORE_SELECTABLE_CURRENCIES', 'KRW, USD');
    await setCatalogCurrency(formWith('KRW'));
    const options = {
      httpOnly: true,
      sameSite: 'lax',
      secure: expect.any(Boolean),
      path: '/',
    };
    expect(set).toHaveBeenLastCalledWith(cookieName, 'KRW', {
      ...options,
      maxAge: 60 * 60 * 24 * 365,
    });

    await setCatalogCurrency(formWith(DEFAULT_CATALOG_CURRENCY));
    expect(set).toHaveBeenLastCalledWith(cookieName, '', { ...options, maxAge: 0 });
  });

  it('허용하지 않은 통화, 중복 값, 값 없는 폼으로 쿠키를 바꾸지 않는다', async () => {
    vi.stubEnv('STORE_SELECTABLE_CURRENCIES', 'USD');
    for (const submitted of [['KRW'], ['usd'], [' USD'], ['USD', 'USD'], []]) {
      await setCatalogCurrency(formWith(...submitted));
    }
    expect(cookies).not.toHaveBeenCalled();
  });
});
