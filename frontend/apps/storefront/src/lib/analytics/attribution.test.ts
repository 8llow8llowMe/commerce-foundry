import { describe, expect, it, vi } from 'vitest';
import { landingSourceFields } from './attribution';
import { parseAttributionCatalogue } from './source-config';

const campaign = { utmSource: 'mail', utmMedium: 'email', utmCampaign: 'season' };
const catalogue = {
  hosts: ['search.example.com', 'en.store.example.com'],
  campaigns: [campaign],
  internalHosts: ['en.store.example.com'],
};
const approved = '?utm_source=MAIL&utm_medium=email&utm_campaign=SEASON';

describe('첫 유입의 승인 값', () => {
  it('호스트와 승인된 조합만 돌려주고 경로, 쿼리, 나머지 식별자를 버린다', () => {
    expect(
      landingSourceFields(
        catalogue,
        () =>
          'https://SEARCH.example.com:8443/account/private?contact=alice%40example.com#fragment',
        () => approved + '&click_id=unapproved-tracker',
        'store.example.com',
      ),
    ).toEqual({ referrerHost: 'search.example.com', ...campaign });
  });

  it.each([
    'https://name@search.example.com/path',
    'https://search.example.com.evil.com/',
    'https://search%2eexample.com/',
    'https://en.store.example.com/',
    'https://127.0.0.1/',
    'https://search.example.com./',
    'javascript:search.example.com',
    'https://search.example.com\\@evil.com',
    '',
  ])('확인할 수 없는 출처를 생략한다 (%s)', (referrer) => {
    expect(
      landingSourceFields(
        catalogue,
        () => referrer,
        () => '',
        'store.example.com',
      ),
    ).toEqual({});
  });

  it('현재 호스트인 경우 승인 목록에 있어도 제외한다', () => {
    expect(
      landingSourceFields(
        catalogue,
        () => 'https://search.example.com/',
        () => '',
        'SEARCH.example.com',
      ),
    ).toEqual({});
  });

  it.each([
    approved + '&utm_campaign=SEASON',
    approved.replace('SEASON', 'customer-id'),
    approved.replace('SEASON', 'alice%40example.com'),
    approved.replace('SEASON', '010-1234-5678'),
    approved.replace('&utm_medium=email', ''),
    approved.replace('SEASON', 'a'.repeat(51)),
    approved.replace('SEASON', 'SEASON%0A'),
  ])('모호하거나 승인되지 않은 캠페인은 생략한다', (search) => {
    expect(
      landingSourceFields(
        catalogue,
        () => '',
        () => search,
        'store.example.com',
      ),
    ).toEqual({});
  });

  it('출처 읽기 실패는 이미 승인된 캠페인 필드를 없애지 않는다', () => {
    expect(
      landingSourceFields(
        catalogue,
        () => {
          throw new Error('SecurityError');
        },
        () => approved,
        'store.example.com',
      ),
    ).toEqual(campaign);
  });

  it('비어 있는 범위의 입력을 읽지 않는다', () => {
    const referrer = vi.fn();
    const search = vi.fn();
    expect(
      landingSourceFields({ hosts: [], campaigns: [], internalHosts: [] }, referrer, search, ''),
    ).toEqual({});
    expect(referrer).not.toHaveBeenCalled();
    expect(search).not.toHaveBeenCalled();
  });
});

describe('서버 승인 목록', () => {
  it('없거나 유효하지 않은 설정은 유입 수집을 열지 않는다', () => {
    expect(parseAttributionCatalogue(undefined, [])).toBeUndefined();
    expect(parseAttributionCatalogue('{invalid', [])).toBeUndefined();
    expect(parseAttributionCatalogue('{}', [])).toBeUndefined();
  });

  it('내부 호스트·IP·임의 문자열이 승인 목록에 들어가지 않는다', () => {
    const source = JSON.stringify({
      hosts: [
        'search.example.com',
        'fr.store.example.com',
        '127.0.0.1',
        '192.168.1.1',
        'server.internal',
        'localhost',
        'id01012345678.domain.com',
      ],
      campaigns: [
        campaign,
        { ...campaign, utmCampaign: 'alice@example.com' },
        { ...campaign, utmCampaign: '010-1234-5678' },
        { ...campaign, utmCampaign: 'MixedCase' },
        { utmCampaign: 'season' },
      ],
    });
    expect(parseAttributionCatalogue(source, ['fr.store.example.com'])).toEqual({
      hosts: ['search.example.com'],
      campaigns: [campaign],
      internalHosts: ['fr.store.example.com'],
    });
  });
});
