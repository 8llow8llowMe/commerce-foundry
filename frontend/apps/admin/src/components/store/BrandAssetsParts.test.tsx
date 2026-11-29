import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import type { BrandPublication } from '@/lib/brand-assets/types';
import {
  BrandHeaderPreview,
  IconPreview,
  PublicationHistory,
  restoredText,
  SlotEditor,
} from './BrandAssetsParts';

const ID = '44444444-4444-4444-8444-444444444444';
const PREVIEW = `/api/v1/admin/store/brand-assets/uploads/LOGO/${ID}`;
const logo = { assetId: ID, previewUrl: PREVIEW, altText: '쇼핑몰 로고' };

const row = (version: string, extra: Partial<BrandPublication> = {}): BrandPublication => ({
  version,
  actorMemberId: '77',
  createdAt: '2026-11-01T03:00:00Z',
  restoredFromVersion: null,
  assets: { logo: { ...logo }, darkLogo: null, icon: null },
  ...extra,
});

const noop = () => {};

describe('BrandHeaderPreview', () => {
  it('PC · 모바일 헤더 띠에 같은 로고를 스토어프론트와 같은 높이로 올린다', () => {
    const html = renderToStaticMarkup(
      <BrandHeaderPreview value={logo} backdrop="checker" label="쇼핑몰" />,
    );
    expect(html.match(/<img /g)).toHaveLength(2);
    expect(html).toContain(`src="${PREVIEW}"`);
    expect(html).toContain('alt="쇼핑몰 로고"');
    expect(html).toContain('h-16');
    expect(html).toContain('h-10 w-auto max-w-80');
    expect(html).toContain('w-[375px]');
    expect(html).toContain('h-8 w-auto');
    expect(html).toContain('data-backdrop="checker"');
  });

  it('로고가 없으면 쇼핑몰 이름 글자 자리로 보인다', () => {
    const html = renderToStaticMarkup(
      <BrandHeaderPreview value={null} backdrop="light" label="쇼핑몰" />,
    );
    expect(html).not.toContain('<img');
    expect(html).toContain('쇼핑몰 이름(글자)');
  });

  it('미리보기 경로가 아닌 주소는 그리지 않는다', () => {
    const html = renderToStaticMarkup(
      <BrandHeaderPreview
        value={{ ...logo, previewUrl: 'https://example.com/a.png' }}
        backdrop="dark"
        label="쇼핑몰"
      />,
    );
    expect(html).not.toContain('<img');
    expect(html).toContain('미리보기를 열 수 없습니다');
  });
});

describe('IconPreview', () => {
  it('탭(16px) · 32px · 홈 화면 아이콘으로 보인다', () => {
    const html = renderToStaticMarkup(
      <IconPreview
        value={{ ...logo, previewUrl: PREVIEW.replace('LOGO', 'ICON') }}
        backdrop="checker"
      />,
    );
    expect(html.match(/<img /g)).toHaveLength(3);
    expect(html).toContain('size-4');
    expect(html).toContain('size-8');
    expect(html).toContain('size-[90px]');
  });
});

describe('SlotEditor', () => {
  const render = (slot: 'logo' | 'darkLogo' | 'icon', value: typeof logo | null) =>
    renderToStaticMarkup(
      <SlotEditor
        slot={slot}
        value={value}
        upload={{ uploading: false, error: null }}
        errors={{ [`${slot}.altText`]: ['대체 텍스트 오류'] }}
        locked={false}
        backdrop="checker"
        onPick={noop}
        onAltText={noop}
        onRemove={noop}
      />,
    );

  it('빈 칸은 올리기 버튼과 파일 안내만, 대체 텍스트 칸은 없다', () => {
    const html = render('logo', null);
    expect(html).toContain('이미지 올리기');
    expect(html).toContain('accept="image/png,.png"');
    expect(html).toContain('권장 크기 가로 400~800px');
    expect(html).not.toContain('대체 텍스트');
    expect(html).not.toContain('지우기');
  });

  it('채운 칸은 교체 · 지우기와 대체 텍스트(로고 필수 · 아이콘 선택)를 보인다', () => {
    const html = render('logo', logo);
    expect(html).toContain('이미지 교체');
    expect(html).toContain('지우기');
    expect(html).toContain('대체 텍스트 (필수)');
    expect(html).toContain('대체 텍스트 오류');
    expect(html).toContain('aria-invalid="true"');
    expect(render('icon', logo)).toContain('대체 텍스트 (선택)');
  });

  it('어두운 배경용 로고는 쓰이는 때를 알리고 어두운 띠 위에 보인다', () => {
    const html = render('darkLogo', logo);
    expect(html).toContain('어두운 테마를 켤 때');
    expect(html).toContain('data-backdrop="dark"');
  });

  it('아이콘 칸은 정사각형 권장 크기를 알린다', () => {
    expect(render('icon', null)).toContain('512×512px');
  });

  it('올리는 중이면 버튼이 막히고, 실패 문구를 보인다', () => {
    const html = renderToStaticMarkup(
      <SlotEditor
        slot="logo"
        value={null}
        upload={{ uploading: true, error: 'PNG 파일만' }}
        errors={{}}
        locked={false}
        backdrop="checker"
        onPick={noop}
        onAltText={noop}
        onRemove={noop}
      />,
    );
    // disabled 가 아니라 aria-disabled — 포커스가 버튼에 남는다
    expect(html).toMatch(/<button[^>]*aria-disabled="true"[^>]*>올리는 중…<\/button>/);
    expect(html).not.toMatch(/<button[^>]*disabled=""/);
    expect(html).toContain('PNG 파일만');
  });
});

describe('PublicationHistory', () => {
  const rows = [row('9', { restoredFromVersion: '4' }), row('7'), row('4')];

  it('지금 공개 중인 줄에는 되돌리기가 없고, 다른 줄에는 있다. 관리자 식별자는 보이지 않는다', () => {
    const html = renderToStaticMarkup(
      <PublicationHistory
        rows={rows}
        currentVersion="9"
        confirming={null}
        pending={false}
        locked={false}
        onAsk={noop}
        onCancel={noop}
        onRestore={noop}
      />,
    );
    expect(html).toContain('지금 공개 중');
    expect(html.match(/이 게시본으로 되돌리기/g)).toHaveLength(2);
    expect(html).toContain('게시본으로 되돌림');
    expect(html).not.toContain('77');
  });

  it('확인 중인 줄은 되돌리기 확인을 보이고 초안은 그대로라고 알린다', () => {
    const html = renderToStaticMarkup(
      <PublicationHistory
        rows={rows}
        currentVersion="9"
        confirming="7"
        pending={false}
        locked={false}
        onAsk={noop}
        onCancel={noop}
        onRestore={noop}
      />,
    );
    expect(html).toContain('role="alertdialog"');
    expect(html).toContain('편집 중인 초안은 바뀌지 않습니다');
  });

  it('이력이 없으면 안내', () => {
    const html = renderToStaticMarkup(
      <PublicationHistory
        rows={[]}
        currentVersion={null}
        confirming={null}
        pending={false}
        locked={false}
        onAsk={noop}
        onCancel={noop}
        onRestore={noop}
      />,
    );
    expect(html).toContain('아직 게시한 적이 없습니다');
  });
});

describe('restoredText', () => {
  it('원래 게시본이 불러온 이력에 있으면 시각을, 없으면 시각 없이', () => {
    const restored = row('9', { restoredFromVersion: '4' });
    expect(restoredText(restored, [restored, row('4')])).toMatch(/게시본으로 되돌림$/);
    expect(restoredText(restored, [restored])).toBe('이전 게시본으로 되돌림');
    expect(restoredText(row('4'), [])).toBeNull();
  });
});
