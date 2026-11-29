import { formatBytes } from '@/lib/upload/image-upload';
import { VIDEO_MAX_BYTES } from '@/lib/upload/video-upload';

/**
 * 섹션 목록 위의 미디어 안내(#71) — 저장 규칙과 올릴 수 있는 파일.
 * 히어로 · 디테일은 이미지나 영상이 하나 이상 있어야 저장된다(BE 하한 1). 새 영상은 메인이 재생하는 히어로에서만 올리고(`playsVideo`),
 * 디테일은 이미 있는 영상만 고칠 수 있다.
 */
export const MEDIA_RULE_NOTICE = `히어로 · 디테일은 이미지나 영상이 하나 이상 있어야 저장됩니다. 섹션을 고칠 때 이미지를 올릴 수 있고, 히어로에서는 MP4 영상(${formatBytes(VIDEO_MAX_BYTES)} 이하)도 올릴 수 있습니다. 디테일에는 새 영상을 넣을 수 없고, 이미 있는 영상만 고칠 수 있습니다.`;

export function MediaRuleNotice() {
  return <p className="text-xs text-muted-fg">{MEDIA_RULE_NOTICE}</p>;
}
