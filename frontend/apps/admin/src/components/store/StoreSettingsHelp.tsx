import Link from 'next/link';

const STEPS = {
  profile: [
    '쇼핑몰 이름과 사업자·고객센터 정보를 입력하고 공개 정보 저장을 누르세요. 저장과 함께 고객 화면에 반영됩니다.',
    '스토어프론트 페이지를 열어 푸터의 사업자·고객센터 정보와 브라우저 탭 제목을 확인하세요.',
  ],
  legal: [
    '문서 종류와 국문·영문을 고른 다음 제목과 본문을 작성하세요. 시작 템플릿을 썼다면 빈칸을 채우고 텍스트 미리보기에서 전체 문서를 확인하세요.',
    '초안 저장 (공개 안 됨)을 누르세요. 게시에서 최신 초안 번호와 최종 본문·공개 언어를 확인하고 검토 확인란을 체크한 뒤 게시하세요. 문서와 언어마다 별도로 게시합니다.',
    '해당 언어의 스토어프론트 푸터에서 이용약관 또는 개인정보처리방침을 열어 제목과 본문을 확인하세요. 게시본이 없는 언어에서는 문서가 아직 게시되지 않았다는 안내가 표시됩니다.',
  ],
  footer: [
    '채널·링크와 저작권 문구를 편집하세요. 미리보기 (저장 전 입력)에서 PC·모바일과 국문·영문을 바꿔 확인하세요.',
    '초안 저장 (공개 안 됨)을 누른 뒤 게시에서 최신 저장본 번호를 확인하고 게시하세요. 첫 게시 전에는 기본 푸터가 보입니다.',
    '스토어프론트의 페이지 하단을 새로 열어 해당 언어의 채널·링크와 저작권 문구를 확인하세요.',
  ],
  navigation: [
    '메뉴 구조와 항목 이름·노출을 편집하고 미리보기 (저장 전 입력)에서 PC·모바일과 국문·영문을 확인하세요.',
    '초안 저장 (공개 안 됨)을 누른 뒤 게시에서 최신 저장본 번호를 확인하고 게시하세요. 첫 게시 전에는 기본 메뉴가 보입니다.',
    '스토어프론트의 헤더를 새로 열어 PC 상단 메뉴, 모바일 바로가기와 전체 메뉴에서 게시한 항목을 확인하세요.',
    '조작을 따라 보려면 상단 도움말에서 이 화면 안내를 시작하거나 다시 보세요.',
  ],
  brand: [
    '투명한 부분과 보이는 부분이 함께 있는 1 MiB 이하 PNG를 올리세요. 로고에는 대체 텍스트를 입력하고 사이트 아이콘은 정사각형으로 준비하세요.',
    '헤더와 아이콘 미리보기를 확인한 뒤 초안 저장 (공개 안 됨)을 누르세요. 저장한 초안 게시하기에서 이미지를 확인하고 게시하세요.',
    '스토어프론트를 새로 열어 헤더의 메인 로고와 브라우저 탭 아이콘을 확인하세요. 탭에 이전 아이콘이 남아 있으면 새 창에서 확인하세요.',
  ],
} as const;

const linkClass = 'font-medium underline underline-offset-4';

export function StoreSettingsHelp({ screen }: { screen: keyof typeof STEPS }) {
  return (
    <details className="rounded-md border border-border px-4 py-3 text-sm">
      <summary className="w-fit cursor-pointer font-medium">저장과 공개 확인 도움말</summary>
      <p className="mt-3 text-muted-fg">
        편집과 공개에는 대표 관리자의 설정 관리 권한이 필요합니다.
      </p>
      <ol className="mt-2 list-decimal space-y-1 ps-5 text-muted-fg">
        {STEPS[screen].map((step) => (
          <li key={step}>{step}</li>
        ))}
      </ol>
      {screen === 'profile' && (
        <p className="mt-3 text-muted-fg">
          운영 메뉴에서{' '}
          <Link href="/admins" prefetch={false} className={linkClass}>
            관리자 계정
          </Link>
          의 계정·권한과{' '}
          <Link href="/audit-logs" prefetch={false} className={linkClass}>
            관리자 감사 로그
          </Link>
          의 변경 이력을 확인할 수 있습니다.
        </p>
      )}
    </details>
  );
}
