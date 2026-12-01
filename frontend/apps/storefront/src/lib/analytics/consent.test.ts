import { beforeEach, describe, expect, it, vi } from 'vitest';
import {
  chooseConsent,
  consentCookie,
  consentSnapshot,
  CONSENT_COOKIE,
  isAttributionGranted,
  isBannerVisible,
  isConsentGranted,
  openConsentSettings,
  parseConsent,
  readConsent,
  refreshConsent,
  resetConsentStateForTest,
  subscribeConsent,
  writeConsent,
} from './consent';

/** document.cookie 처럼 쓰면 이름=값 하나가 남는 가짜 쿠키 저장소 */
const jarWith = (initial = '') => {
  let value = initial;
  return {
    get cookie() {
      return value;
    },
    set cookie(next: string) {
      const pair = next.split(';')[0]!;
      const name = pair.split('=')[0]!;
      const rest = value.split('; ').filter((part) => part && part.split('=')[0] !== name);
      value = [...rest, pair].join('; ');
    },
  };
};

const blockedJar = {
  get cookie(): string {
    throw new Error('SecurityError');
  },
  set cookie(_: string) {
    throw new Error('SecurityError');
  },
};

beforeEach(() => resetConsentStateForTest());

describe('parseConsent', () => {
  it('고른 값만 읽고, 없거나 모르는 값이면 null 이다', () => {
    expect(parseConsent(`a=1; ${CONSENT_COOKIE}=granted-v2`)).toBe('granted');
    expect(parseConsent(`${CONSENT_COOKIE}=granted`)).toBeNull();
    expect(parseConsent(`${CONSENT_COOKIE}=denied`)).toBe('denied');
    expect(parseConsent(`${CONSENT_COOKIE}=yes`)).toBeNull();
    expect(parseConsent(`x${CONSENT_COOKIE}=granted-v2`)).toBeNull();
    expect(parseConsent('')).toBeNull();
    expect(parseConsent(undefined)).toBeNull();
  });
});

describe('consentCookie', () => {
  it('선택 값만 1년 동안 두고, https 에서만 Secure 를 붙인다', () => {
    expect(consentCookie('granted', false)).toBe(
      `${CONSENT_COOKIE}=granted-v2; Max-Age=31536000; Path=/; SameSite=Lax`,
    );
    expect(consentCookie('denied', true)).toMatch(/; Secure$/);
  });
});

describe('readConsent · writeConsent', () => {
  it('쓰고 다시 읽는다', () => {
    const jar = jarWith('other=1');

    expect(writeConsent('granted', jar, false)).toBe(true);
    expect(readConsent(jar)).toBe('granted');
    expect(writeConsent('denied', jar, false)).toBe(true);
    expect(readConsent(jar)).toBe('denied');
    expect(jar.cookie).toBe(`other=1; ${CONSENT_COOKIE}=denied`);
  });

  it('쿠키가 막힌 환경에서도 던지지 않고 고르지 않은 것으로 본다', () => {
    expect(readConsent(blockedJar)).toBeNull();
    expect(writeConsent('granted', blockedJar, false)).toBe(false);
    expect(isConsentGranted(blockedJar)).toBe(false);
  });
});

describe('선택 유입 동의', () => {
  it('기본 허용과 유입 허용을 같은 쿠키의 별도 값으로 저장한다', () => {
    const jar = jarWith(`${CONSENT_COOKIE}=granted-v2`);
    expect(isConsentGranted(jar)).toBe(true);
    expect(isAttributionGranted(jar)).toBe(false);

    expect(chooseConsent('granted', jar, true)).toBe(true);
    expect(jar.cookie).toBe(`${CONSENT_COOKIE}=granted-v3`);
    expect(isConsentGranted(jar)).toBe(true);
    expect(isAttributionGranted(jar)).toBe(true);

    expect(chooseConsent('granted', jar)).toBe(true);
    expect(jar.cookie).toBe(`${CONSENT_COOKIE}=granted-v2`);
    expect(isAttributionGranted(jar)).toBe(false);
  });

  it('이전 v2를 읽을 수 있지만 저장 실패하면 유입 선택을 새로 허용하지 않는다', () => {
    const jar = {
      get cookie() {
        return `${CONSENT_COOKIE}=granted-v2`;
      },
      set cookie(_next: string) {
        throw new Error('SecurityError');
      },
    };
    expect(chooseConsent('granted', jar, true)).toBe(false);
    expect(isConsentGranted(jar)).toBe(true);
    expect(isAttributionGranted(jar)).toBe(false);
  });

  it('잠긴 v3를 기본 허용으로 낮추지 못해도 유입을 차단하고 이전 v3 재조회로 풀지 않는다', () => {
    const jar = {
      get cookie() {
        return `${CONSENT_COOKIE}=granted-v3`;
      },
      set cookie(_next: string) {
        throw new Error('SecurityError');
      },
    };
    expect(isAttributionGranted(jar)).toBe(true);
    expect(chooseConsent('granted', jar)).toBe(false);
    refreshConsent(jar);
    expect(isConsentGranted(jar)).toBe(true);
    expect(isAttributionGranted(jar)).toBe(false);
    expect(chooseConsent('granted', jar, true)).toBe(false);
    expect(isAttributionGranted(jar)).toBe(false);

    const writable = jarWith(jar.cookie);
    expect(chooseConsent('granted', writable, true)).toBe(true);
    expect(isAttributionGranted(writable)).toBe(true);
    expect(chooseConsent('denied', writable, true)).toBe(true);
    expect(isAttributionGranted(writable)).toBe(false);
  });
});

describe('동의 상태', () => {
  it('고르지 않았으면 보내지 않는다', () => {
    expect(isConsentGranted(jarWith())).toBe(false);
  });

  it('허용하면 보내고, 철회하면 바로 보내지 않는다', () => {
    const jar = jarWith();

    chooseConsent('granted', jar);
    expect(isConsentGranted(jar)).toBe(true);
    expect(consentSnapshot()).toEqual({ consent: 'granted', open: false, saveFailed: false });

    chooseConsent('denied', jar);
    expect(isConsentGranted(jar)).toBe(false);
  });

  it('허용을 쿠키에 쓰지 못하면 보내지 않고, 배너를 열어 둔 채 저장 실패를 알린다', () => {
    expect(chooseConsent('granted', blockedJar)).toBe(false);

    expect(consentSnapshot()).toEqual({ consent: null, open: false, saveFailed: true });
    expect(isBannerVisible(consentSnapshot())).toBe(true);
    expect(isConsentGranted(blockedJar)).toBe(false);
  });

  it('다른 탭에서 바꾼 값을 다시 읽어 표시에 반영하고, 읽지 못하면 지금 값을 둔다', () => {
    const jar = jarWith();
    chooseConsent('granted', jar);

    jar.cookie = `${CONSENT_COOKIE}=denied`;
    refreshConsent(jar);
    expect(consentSnapshot().consent).toBe('denied');

    refreshConsent(blockedJar);
    expect(consentSnapshot().consent).toBe('denied');

    jar.cookie = `${CONSENT_COOKIE}=granted-v2`;
    refreshConsent(jar);
    expect(consentSnapshot().consent).toBe('granted');
  });

  it.each(['', `${CONSENT_COOKIE}=granted`])(
    '현재 허용 쿠키가 사라지면 메모리의 허용을 버리고 다시 묻는다 (%s)',
    (cookie) => {
      const jar = jarWith();
      chooseConsent('granted', jar);

      refreshConsent(jarWith(cookie));

      expect(consentSnapshot().consent).toBeNull();
      expect(isBannerVisible(consentSnapshot())).toBe(true);
      expect(isConsentGranted(jarWith(cookie))).toBe(false);
    },
  );

  it('다른 탭에서 철회해 쿠키가 바뀌면 이 탭의 다음 전송도 막힌다', () => {
    const jar = jarWith();
    chooseConsent('granted', jar);

    jar.cookie = `${CONSENT_COOKIE}=denied`;

    expect(isConsentGranted(jar)).toBe(false);
  });

  it('쿠키 쓰기가 막혀도 이 화면의 철회는 따른다', () => {
    const jar = jarWith(`${CONSENT_COOKIE}=granted-v2`);
    expect(consentSnapshot().consent).toBeNull(); // 시험의 document 가 없어 기본 저장소는 비어 있다

    chooseConsent('denied', blockedJar);

    expect(isConsentGranted(jar)).toBe(false);
  });

  it('철회 저장에 실패하면 이전 허용을 무시하고 새 허용을 저장한 뒤에만 다시 보낸다', () => {
    let value = `${CONSENT_COOKIE}=granted-v2`;
    let writable = false;
    const jar = {
      get cookie() {
        return value;
      },
      set cookie(next: string) {
        if (writable) value = next.split(';')[0]!;
      },
    };

    refreshConsent(jar);
    expect(isConsentGranted(jar)).toBe(true);
    expect(chooseConsent('denied', jar)).toBe(false);
    expect(isConsentGranted(jar)).toBe(false);

    refreshConsent(jar);
    expect(consentSnapshot().consent).toBe('denied');
    expect(isConsentGranted(jar)).toBe(false);
    expect(chooseConsent('granted', jar)).toBe(false);
    expect(isConsentGranted(jar)).toBe(false);

    writable = true;
    expect(chooseConsent('granted', jar)).toBe(true);
    expect(consentSnapshot().consent).toBe('granted');
    expect(isConsentGranted(jar)).toBe(true);
  });

  it('설정을 다시 열면 지금 값을 유지한 채 배너를 연다', () => {
    const listener = vi.fn();
    const unsubscribe = subscribeConsent(listener);
    chooseConsent('denied', jarWith());

    openConsentSettings();

    expect(consentSnapshot()).toEqual({ consent: 'denied', open: true, saveFailed: false });
    expect(isBannerVisible(consentSnapshot())).toBe(true);
    expect(listener).toHaveBeenCalledTimes(2);
    unsubscribe();
  });

  it('바뀌기 전까지 같은 상태 객체를 돌려준다', () => {
    expect(consentSnapshot()).toBe(consentSnapshot());
  });
});
