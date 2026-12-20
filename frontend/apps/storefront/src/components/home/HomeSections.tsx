import type { Currency } from '@cf/api-client';
import { cx, type InstagramLink } from '@cf/ui';
import type { HomeBlock } from '@/lib/display/home-sections';
import { DetailSection } from './DetailSection';
import { HeroSection } from './HeroSection';
import { LookSection } from './LookSection';
import { ProductPickSection } from './ProductPickSection';
import { Reveal } from './Reveal';
import { StorySection } from './StorySection';

/** 메인 섹션을 데이터 순서대로 그린다. 섹션 구성 · 순서는 메인 전시 API(#63)가, API 를 못 쓰면 브랜드 설정이 정한다(loadHomeBlocks) */
export function HomeSections({
  sections,
  instagram = null,
  fetchLocale,
  currency,
}: {
  sections: HomeBlock[];
  /** 브랜드 인스타그램(content.instagram) — 첫 panel 스토리(06 Our Story) 아래에 한 번 둔다 */
  instagram?: InstagramLink | null;
  /**
   * 상품 픽(설정) · 룩 구성품을 부를 언어. 보통은 비워 두고 요청 언어(root params)를 쓴다 —
   * 서버 액션(메인 미리보기)은 root params 를 읽을 수 없어 언어를 넘기고 토큰 없이 부른다
   */
  fetchLocale?: string;
  currency?: Currency;
}) {
  const panelId = sections.find(
    (section) => section.type === 'STORY' && section.layout === 'panel',
  )?.id;
  const firstSection = sections[0];
  return (
    // 섹션 간격 — 모바일 96 · 태블릿 120 · PC 160px. 섹션 안의 어떤 간격보다 크게(#57 §3)
    <div
      className={cx(
        'flex flex-col gap-24 pb-24 md:gap-30 md:pb-30 lg:gap-40 lg:pb-40',
        firstSection && firstSection.type !== 'HERO' && 'pt-24 md:pt-30 lg:pt-40',
      )}
    >
      {sections.map((section) => {
        // 히어로는 첫 화면이라 바로 보이고, 나머지는 처음 보일 때 떠오른다(#57 §6)
        switch (section.type) {
          case 'HERO':
            return <HeroSection key={section.id} section={section} />;
          case 'PRODUCT_PICK':
            return (
              <Reveal key={section.id}>
                <ProductPickSection
                  section={section}
                  fetchLocale={fetchLocale}
                  currency={currency}
                />
              </Reveal>
            );
          case 'STORY':
            return (
              <Reveal key={section.id}>
                <StorySection
                  section={section}
                  instagram={section.id === panelId ? instagram : null}
                />
              </Reveal>
            );
          case 'LOOK':
            return (
              <Reveal key={section.id}>
                <LookSection section={section} fetchLocale={fetchLocale} currency={currency} />
              </Reveal>
            );
          case 'DETAIL':
            return (
              <Reveal key={section.id}>
                <DetailSection section={section} />
              </Reveal>
            );
          default: {
            // 새 섹션 유형을 더하면 여기서 컴파일 오류가 난다
            const unknown: never = section;
            return unknown;
          }
        }
      })}
    </div>
  );
}
