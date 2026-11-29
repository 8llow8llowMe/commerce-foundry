/**
 * 정제한 상품 HTML(상세 설명 · 콘텐츠 블록 본문)을 그릴 때 쓰는 요소별 스타일. 허용 목록(`@cf/sanitize`)이 내보내는 태그에 맞춘다.
 * 서버가 준 HTML 은 요소에 클래스를 둘 수 없어 부모에서 자식 선택자로 입힌다.
 */
export const PRODUCT_HTML_CLASS =
  'leading-7 [&_a]:underline [&_h2]:mt-10 [&_h2]:font-serif [&_h2]:text-xl [&_h3]:mt-8 [&_h3]:font-serif [&_h3]:text-lg [&_img]:my-6 [&_img]:h-auto [&_img]:w-full [&_li]:ml-5 [&_ol]:list-decimal [&_p]:my-4 [&_table]:my-6 [&_table]:w-full [&_td]:border-b [&_td]:border-border [&_td]:py-2 [&_th]:border-b [&_th]:border-border [&_th]:py-2 [&_th]:text-left [&_ul]:list-disc';
