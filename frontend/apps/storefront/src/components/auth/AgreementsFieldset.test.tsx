// @vitest-environment jsdom
import { act, useState } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { LocaleProvider } from '@/components/i18n/LocaleProvider';
import { getDictionary } from '@/lib/i18n/dictionaries';
import { AgreementsFieldset, type AgreementErrors } from './AgreementsFieldset';

const errors: AgreementErrors = {
  agreements: [],
  termsOfService: ['Required agreement error'],
  privacyPolicy: [],
  marketing: [],
};

function SignupFields() {
  const [agreements, setAgreements] = useState({
    termsOfService: true,
    privacyPolicy: false,
    marketing: false,
  });

  return (
    <form>
      <input name="email" defaultValue="signup@example.test" />
      <AgreementsFieldset value={agreements} onChange={setAgreements} errors={errors} />
    </form>
  );
}

let container: HTMLDivElement;
let root: Root;

beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  container = document.createElement('div');
  document.body.appendChild(container);
  root = createRoot(container);
});

afterEach(() => {
  act(() => root.unmount());
  container.remove();
  vi.unstubAllGlobals();
});

describe.each([
  ['ko', '', '보기 (새 탭)', '이용약관', '개인정보처리방침'],
  ['en', '/en', 'View (new tab)', 'Terms of Use', 'Privacy Policy'],
] as const)('가입 약관 보기 (%s)', (locale, prefix, notice, termsTitle, privacyTitle) => {
  it('게시본 링크의 언어와 새 탭 안내를 표시하며 입력 및 동의 상태와 독립적이다', () => {
    act(() =>
      root.render(
        <LocaleProvider locale={locale} prefix={prefix} dict={getDictionary(locale)}>
          <SignupFields />
        </LocaleProvider>,
      ),
    );

    const form = container.querySelector('form')!;
    const input = (name: string) => form.querySelector<HTMLInputElement>(`input[name="${name}"]`)!;
    const terms = input('termsOfService');
    const privacy = input('privacyPolicy');
    const marketing = input('marketing');
    const email = input('email');
    const links = Array.from(form.querySelectorAll('a'));

    expect(links.map((link) => link.getAttribute('href'))).toEqual([
      `${prefix}/terms`,
      `${prefix}/privacy`,
    ]);
    for (const [index, title] of [termsTitle, privacyTitle].entries()) {
      const link = links[index]!;
      expect(link.textContent).toBe(notice);
      expect(link.getAttribute('aria-label')).toBe(`${notice} · ${title}`);
      expect(link.target).toBe('_blank');
      expect(link.relList.contains('noopener')).toBe(true);
      expect(link.closest('label')).toBeNull();
      link.addEventListener('click', (event) => event.preventDefault());
      link.focus();
      expect(document.activeElement).toBe(link);
      act(() => link.click());
    }

    expect(email.value).toBe('signup@example.test');
    expect([terms.checked, privacy.checked, marketing.checked]).toEqual([true, false, false]);
    expect([terms.required, privacy.required, marketing.required]).toEqual([true, true, false]);
    expect(form.checkValidity()).toBe(false);
    expect(terms.getAttribute('aria-invalid')).toBe('true');
    expect(document.getElementById(terms.getAttribute('aria-describedby')!)?.textContent).toBe(
      errors.termsOfService[0],
    );

    act(() => privacy.labels![0]!.click());
    expect(form.checkValidity()).toBe(true);
    expect([terms.checked, privacy.checked, marketing.checked]).toEqual([true, true, false]);
    act(() => marketing.click());
    act(() => links[0]!.click());
    expect([terms.checked, privacy.checked, marketing.checked]).toEqual([true, true, true]);
  });
});
