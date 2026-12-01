import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import { en } from '@/lib/i18n/dictionaries/en';
import { ko } from '@/lib/i18n/dictionaries/ko';
import { AnalyticsConsent, ConsentBanner } from './AnalyticsConsent';
import { AnalyticsSettingsButton } from './AnalyticsSettingsButton';

vi.mock('next/navigation', () => ({ useSelectedLayoutSegment: () => null }));

const buttons = (html: string) =>
  [...html.matchAll(/<button[^>]*class="([^"]*)"[^>]*>([^<]*)<\/button>/g)].map((match) => ({
    className: match[1],
    text: match[2],
  }));

describe('ConsentBanner', () => {
  it('이름 있는 영역에 한 문장 설명 · 방침 링크 · 같은 모양의 두 버튼을 둔다', () => {
    const html = renderToStaticMarkup(
      <ConsentBanner labels={ko.analytics} current={null} onChoose={vi.fn()} />,
    );

    expect(html).toContain(`role="region"`);
    expect(html).toContain(`aria-label="${ko.analytics.region}"`);
    expect(html).toContain(ko.analytics.description);
    expect(html).toContain(`href="/privacy"`);
    const [allow, deny] = buttons(html);
    expect(allow?.text).toBe(ko.analytics.allow);
    expect(deny?.text).toBe(ko.analytics.deny);
    // 어느 쪽도 앞세우지 않는다
    expect(allow?.className).toBe(deny?.className);
    expect(html).not.toContain('aria-pressed');
    // 포커스가 보이고, 임의 색 없이 토큰 클래스만 쓴다
    expect(allow?.className).toContain('focus-visible:outline-fg');
    expect(html).not.toMatch(/\[#|rgb\(/);
  });

  it('유입 목록이 있을 때만 기본 미선택인 추가 동의 항목을 보인다', () => {
    const base = { labels: ko.analytics, current: null, onChoose: vi.fn() };
    expect(renderToStaticMarkup(<ConsentBanner {...base} />)).not.toContain('type="checkbox"');
    const html = renderToStaticMarkup(<ConsentBanner {...base} offerAttribution />);
    expect(html).toContain('type="checkbox"');
    expect(html).toContain(ko.analytics.attribution);
    expect(html).not.toContain('checked');
  });

  it('다시 열면 지금 설정을 알리고 고른 쪽을 눌림 상태로 표시한다', () => {
    const html = renderToStaticMarkup(
      <ConsentBanner labels={en.analytics} current="denied" onChoose={vi.fn()} />,
    );

    expect(html).toContain('Current setting: Don&#x27;t allow');
    expect(html).toMatch(/aria-pressed="false"[^>]*>Allow</);
    expect(html).toMatch(/aria-pressed="true"[^>]*>Don&#x27;t allow</);
  });

  it('모바일은 흐름대로(고정 하단 바를 가리지 않게), PC 만 떠 있다', () => {
    const html = renderToStaticMarkup(
      <ConsentBanner labels={ko.analytics} current={null} onChoose={vi.fn()} />,
    );
    const region = html.match(/<div[^>]*role="region"[^>]*class="([^"]*)"/)?.[1] ?? '';

    expect(region.split(' ')).not.toContain('fixed');
    expect(region).toContain('lg:fixed');
  });

  it('허용을 저장하지 못하면 보내지 않는다고 알린다', () => {
    const html = renderToStaticMarkup(
      <ConsentBanner labels={ko.analytics} current={null} saveFailed onChoose={vi.fn()} />,
    );

    expect(html).toContain(
      `<p role="alert" class="mt-2 text-xs text-danger">${ko.analytics.saveFailed}</p>`,
    );
  });
});

describe('AnalyticsConsent', () => {
  it('서버 렌더에서는 쿠키를 읽지 않으므로 그리지 않는다(hydration 뒤에 나타난다)', () => {
    expect(renderToStaticMarkup(<AnalyticsConsent />)).toBe('');
  });
});

describe('AnalyticsSettingsButton', () => {
  it('푸터 목록 항목으로, 배너를 가리키는 접힘 상태와 함께 그린다', () => {
    const html = renderToStaticMarkup(
      <AnalyticsSettingsButton label={ko.footer.analyticsSettings} />,
    );

    expect(html).toBe(
      `<li><button id="analytics-settings" type="button" aria-expanded="false" aria-controls="analytics-consent">${ko.footer.analyticsSettings}</button></li>`,
    );
  });
});
