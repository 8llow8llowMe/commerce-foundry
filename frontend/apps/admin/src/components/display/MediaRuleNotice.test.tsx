import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import { MEDIA_RULE_NOTICE, MediaRuleNotice } from './MediaRuleNotice';

describe('MediaRuleNotice', () => {
  const html = renderToStaticMarkup(<MediaRuleNotice />);

  it('히어로 영상(MP4 · 100MB 이하)과 이미지나 영상이 하나 이상 있어야 저장된다는 규칙을 안내한다', () => {
    expect(html).toContain('히어로 · 디테일은 이미지나 영상이 하나 이상 있어야 저장됩니다.');
    expect(html).toContain('히어로에서는 MP4 영상(100MB 이하)도 올릴 수 있습니다.');
  });

  it('디테일은 새 영상을 넣을 수 없고 이미 있는 영상만 고칠 수 있다고 정확히 안내한다', () => {
    expect(html).toContain('디테일에는 새 영상을 넣을 수 없고, 이미 있는 영상만 고칠 수 있습니다.');
  });

  it('예전 문구(영상은 아직 올릴 수 없다)를 쓰지 않는다', () => {
    expect(MEDIA_RULE_NOTICE).not.toContain('아직 올릴 수 없습니다');
    expect(MEDIA_RULE_NOTICE).not.toContain('이미지가 있어야');
  });
});
