// @vitest-environment jsdom

import { describe, expect, it } from 'vitest';
import { descriptionEditorHtml, descriptionResourceUrl } from './description-editor';

describe('descriptionResourceUrl', () => {
  it('절대 웹 주소와 링크용 mailto 주소만 받는다', () => {
    expect(descriptionResourceUrl(' https://example.test/a b.jpg ', 'image')).toBe(
      'https://example.test/a%20b.jpg',
    );
    expect(descriptionResourceUrl('http://example.test/path', 'link')).toBe(
      'http://example.test/path',
    );
    expect(descriptionResourceUrl('mailto:help@example.test', 'link')).toBe(
      'mailto:help@example.test',
    );
    expect(descriptionResourceUrl('mailto:help@example.test', 'image')).toBeNull();
  });

  it.each([
    'javascript:alert(1)',
    'data:image/png;base64,AA',
    'blob:https://example.test/abc',
    '//example.test/x',
    '/a.jpg',
    '#details',
    'https://user:password@example.test/a',
    'https://',
  ])('정책에 없는 새 이미지와 링크 주소를 받지 않는다 (%s)', (url) => {
    expect(descriptionResourceUrl(url, 'image')).toBeNull();
    expect(descriptionResourceUrl(url, 'link')).toBeNull();
  });
});

describe('descriptionEditorHtml', () => {
  const edited = (html: string) => {
    const editor = document.createElement('div');
    editor.innerHTML = html;
    return descriptionEditorHtml(editor);
  };

  it('모두 지운 뒤 브라우저에 남는 빈 줄을 내용으로 보내지 않는다', () => {
    expect(edited('<p><br></p><div>&nbsp;</div>')).toBe('');
  });

  it('텍스트 없는 사진도 저장한다', () => {
    const html = '<img src="https://example.test/image.png" alt="">';
    expect(edited(html)).toBe(html);
  });

  it('문단과 목록, 제목, 굵게 서식을 보존한다', () => {
    const html = '<h3>관리 방법</h3><ul><li><b>찬물</b> 세탁</li></ul><p>살살<br>헹굼</p>';
    expect(edited(html)).toBe(html);
  });
});
