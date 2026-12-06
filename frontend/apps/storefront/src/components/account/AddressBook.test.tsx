// @vitest-environment jsdom
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { describe, expect, it, vi } from 'vitest';
import { LocaleProvider } from '@/components/i18n/LocaleProvider';
import { ADDRESSES_PATH, type ShippingAddress } from '@/lib/account/types';
import { en } from '@/lib/i18n/dictionaries/en';
import { AddressBook } from './AddressBook';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const ADDRESS: ShippingAddress = {
  addressId: '1',
  label: 'Synthetic home',
  recipientName: 'Synthetic Recipient',
  recipientPhone: '+12025550100',
  countryCode: 'US',
  postalCode: null,
  addressLine1: 'Synthetic Way',
  addressLine2: null,
  city: 'Old City',
  stateProvince: null,
  isDefault: true,
};

function envelope(dataBody: unknown, status = 200, resultCode: string | null = null) {
  return Response.json(
    {
      dataHeader: { success: status < 400, resultCode, resultMessage: null, fieldErrors: null },
      dataBody,
    },
    { status },
  );
}

describe('AddressBook 수정 후 재조회', () => {
  it.each([
    [200, null, 'Address updated.'],
    [409, 'AUTH_022', en.account.address.stale],
    [504, null, en.account.address.unknownOutcome],
  ] as const)(
    'PUT %s 뒤 목록 재조회가 끝나기 전에는 이전 주소를 다시 편집할 수 없다',
    async (status, code, notice) => {
      const updated = { ...ADDRESS, city: 'Updated City' };
      let completeReload!: (response: Response) => void;
      const reload = new Promise<Response>((resolve) => {
        completeReload = resolve;
      });
      const fetchMock = vi
        .fn<typeof fetch>()
        .mockResolvedValueOnce(envelope({ addresses: [ADDRESS], maxCount: 20 }))
        .mockResolvedValueOnce(envelope(status === 200 ? updated : null, status, code))
        .mockReturnValueOnce(reload);
      vi.stubGlobal('fetch', fetchMock);
      const container = document.createElement('div');
      document.body.append(container);
      const root = createRoot(container);
      const editButton = () =>
        container.querySelector<HTMLButtonElement>(
          'button[aria-label="Edit address Synthetic home"]',
        );
      try {
        await act(async () => {
          root.render(
            <LocaleProvider locale="en" prefix="/en" dict={en}>
              <AddressBook shippableCountries={['US']} />
            </LocaleProvider>,
          );
        });
        await act(async () => editButton()!.click());
        await act(async () =>
          container.querySelector<HTMLButtonElement>('button[type="submit"]')!.click(),
        );
        expect(fetchMock.mock.calls.map(([path, init]) => [path, init?.method ?? 'GET'])).toEqual([
          [ADDRESSES_PATH, 'GET'],
          [`${ADDRESSES_PATH}/1`, 'PUT'],
          [ADDRESSES_PATH, 'GET'],
        ]);
        expect(editButton()).toBeNull();
        expect(container.querySelector<HTMLSelectElement>('select')?.disabled).toBe(true);
        expect(container.querySelector<HTMLInputElement>('input[name="city"]')?.disabled).toBe(
          true,
        );
        expect(container.querySelector<HTMLButtonElement>('button[type="submit"]')?.disabled).toBe(
          true,
        );

        await act(async () => completeReload(envelope({ addresses: [updated], maxCount: 20 })));
        expect(container.textContent).toContain(notice);
        expect(container.textContent).toContain('Updated City, United States');
        await act(async () => editButton()!.click());
        expect(container.querySelector<HTMLInputElement>('input[name="city"]')?.value).toBe(
          'Updated City',
        );
      } finally {
        act(() => root.unmount());
        container.remove();
        vi.unstubAllGlobals();
      }
    },
  );
});
