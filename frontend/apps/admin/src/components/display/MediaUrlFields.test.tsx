import { Children, isValidElement, type ReactElement, type ReactNode } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import { createForm, editForm, newVideoItem, type MediaFormItem } from '@/lib/display/form';
import { mediaItem, section } from '@/lib/display/test-fixtures';
import { VIDEO_ACCEPT } from '@/lib/upload/video-upload';
import { MediaUrlFields } from './MediaUrlFields';

const render = (media: MediaFormItem[], errors: Record<string, string[]> = {}) =>
  renderToStaticMarkup(
    <MediaUrlFields
      type="HERO"
      media={media}
      errorsOf={(key) => errors[key] ?? []}
      onChange={() => {}}
    />,
  );

const disabledButton = (html: string, label: string) =>
  new RegExp(`<button[^>]*disabled=""[^>]*>${label}<`).test(html);

describe('MediaUrlFields', () => {
  it('파일 올리기 · 주소 넣기를 안내하고, 주소 · 대체 텍스트 칸과 미리보기를 보인다', () => {
    const html = render(editForm(section('HERO', { items: [mediaItem()] }), 'HERO').media);
    expect(html).toContain('파일을 올리면 주소 칸이 채워집니다');
    expect(html).toContain('1번째 이미지 PC 파일 올리기');
    expect(html).toContain('1번째 이미지 모바일 파일 올리기 (선택)');
    expect(html).toContain('accept="image/jpeg,image/png,image/webp"');
    expect(html).toContain('메인에는 첫 번째 이미지 또는 영상 하나만 보입니다');
    expect(html).toContain('1번째 이미지 PC 주소');
    expect(html).toContain('value="https://cdn.example.test/displays/a-pc.jpg"');
    expect(html).toContain('src="https://cdn.example.test/displays/a-pc.jpg" alt=""');
    expect(html).toContain('value="샘플 사진"');
    expect(html).toContain('1번째 이미지 대체 텍스트 (필수)');
    expect(html).toContain('aria-required="true"');
    expect(html).toContain('권장 이미지: PC 세로 4:5 · 1600×2000px 이상');
  });

  it('하한(1장)이면 빼기가 없고, 빈 주소 칸은 이미지 없음 · 칸 오류를 보인다', () => {
    const html = render(createForm('HERO').media, {
      'media.0.url': ['이미지 주소를 넣어 주세요.'],
    });
    expect(html).not.toContain('빼기');
    expect(html).toContain('이미지 없음');
    expect(html).toContain('이미지 주소를 넣어 주세요.');
  });

  it('여러 장이면 빼기를 두고, 상한(10장)이면 추가를 막는다', () => {
    const two = editForm(section('HERO', { items: [mediaItem(), mediaItem()] }), 'HERO').media;
    expect(render(two)).toContain('aria-label="2번째 이미지 빼기"');
    expect(disabledButton(render(two), '이미지 주소 추가')).toBe(false);
    const ten = Array.from({ length: 10 }, (_, at) => ({ ...two[0]!, id: `row-${at}` }));
    expect(disabledButton(render(ten), '이미지 주소 추가')).toBe(true);
  });

  describe('줄 key(안정 아이디)', () => {
    /** 컴포넌트를 함수로 불러 줄 목록(`<ul>`)의 자식 요소를 꺼낸다 — 줄 컴포넌트는 그리지 않는다(훅 없이 요소 트리만 본다) */
    const rows = (media: MediaFormItem[], onChange: (next: MediaFormItem[]) => void = () => {}) => {
      const tree = MediaUrlFields({
        type: 'HERO',
        media,
        errorsOf: () => [],
        onChange,
      }) as ReactElement<{ children: ReactNode }>;
      const found: ReactElement<{ children: ReactNode; onRemove?: () => void }>[] = [];
      const visit = (node: ReactNode) => {
        if (Array.isArray(node)) return node.forEach(visit);
        if (!isValidElement<{ children: ReactNode }>(node)) return;
        if (node.type === 'ul') found.push(node as (typeof found)[number]);
        else visit(node.props.children);
      };
      visit(tree);
      return Children.toArray(found[0]!.props.children) as ReactElement<{
        onRemove: () => void;
      }>[];
    };

    it('줄의 key 는 위치가 아니라 줄 아이디다', () => {
      const three = editForm(
        section('HERO', { items: [mediaItem(), mediaItem(), mediaItem()] }),
        'HERO',
      ).media;
      const keys = rows(three).map((row) => String(row.key).replace(/^\.\$/, ''));
      expect(keys).toEqual(three.map((item) => item.id));
      expect(keys).not.toContain('0');
      expect(new Set(keys).size).toBe(3);
    });

    it('앞 줄을 빼면 남은 줄은 자기 key 를 그대로 가진다(다른 줄의 상태를 물려받지 않는다)', () => {
      const [a, b] = editForm(section('HERO', { items: [mediaItem(), mediaItem()] }), 'HERO')
        .media as [MediaFormItem, MediaFormItem];
      let next: MediaFormItem[] = [];
      rows([a, b], (media) => (next = media))[0]!.props.onRemove();
      expect(next.map((item) => item.id)).toEqual([b.id]);
      const after = rows(next).map((row) => String(row.key).replace(/^\.\$/, ''));
      expect(after).toEqual([b.id]);
      expect(after).not.toContain(a.id);
    });

    it('폼을 새로 만들 때마다 줄 아이디가 새로 발급된다', () => {
      const first = editForm(section('HERO', { items: [mediaItem()] }), 'HERO').media[0]!;
      const second = editForm(section('HERO', { items: [mediaItem()] }), 'HERO').media[0]!;
      expect(first.id).not.toBe(second.id);
      expect(newVideoItem().id).not.toBe(newVideoItem().id);
    });
  });

  it('올리는 중이면 줄 넣기 · 빼기를 막는다(끝난 업로드가 줄 위치로 주소를 넣는다)', () => {
    const two = editForm(section('HERO', { items: [mediaItem(), mediaItem()] }), 'HERO').media;
    const html = renderToStaticMarkup(
      <MediaUrlFields type="HERO" media={two} errorsOf={() => []} onChange={() => {}} uploading />,
    );
    expect(disabledButton(html, '이미지 주소 추가')).toBe(true);
    expect(html).toMatch(/<button[^>]*disabled=""[^>]*aria-label="2번째 이미지 빼기"/);
  });

  it('히어로는 이미지 · 영상을 함께 받고 "영상 추가"와 영상 운영 권장을 보인다(#71 · BE #796)', () => {
    const html = render(createForm('HERO').media);
    expect(html).toContain('이미지 · 영상 (1 / 10개)');
    expect(html).toContain('>영상 추가<');
    expect(html).toContain('수 MB~수십 MB 로 줄여 올리면 메인이 빨리 열립니다');
    expect(disabledButton(html, '영상 추가')).toBe(false);
    const ten = Array.from({ length: 10 }, () => newVideoItem());
    expect(disabledButton(render(ten), '영상 추가')).toBe(true);
    const busy = renderToStaticMarkup(
      <MediaUrlFields
        type="HERO"
        media={[newVideoItem()]}
        errorsOf={() => []}
        onChange={() => {}}
        uploading
      />,
    );
    expect(disabledButton(busy, '영상 추가')).toBe(true);
  });

  it('스토리 · 디테일에는 "영상 추가"가 없고, 영상이 없으면 이미지라고만 부른다', () => {
    for (const type of ['STORY', 'DETAIL'] as const) {
      const html = renderToStaticMarkup(
        <MediaUrlFields
          type={type}
          media={editForm(section(type, { items: [mediaItem()] }), type).media}
          errorsOf={() => []}
          onChange={() => {}}
        />,
      );
      expect(html).not.toContain('영상 추가');
      expect(html).not.toContain('영상은 짧게');
      expect(html).toContain('이미지 (1 / 10개)');
    }
  });

  it('영상 줄은 영상 주소 · 올리기, 대표 사진 주소 · 올리기, 대체 텍스트(선택), 재생기 미리보기를 둔다', () => {
    const video = mediaItem({
      mediaType: { code: 'VIDEO', name: '영상', description: '' },
      pcUrl: 'https://cdn.example.test/v.mp4',
      pcPosterUrl: 'https://cdn.example.test/v.jpg',
    });
    const html = render(editForm(section('HERO', { items: [video, mediaItem()] }), 'HERO').media, {
      'media.0.posterUrl': ['대표 사진 오류'],
    });
    expect(html).toContain('1번째 영상 주소');
    expect(html).toContain('value="https://cdn.example.test/v.mp4"');
    expect(html).toContain('1번째 영상 파일 올리기');
    expect(html).toContain(`accept="${VIDEO_ACCEPT}"`);
    expect(html).toContain('MP4, 100MB 이하');
    expect(html).toContain('1번째 영상 대표 사진 주소');
    expect(html).toContain('value="https://cdn.example.test/v.jpg"');
    expect(html).toContain('1번째 영상 대표 사진 파일 올리기');
    expect(html).toContain('대표 사진 오류');
    expect(html).toContain('1번째 영상 대체 텍스트 (선택)');
    expect(html).toContain('aria-label="1번째 영상 빼기"');
    // 영상은 모바일 칸이 없다(메인이 쓰지 않는다)
    expect(html).not.toContain('1번째 영상 모바일');
    expect(html).toMatch(
      /<video[^>]*src="https:\/\/cdn\.example\.test\/v\.mp4"[^>]*poster="https:\/\/cdn\.example\.test\/v\.jpg"/,
    );
    expect(html).toMatch(/<video[^>]*preload="none"/);
    expect(html).toMatch(/<video[^>]*controls=""/);
    expect(html).toContain('aria-label="1번째 영상 미리보기"');
    expect(html).not.toContain('대표 사진만 보입니다');
  });

  it('영상이 없으면 대표 사진, 둘 다 없으면 빈 칸을 썸네일로 보인다', () => {
    const posterOnly = render([{ ...newVideoItem(), posterUrl: 'https://cdn.example.test/p.jpg' }]);
    expect(posterOnly).not.toContain('<video');
    expect(posterOnly).toContain('src="https://cdn.example.test/p.jpg"');
    expect(render([newVideoItem()])).toContain('영상 없음');
  });

  it('스토리에 있는 영상은 고칠 수 있고, 재생되지 않고 대표 사진만 보인다고 알린다', () => {
    const video = mediaItem({
      mediaType: { code: 'VIDEO', name: '영상', description: '' },
      pcUrl: 'https://cdn.example.test/v.mp4',
      pcPosterUrl: 'https://cdn.example.test/v.jpg',
    });
    const html = renderToStaticMarkup(
      <MediaUrlFields
        type="STORY"
        media={editForm(section('STORY', { items: [video] }), 'STORY').media}
        errorsOf={() => []}
        onChange={() => {}}
      />,
    );
    expect(html).toContain('이 섹션에서는 영상이 재생되지 않고 대표 사진만 보입니다');
    expect(html).toContain('이미지 · 영상 (1 / 10개)');
    expect(html).toContain('1번째 영상 파일 올리기');
    expect(html).toContain('1번째 영상 대표 사진 파일 올리기');
    expect(html).not.toContain('영상 추가');
  });

  it('히어로는 PC · 모바일 주소 칸과 썸네일을 따로 두고, 모바일이 비면 PC 사진을 쓴다고 알린다(#71)', () => {
    const renderHero = (mobileUrl: string | null) =>
      renderToStaticMarkup(
        <MediaUrlFields
          type="HERO"
          media={editForm(section('HERO', { items: [mediaItem({ mobileUrl })] }), 'HERO').media}
          errorsOf={() => []}
          onChange={() => {}}
        />,
      );
    const html = renderHero('https://cdn.example.test/displays/a-mo.jpg');
    expect(html).toContain('1번째 이미지 PC 주소');
    expect(html).toContain('1번째 이미지 모바일 주소 (선택)');
    expect(html).toContain('src="https://cdn.example.test/displays/a-mo.jpg"');
    expect(html).toContain('PC 세로 4:5 · 1600×2000px 이상, 모바일 세로 4:5 · 1080×1350px 이상');
    expect(html).toContain('메인에는 첫 번째 이미지 또는 영상 하나만 보입니다');
    expect(renderHero(null)).toContain('PC 사진을 씀');
  });

  it('디테일은 클로즈업마다 설명 칸을 두고, 넣은 순서대로 모두 보인다고 안내한다', () => {
    const html = renderToStaticMarkup(
      <MediaUrlFields
        type="DETAIL"
        media={
          editForm(section('DETAIL', { items: [mediaItem({}, '손바느질 깃')] }), 'DETAIL').media
        }
        errorsOf={(key) => (key === 'media.0.caption' ? ['설명 오류'] : [])}
        onChange={() => {}}
      />,
    );
    expect(html).toContain('1번째 이미지 설명 (선택)');
    expect(html).toContain('value="손바느질 깃"');
    expect(html).toContain('설명 오류');
    expect(html).toContain('메인에는 넣은 순서대로 모두 보입니다');
    expect(html).not.toContain('모바일 주소');
  });
});
