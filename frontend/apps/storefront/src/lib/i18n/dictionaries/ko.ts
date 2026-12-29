// 앱 UI 문구(국문). 브랜드 문구(메뉴 · 메인 · 푸터 링크)는 브랜드 설정 content 에 있다.
// 키를 더하면 en.ts 도 채워야 타입 검사를 통과한다.
import { globalErrorCopy } from '@/lib/i18n/global-error-copy';
import type { ClaimStatusGroup } from '@/lib/orders/claims';
import type { CancelReason, ReturnReason } from '@/lib/orders/history';

export const ko = {
  languageName: '한국어',
  catalogCurrency: {
    label: '표시 통화',
    default: '스토어 기본값',
    apply: '적용',
    browseOnly: '선택한 통화는 조회 전용입니다. 구매하려면 스토어 기본값을 선택해 주세요.',
    unavailable: '이 상품은 선택한 통화로 판매하지 않습니다.',
  },
  support: {
    quickTopics: '빠른 문의',
    delivery: '배송',
    deliveryGuide: '주문 내역에서 주문을 선택하면 등록된 배송 정보를 확인할 수 있습니다.',
    deliveryInquiry:
      '자동 배송 조회가 제공되는 경우, 메시지에 ‘배송 조회 주문번호’와 본인 주문번호 13~19자리를 차례로 입력해 주세요.',
    viewOrders: '주문 내역 보기',
    exchangeGuide: '교환·반품 안내 보기',
    exchangeGuideLoading: '교환·반품 안내를 불러오는 중입니다.',
    exchangeGuideReady: '교환·반품 안내를 불러왔습니다.',
    viewOrdersNewTab: '새 탭에서 열림',
    /** 고객센터(`/customer-care`)의 고객 안내 검색으로 가는 링크 — 고객센터를 열 수 있을 때만 보인다 */
    searchGuides: '고객 안내 찾기',
    size: { label: '사이즈', draft: '상품 사이즈를 문의하고 싶어요.' },
    exchange: { label: '교환/환불', draft: '교환이나 환불 신청 방법을 알려 주세요.' },
    order: { label: '주문', draft: '주문에 대해 문의하고 싶어요.' },
    messageReceived: '메시지가 접수되었습니다.',
    /** 응답을 기다리는 중 탭을 벗어나 전송이 끊겼을 때 — 입력창에 같은 내용이 남아 있는 동안만 보인다 */
    sendInterrupted:
      '보낸 메시지의 응답을 확인하지 못했습니다. 같은 내용을 다시 보내면 중복 없이 이어서 확인합니다.',
    statusUnavailable: '최신 상담 상태를 확인하지 못했습니다. 대화를 새로고침해 주세요.',
    statusRateLimited: '요청이 너무 많습니다. 잠시 후 대화를 새로고침해 주세요.',
    title: '고객 상담',
    close: '닫기',
    loading: '상담 정보를 불러오는 중입니다.',
    sending: '메시지를 보내고 있습니다.',
    /** 자동 상담 중 전송 — 응답이 자동 답변 판단까지 기다릴 수 있다 */
    sendingForAnswer: '메시지를 보내고 답변을 확인하고 있습니다.',
    empty: '아직 대화가 없습니다.',
    history: '상담 대화',
    customer: '나',
    agent: '상담원',
    ai: '자동 답변',
    aiWriting: '자동 답변 (작성 중)',
    other: '상대방',
    waiting: '상담원 연결을 기다리고 있습니다.',
    /** 상담원 대기 문구 뒤에 붙는 상담 시간 안내 */
    hours: {
      outside: '지금은 상담 운영 시간이 아닙니다.',
      nextOpen: '다음 상담은 {time}에 시작합니다.',
      openUntil: '상담 운영은 {time}에 끝납니다.',
      expectedResponse: '예상 응답 시간은 약 {minutes}분입니다.',
    },
    connected: '상담원이 연결되었습니다.',
    ended: '상담이 종료되었습니다.',
    startNew: '새 상담 시작',
    message: '메시지',
    send: '보내기',
    refresh: '대화 새로고침',
    reconnecting: '실시간 연결을 시도하고 있습니다.',
    realtimePolling: '실시간 연결이 지연되어 새 답변을 주기적으로 확인하고 있습니다.',
    resume: {
      paused: '이 탭으로 돌아올 때까지 상담이 일시 중지됩니다.',
      checking: '상담 정보를 확인하고 있습니다.',
      failed: '상담을 복원하지 못했습니다. 잠시 후 다시 시도해 주세요.',
      restored: '상담을 복원했습니다.',
    },
    newAgentReply: '새 상담원 답장이 도착했습니다.',
    newAiReply: '새 자동 답변이 도착했습니다.',
    realtimeUnavailable: '실시간 연결을 사용할 수 없습니다. 대화를 새로고침해 주세요.',
    requestAgent: '상담원 연결 요청',
    requestingAgent: '상담원 연결을 요청하고 있습니다.',
    cancelRequest: '연결 요청 취소',
    cancellingAgent: '상담원 연결 요청을 취소하고 있습니다.',
    checkingHandoff: '상담원 연결 요청 상태를 확인하고 있습니다.',
    resolve: '해결됐어요(상담 종료)',
    resolving: '상담을 종료하고 있습니다.',
    notResolved: '새 내용이 있어 상담을 종료하지 않았습니다.',
    checkingResolution: '상담 상태를 확인하고 있습니다.',
    retry: '다시 시도',
    signIn: '로그인',
    signInAgain: '상담을 계속하려면 다시 로그인해 주세요.',
    noAccess: '이 대화를 열 수 없습니다. 창을 닫고 상담을 다시 열어 주세요.',
    /** 비회원 상담(#223) — 로그인하지 않은 고객에게만 보인다 */
    guestSignIn:
      '로그인하면 주문·배송 조회와 상담원 연결을 이용할 수 있습니다. 지금 대화는 로그인한 뒤에 이어지지 않습니다.',
    guestSignInOrders:
      '로그인하면 주문·배송 조회를 이용할 수 있습니다. 지금 대화는 로그인한 뒤에 이어지지 않습니다.',
    guestPrivacy: '주문번호나 연락처 같은 개인정보는 적지 말아 주세요.',
    guestEnded: '상담 연결이 끝났습니다. 다시 시도하면 새 상담을 시작합니다.',
    guestUnavailable: '지금은 로그인한 뒤에 상담할 수 있습니다.',
    clearGuest: '이 기기에서 대화 지우기',
    clearGuestNotice:
      '지우면 이 기기에서 지금 대화를 다시 볼 수 없습니다. 이미 접수된 상담 기록은 삭제되지 않습니다.',
    clearGuestConfirm: '지우기',
    clearing: '이 기기에서 대화를 지우고 있습니다.',
    clearGuestFailed: '이 기기에서 대화를 지우지 못했습니다. 잠시 후 다시 지워 주세요.',
    guestCleared: '이 기기에서 대화를 지웠습니다.',
    tryAgain: '요청을 완료하지 못했습니다. 잠시 후 다시 시도해 주세요.',
    rateLimited: '요청이 너무 많습니다. 잠시 후 다시 시도해 주세요.',
  },
  header: {
    openMenu: '전체 메뉴 열기',
    closeMenu: '전체 메뉴 닫기',
    menu: '전체 메뉴',
    search: '검색',
    cart: '장바구니',
    shortcuts: '바로가기',
    primaryNav: '주 메뉴',
    switchLanguage: '언어 선택',
    /** 계정 진입점 — 로그아웃 상태 */
    login: '로그인',
    signUp: '회원가입',
    /** 계정 진입점 — 로그인 상태 */
    account: '마이페이지',
    logout: '로그아웃',
    accountNav: '계정',
    /** 다른 사이트 메뉴 링크의 스크린리더 안내 */
    newWindow: '새 창에서 열림',
  },
  auth: {
    login: {
      title: '로그인',
      email: '이메일',
      password: '비밀번호',
      submit: '로그인',
      submitting: '로그인 중…',
      noAccount: '아직 회원이 아니신가요?',
      signUp: '회원가입',
      /** 가입은 됐는데 자동 로그인을 못 했을 때 로그인 화면 위 안내 */
      signedUp: '가입이 완료되었습니다. 로그인해 주세요.',
    },
    signUp: {
      title: '회원가입',
      email: '이메일',
      verification: {
        required: '가입하려면 이메일을 인증해 주세요.',
        send: '인증 코드 보내기',
        sending: '코드 보내는 중…',
        sent: '메일을 확인하고 인증 코드를 입력해 주세요.',
        code: '이메일 인증 코드',
        verify: '코드 확인',
        checking: '코드 확인 중…',
        resend: '코드 다시 보내기',
        verified: '이메일 인증을 완료했습니다.',
        invalidCode: '코드가 올바르지 않거나 만료되었습니다. 코드를 확인하거나 다시 보내 주세요.',
        expired:
          '이메일 인증이 만료되었거나 사용할 수 없습니다. 새 코드를 받아 다시 인증해 주세요.',
        failed: '이메일 인증 요청을 처리하지 못했습니다. 잠시 후 다시 시도해 주세요.',
      },
      password: '비밀번호',
      passwordHint: '영문과 숫자를 포함해 8~64자',
      passwordConfirm: '비밀번호 확인',
      passwordMismatch: '비밀번호가 일치하지 않습니다.',
      name: '이름',
      phone: '휴대폰 번호 (선택)',
      agreements: '약관 동의',
      agreeAll: '전체 동의',
      termsOfService: '[필수] 이용약관 동의',
      privacyPolicy: '[필수] 개인정보 수집 · 이용 동의',
      marketing: '[선택] 마케팅 정보 수신 동의',
      submit: '가입하기',
      submitting: '가입 중…',
      hasAccount: '이미 회원이신가요?',
      login: '로그인',
      failed: '가입하지 못했습니다. 잠시 후 다시 시도해 주세요.',
    },
    /**
     * 서버 오류 코드별 문구 — 영문 스토어에서도 같은 뜻으로 보이게 코드로 고른다.
     * 없는 코드는 국문 스토어에서 서버 문구, 영문 스토어에서 범용 문구(칸은 fieldInvalid)다.
     */
    errors: {
      AUTH_001: '이메일 또는 비밀번호가 올바르지 않습니다.',
      AUTH_002: '이미 가입된 이메일입니다.',
      AUTH_101: '이메일을 입력해 주세요.',
      AUTH_102: '이메일이 너무 깁니다.',
      AUTH_103: '이메일 형식이 올바르지 않습니다.',
      AUTH_104: '비밀번호를 입력해 주세요.',
      AUTH_105: '비밀번호는 8자 이상 64자 이하로 입력해 주세요.',
      AUTH_106:
        '비밀번호는 영문과 숫자를 포함하고, 공백 없이 영문 · 숫자 · 특수문자로만 입력해 주세요.',
      AUTH_107: '이름을 입력해 주세요.',
      AUTH_108: '이름은 50자 이하로 입력해 주세요.',
      AUTH_109: '휴대폰 번호 형식이 올바르지 않습니다.',
      AUTH_110: '약관 동의 여부를 선택해 주세요.',
      AUTH_111: '이용약관에 동의해야 가입할 수 있습니다.',
      AUTH_112: '개인정보 수집 · 이용에 동의해야 가입할 수 있습니다.',
      AUTH_113: '마케팅 정보 수신 동의 여부를 선택해 주세요.',
      AUTH_114: '이름은 공백만으로 입력할 수 없습니다.',
    } as Record<string, string>,
    /**
     * 카카오 · 네이버 소셜 로그인(#25 · BE #5). 제공자 이름은 운영 데이터가 아니라 화면 문구다.
     * 오류는 코드로 고르고(없는 코드는 failed), state 소비 뒤 실패라 모두 처음부터 다시 시작한다.
     */
    social: {
      heading: '간편 로그인',
      signUpHeading: '간편 가입',
      providers: { kakao: '카카오로 계속하기', naver: '네이버로 계속하기' },
      starting: '이동 중…',
      /** 가입 화면의 간편 가입 버튼을 필수 동의 없이 눌렀을 때 */
      agreementsRequired: '간편 가입도 필수 약관에 동의해야 합니다.',
      callbackTitle: '간편 로그인',
      working: '확인하고 있습니다…',
      restart: '로그인 화면으로',
      /** 같은 이메일의 계정이 있을 때(AUTH_002) 주 버튼 */
      passwordLogin: '비밀번호로 로그인하고 연결하기',
      consentTitle: '약관 동의',
      /** 동의 화면 맨 앞 — 누구에게나 같은 문구. 기존 회원이 여기서 동의하면 별도 계정이 생긴다(#1880) */
      consentMemberNotice:
        '기존 회원이면 비밀번호로 먼저 로그인해 주세요. 여기서 동의하면 새 계정이 만들어집니다.',
      /** 가입 화면의 간편 가입 버튼 위 — 같은 뜻, 누구에게나 같은 문구(#1880) */
      signUpMemberNotice:
        '기존 회원이면 비밀번호로 먼저 로그인해 주세요. 연결되지 않은 간편 로그인으로 가입하면 새 계정이 만들어집니다.',
      consentMemberLogin: '비밀번호로 로그인하기',
      consentDescription: '새로 가입하려면 약관에 동의해 주세요.',
      consentCancel: '가입하지 않고 돌아가기',
      consentSubmit: '동의하고 계속하기',
      cancelled: '로그인을 취소했습니다.',
      invalid: '로그인 요청을 확인하지 못했습니다. 처음부터 다시 시도해 주세요.',
      storageUnavailable:
        '브라우저 저장소를 쓸 수 없어 간편 로그인을 시작하지 못했습니다. 브라우저 설정을 확인해 주세요.',
      startFailed: '간편 로그인을 시작하지 못했습니다. 잠시 후 다시 시도해 주세요.',
      failed: '간편 로그인을 하지 못했습니다. 처음부터 다시 시도해 주세요.',
      errors: {
        AUTH_001: '이 계정으로는 로그인할 수 없습니다.',
        AUTH_002:
          '같은 이메일로 가입된 계정이 있습니다. 비밀번호로 로그인한 뒤 마이페이지에서 간편 로그인을 다시 연결해 주세요. 처음에 다른 간편 로그인으로 가입했다면 그 방법으로 로그인해 주세요.',
        AUTH_050: '지원하지 않는 간편 로그인입니다.',
        AUTH_051: '지금은 간편 로그인을 쓸 수 없습니다. 이메일로 로그인해 주세요.',
        AUTH_052: '로그인 요청이 만료되었습니다. 처음부터 다시 시도해 주세요.',
        AUTH_053: '로그인 정보를 확인하지 못했습니다. 처음부터 다시 시도해 주세요.',
        AUTH_054: '로그인 서비스에 연결하지 못했습니다. 잠시 후 다시 시도해 주세요.',
        AUTH_055:
          '가입하려면 이메일 제공에 동의해야 합니다. 다시 시작해 이메일 제공 항목에 동의해 주세요.',
        AUTH_057: '다른 요청과 겹쳤습니다. 처음부터 다시 시도해 주세요.',
        AUTH_150: '로그인 정보를 확인하지 못했습니다. 처음부터 다시 시도해 주세요.',
        AUTH_151: '로그인 요청을 확인하지 못했습니다. 처음부터 다시 시도해 주세요.',
        AUTH_152: '로그인 요청을 확인하지 못했습니다. 처음부터 다시 시도해 주세요.',
      } as Record<string, string>,
    },
    /**
     * 일반 계정의 카카오 · 네이버 연결(#356 · BE #355). 비밀번호 재인증 → 제공자 인가 → 연결.
     * state 소비 뒤 실패라 모두 비밀번호 확인부터 다시 시작한다. 이메일이 같아도 자동으로 연결하지 않는다.
     */
    socialLink: {
      title: '간편 로그인 연결',
      description:
        '카카오 · 네이버 계정을 연결하면 그 계정으로도 이 계정에 로그인할 수 있습니다. 이메일이 같아도 자동으로 연결하지 않습니다.',
      /** 간편 로그인 전용 계정(passwordEnabled: false) — 버튼 대신 보인다 */
      socialOnly:
        '간편 로그인으로 가입한 계정입니다. 가입할 때 쓴 간편 로그인으로만 로그인할 수 있어 여기서 연결하거나 해제할 수 없습니다.',
      socialOnlyLinked: '가입에 사용함',
      providers: { kakao: '카카오', naver: '네이버' },
      linked: '연결됨',
      notLinked: '연결 안 됨',
      link: '연결하기',
      /** {provider}: 제공자 이름 — 스크린리더용 버튼 이름 · 비밀번호 확인 제목 */
      linkItem: '{provider} 연결하기',
      passwordTitle: '{provider} 연결 — 비밀번호 확인',
      passwordNote:
        '본인 확인을 위해 현재 비밀번호를 입력해 주세요. 확인되면 {provider} 로그인 화면으로 이동합니다.',
      password: '현재 비밀번호',
      submit: '확인하고 연결',
      starting: '이동 중…',
      cancel: '취소',
      /** {provider}: 제공자 이름 */
      done: '{provider} 계정을 연결했습니다. 이제 {provider} 로그인으로도 이 계정을 이용할 수 있습니다.',
      back: '간편 로그인 연결로 돌아가기',
      cancelled: '연결을 취소했습니다.',
      invalid: '연결 요청을 확인하지 못했습니다. 비밀번호 확인부터 다시 시작해 주세요.',
      storageUnavailable:
        '브라우저 저장소를 쓸 수 없어 연결을 시작하지 못했습니다. 브라우저 설정을 확인해 주세요.',
      startFailed: '연결을 시작하지 못했습니다. 잠시 후 다시 시도해 주세요.',
      failed: '연결하지 못했습니다. 비밀번호 확인부터 다시 시작해 주세요.',
      errors: {
        AUTH_003: '회원 정보를 찾을 수 없습니다. 다시 로그인해 주세요.',
        AUTH_004: '다른 요청과 겹쳤습니다. 비밀번호 확인부터 다시 시작해 주세요.',
        AUTH_013: '지금은 계정을 연결할 수 없습니다. 잠시 후 다시 시도해 주세요.',
        AUTH_050: '지원하지 않는 간편 로그인입니다.',
        AUTH_051: '지금은 이 간편 로그인을 연결할 수 없습니다.',
        AUTH_052:
          '연결 요청이 만료되었거나 이미 사용되었습니다. 비밀번호 확인부터 다시 시작해 주세요.',
        AUTH_053: '간편 로그인 인증을 확인하지 못했습니다. 비밀번호 확인부터 다시 시작해 주세요.',
        AUTH_054: '간편 로그인 서비스에 연결하지 못했습니다. 잠시 후 다시 시도해 주세요.',
        AUTH_057:
          '이 간편 로그인 계정은 다른 회원에 연결되어 있거나, 이 계정에 이미 다른 계정이 연결되어 있어 연결할 수 없습니다.',
        AUTH_058: '현재 비밀번호를 확인할 수 없습니다. 다시 입력해 주세요.',
        AUTH_060: '지금은 계정 연결을 시작할 수 없습니다. 잠시 후 다시 시도해 주세요.',
        AUTH_104: '현재 비밀번호를 입력해 주세요.',
        AUTH_150: '연결 요청을 확인하지 못했습니다. 비밀번호 확인부터 다시 시작해 주세요.',
        AUTH_151: '연결 요청을 확인하지 못했습니다. 비밀번호 확인부터 다시 시작해 주세요.',
        AUTH_152: '연결 요청을 확인하지 못했습니다. 비밀번호 확인부터 다시 시작해 주세요.',
        AUTH_070: '간편 로그인으로 가입한 계정이라 연결할 수 없습니다.',
      } as Record<string, string>,
      /** 연결 해제(#1896). 문구는 연결과 따로 둔다. {provider}: 제공자 이름 */
      unlink: {
        open: '연결 해제',
        openItem: '{provider} 연결 해제',
        title: '{provider} 연결 해제 — 비밀번호 확인',
        /** 해제 버튼을 누르기 전에 보인다 */
        warnings: [
          '해제하면 이 기기를 포함한 모든 기기에서 로그아웃됩니다. 다른 기기는 조금 늦게 로그아웃될 수 있습니다.',
          '{provider}의 "연결된 서비스" 목록에서는 지워지지 않습니다. 필요하면 {provider}에서 직접 연결을 끊어 주세요.',
          '해제한 뒤 바로 {provider}로 로그인하면 별도 계정이 만들어져 이 계정에 다시 연결하지 못할 수 있습니다. 다시 쓰려면 비밀번호로 먼저 로그인한 뒤 연결해 주세요.',
        ],
        submit: '확인하고 해제',
        submitting: '해제 중…',
        revoked: '{provider} 연결을 해제했습니다. 로그인 화면으로 이동합니다.',
        notLinked: '{provider} 연결은 이미 해제되어 있습니다. 로그인은 그대로 유지됩니다.',
        /** 해제됐지만 이 기기의 로그아웃이 실패했을 때 */
        logoutFailedTitle: '로그아웃을 마치지 못했습니다',
        logoutFailed:
          '{provider} 연결은 해제했지만 이 기기의 로그아웃을 마치지 못했습니다. 다시 시도해 주세요.',
        logoutRetry: '다시 로그아웃',
        unknownTitle: '해제 결과를 확인하지 못했습니다',
        unknown:
          '연결이 해제됐는지 아직 알 수 없고, 로그인이 끊겼을 수 있습니다. 이메일과 비밀번호로 다시 로그인해 연결 상태를 확인해 주세요.',
        checkAgain: '다시 로그인하고 확인하기',
        /** 로그인 화면(`?unlinked=`) */
        loginNotice:
          '{provider} 연결을 해제했고 모든 기기에서 로그아웃됩니다. 다른 기기는 조금 늦을 수 있습니다.',
        failed: '연결을 해제하지 못했습니다. 잠시 후 다시 시도해 주세요.',
        errors: {
          AUTH_003: '회원 정보를 찾을 수 없습니다. 다시 로그인해 주세요.',
          AUTH_004: '다른 요청과 겹쳐 해제하지 못했습니다. 비밀번호를 다시 입력해 주세요.',
          AUTH_050: '지원하지 않는 간편 로그인입니다.',
          AUTH_058: '현재 비밀번호를 확인할 수 없습니다. 다시 입력해 주세요.',
          AUTH_060:
            '지금은 연결을 해제할 수 없습니다. 연결은 그대로입니다. 잠시 후 다시 시도해 주세요.',
          AUTH_070: '간편 로그인으로 가입한 계정이라 연결을 해제할 수 없습니다.',
          AUTH_104: '현재 비밀번호를 입력해 주세요.',
        } as Record<string, string>,
      },
    },
    /**
     * 고객 비밀번호 재설정(#1880 · BE #1879). 가입 여부 · 계정 종류를 드러내지 않도록 모두에게 같은 문구만 쓴다.
     * 링크 오류(AUTH_066 · 069 · 166)는 원인을 나누지 않고 spent 한 문구다.
     */
    passwordReset: {
      /** 로그인 화면의 진입 링크 */
      forgot: '비밀번호를 잊으셨나요?',
      /** 이관 회원 안내(MIGRATED_MEMBER_NOTICE_ENABLED) — 모든 방문자에게 같은 문구 */
      migratedNotice:
        '이전 쇼핑몰에서 가입한 회원은 새 쇼핑몰로 옮기면서 비밀번호를 다시 정해야 합니다.',
      migratedLink: '비밀번호 다시 정하기',
      requestTitle: '비밀번호 재설정',
      requestDescription:
        '가입한 이메일을 입력하면 새 비밀번호를 정할 수 있는 링크를 메일로 보내 드립니다.',
      socialNotice: '카카오 · 네이버로 가입했다면 간편 로그인을 이용해 주세요.',
      requestSubmit: '재설정 메일 받기',
      requestSubmitting: '요청 중…',
      requestFailed: '재설정 메일을 요청하지 못했습니다. 잠시 후 다시 시도해 주세요.',
      sentTitle: '메일을 확인해 주세요',
      sent: '가입된 이메일이면 재설정 메일을 보냈습니다. 메일에 있는 링크를 열어 새 비밀번호를 정해 주세요.',
      sentRetry: '메일이 오지 않으면 스팸 메일함을 확인하고, 잠시 뒤 다시 요청해 주세요.',
      requestAgain: '다시 요청하기',
      backToLogin: '로그인 화면으로',
      title: '새 비밀번호 정하기',
      reading: '링크를 확인하는 중…',
      password: '새 비밀번호',
      passwordConfirm: '새 비밀번호 확인',
      /** 바꾸기 버튼 바로 위 — 연결 여부와 상관없이 모두에게 보인다 */
      socialUnlinkNotice:
        '비밀번호를 바꾸면 연결된 카카오 · 네이버 로그인이 모두 해제됩니다. 로그인한 뒤 다시 연결할 수 있습니다.',
      submit: '비밀번호 바꾸기',
      submitting: '바꾸는 중…',
      failed: '비밀번호를 바꾸지 못했습니다. 잠시 후 다시 시도해 주세요.',
      /** AUTH_013 — 바뀌지 않았고 링크는 소진됐을 수 있다 */
      storeUnavailable:
        '일시적인 문제로 비밀번호를 바꾸지 못했습니다. 잠시 후 다시 시도해 주세요. 계속 안 되면 새 링크를 요청해 주세요.',
      missingTitle: '링크를 확인할 수 없습니다',
      missing:
        '화면을 새로 고쳤거나 주소가 잘렸을 수 있습니다. 메일의 링크를 다시 열거나 새 링크를 요청해 주세요.',
      spentTitle: '이 링크는 쓸 수 없습니다',
      spent: '링크가 만료됐거나 이미 사용됐습니다. 새 링크를 요청해 주세요.',
      unknownTitle: '결과를 확인하지 못했습니다',
      unknown:
        '비밀번호가 바뀌었을 수 있습니다. 새 비밀번호로 로그인해 보고, 안 되면 새 링크를 요청해 주세요.',
      /** 해제됐는지도 모른다 — 확정해 말하지 않는다 */
      unknownSocial: '간편 로그인 연결도 해제됐을 수 있으니 비밀번호로 먼저 로그인해 주세요.',
      disabledTitle: '지금은 비밀번호를 재설정할 수 없습니다',
      disabledCare: '비밀번호 재설정이 필요하면 고객센터로 문의해 주세요.',
      disabled: '잠시 후 다시 이용해 주세요.',
      customerCare: '고객센터로 가기',
      requestNew: '재설정 메일 다시 요청하기',
      doneTitle: '비밀번호를 바꿨습니다',
      done: '새 비밀번호로 로그인해 주세요.',
      login: '새 비밀번호로 로그인',
      /** 소셜 연결이 실제로 해제됐을 때(socialAccountsUnlinked)의 순서 안내 */
      relinkIntro:
        '간편 로그인 연결이 해제됐습니다. 새 비밀번호로 먼저 로그인한 뒤 카카오 · 네이버를 다시 연결해 주세요.',
      relinkSteps: [
        '새 비밀번호로 먼저 로그인합니다.',
        '마이페이지의 간편 로그인 연결에서 카카오 · 네이버를 다시 연결합니다.',
      ],
      relinkWarning:
        '카카오 · 네이버 로그인을 먼저 누르면 별도 계정이 만들어져 이 계정에 다시 연결하지 못할 수 있습니다.',
      /** 이 언어로 보는 버튼 — 다른 언어 화면에 그 언어로 쓴다 */
      viewInThisLanguage: '한국어로 보기',
      /** 로그인 화면(`next` 가 간편 로그인 연결 화면일 때) */
      loginBeforeLink: '간편 로그인을 연결하려면 먼저 이메일과 비밀번호로 로그인해 주세요.',
    },
    /** 연결 실패 · 일시 장애 */
    failed: '로그인하지 못했습니다. 잠시 후 다시 시도해 주세요.',
    /** 사전에 없는 칸 오류 코드의 범용 문구 — 영문 스토어만 쓴다(국문은 서버 문구) */
    fieldInvalid: '입력한 내용을 확인해 주세요.',
    /**
     * 429 요청 제한 — 이유(코드별, 없는 코드는 other) 뒤에 남은 시간(Retry-After)을 붙인다.
     * 남은 시간을 모르면 retryLater. 계정 유무와 상관없이 같은 문구다(BE 도 같은 응답).
     */
    rateLimit: {
      reasons: {
        AUTH_040: '로그인 시도가 너무 많습니다.',
        AUTH_041: '가입 시도가 너무 많습니다.',
        AUTH_059: '비밀번호 확인 시도가 너무 많습니다.',
        AUTH_067: '비밀번호 재설정 요청이 너무 많습니다.',
      } as Record<string, string>,
      other: '요청이 너무 많습니다.',
      retryIn: '{wait} 뒤에 다시 시도해 주세요.',
      retryLater: '잠시 후 다시 시도해 주세요.',
      minutes: '{n}분',
      seconds: '{n}초',
    },
  },
  pageDocument: { imageUnavailable: '이미지를 불러오지 못했습니다.' },
  customerCare: {
    guideHeading: '고객 안내',
    guideSearch: '고객 안내 검색',
    guideMatches: '{count}개 안내를 찾았습니다.',
    guideNoMatches: '검색어와 일치하는 고객 안내가 없습니다.',
    guideEmpty: '이 언어로 게시된 고객 안내가 아직 없습니다.',
    guideUnavailable: '고객 안내를 불러오지 못했습니다.',
    viewContact: '연락처 보기',
    openSupport: '상담으로 문의하기',
    signInForSupport: '로그인하고 상담하기',
    askAboutGuide: '{guide} 문의하기',
    signInToAskAboutGuide: '로그인하고 {guide} 문의하기',
    title: '고객센터',
    email: '이메일',
    phone: '전화',
    shippingHeading: '국내 배송비',
    deliveryPeriodHeading: '배송 기간',
    exchangeReturnHeading: '교환 및 반품',
    shippingBaseFee: '기본 배송비 {fee}',
    shippingFreeOver: '할인 후 상품 합계가 {amount} 이상이면 기본 배송비가 면제됩니다.',
    shippingDestinations: '배송 가능 국가: {countries}',
    shippingRemote:
      '일부 지역에는 추가 배송비가 적용됩니다({areas}). 기본 배송비가 면제되어도 추가 배송비는 붙습니다.',
    shippingCheckout: '실제 배송비는 주문서에서 배송지를 입력하면 확인할 수 있습니다.',
    /** 고객 FAQ 목록(#223). 카테고리 이름은 BE 코드로 찾는다 — 응답의 metadata name 은 국문 전용이다 */
    faqHeading: '자주 묻는 질문',
    faqSearch: '자주 묻는 질문 검색',
    faqSearchSubmit: '질문 검색',
    faqSearchClear: '질문 검색어 지우기',
    faqCategoryNav: 'FAQ 카테고리',
    faqAllCategories: '전체',
    faqCategories: {
      SHIPPING: '배송',
      SHIPPING_FEE: '배송비',
      INTERNATIONAL_SHIPPING: '해외 배송',
      EXCHANGE_REFUND: '교환 및 환불',
      SIZE: '사이즈',
      MATERIAL: '소재',
      PRODUCTION_TIME: '제작 기간',
      CUSTOMIZATION: '맞춤 제작',
      OTHER: '기타',
    },
    faqEmpty: '이 언어로 게시된 자주 묻는 질문이 아직 없습니다.',
    faqCategoryEmpty: '{category} 카테고리에 게시된 질문이 없습니다.',
    faqSearchEmpty: '‘{keyword}’에 맞는 질문이 없습니다.',
    faqCategorySearchEmpty: '{category} 카테고리에 ‘{keyword}’에 맞는 질문이 없습니다.',
    faqSearchTooManyWords: '검색어가 너무 깁니다. 낱말 10개 이내로 줄여 다시 검색해 주세요.',
    faqPageEmpty: '이 페이지에는 질문이 없습니다.',
    faqFirstPage: '첫 페이지로',
    faqUnavailable: '자주 묻는 질문을 불러오지 못했습니다. 잠시 후 다시 확인해 주세요.',
    faqPagination: 'FAQ 페이지',
    faqPrevious: '이전',
    faqNext: '다음',
    faqPageStatus: '{page} / {total} 페이지',
  },
  footer: {
    customerLinks: '고객 안내',
    business: '사업자 정보',
    businessName: '상호',
    representative: '대표',
    /** 국가 규칙(`lib/business-info.ts`)이 없는 나라의 사업자 식별 번호 이름 */
    registrationNumber: '사업자 번호',
    /** 국가별 사업자 식별 번호 이름. 키는 ISO 국가 코드 */
    registrationLabels: { KR: '사업자등록번호' },
    mailOrderNumber: '통신판매업 신고번호',
    address: '주소',
    contact: '고객센터',
    email: '이메일',
    hours: '운영 시간',
    verify: '사업자 정보 확인',
    /** 공개 정보 API 장애 — 지난 값을 대신 보이지 않는다 */
    businessUnavailable: '사업자 정보를 잠시 불러오지 못했습니다. 잠시 후 다시 확인해 주세요.',
    /** 채널(Instagram · 카카오톡 채널 등) 링크 묶음 이름(#600) */
    channels: '채널',
    /** 외부 링크 뒤에 붙는 스크린리더 안내 */
    newWindow: '새 창에서 열림',
    /** 방문 분석 동의를 다시 고르는 버튼(#227) */
    analyticsSettings: '방문 분석 설정',
  },
  /**
   * 방문 분석 동의 배너(#227). 무엇을 모으는지 한 문장으로. 저장 기준으로 사실만 쓴다 — BE 는 일간 조회·체류 집계와 중복 확인용 이벤트 id 를 저장하고
   * IP · User-Agent · 회원 id 는 거르는 데만 쓰고 저장하지 않는다(backend/docs/visit-analytics.md). 처리 방식이 바뀌면 이 문구도 바꾼다
   */
  analytics: {
    /** 배너 영역 이름(스크린리더) */
    region: '방문 분석 설정',
    description:
      '허용하시면 스토어 이용을 파악하기 위해 페이지 종류, 본 상품, 체류 시간을 기록합니다. 방문 분석에는 원본 주소나 개인 식별 정보를 저장하지 않습니다.',
    privacy: '개인정보처리방침',
    attribution:
      '선택 사항: 첫 페이지 조회에 승인된 외부 출처 호스트명과 캠페인 값을 함께 기록하는 것을 허용합니다.',
    allow: '허용',
    deny: '허용 안 함',
    /** 다시 열었을 때 지금 고른 값. {choice}: allow · deny 문구 */
    current: '지금 설정: {choice}',
    /** "허용" 을 쿠키에 쓰지 못했을 때(브라우저가 쿠키를 막음) — 저장되지 않아 보내지 않는다 */
    saveFailed:
      '브라우저 설정 때문에 선택을 저장하지 못했습니다. 쿠키를 허용한 뒤 다시 골라 주세요.',
  },
  search: {
    title: '상품 검색',
    keyword: '상품명',
    submit: '검색',
    results: '검색 결과',
    empty: '검색 결과가 없습니다.',
    keywordTooLong: '검색어는 100자 이하로 입력해 주세요.',
    loadFailed: '검색 결과를 불러오지 못했습니다.',
  },
  shop: {
    categories: '카테고리',
    all: '전체',
    /** {name}: 최상위 카테고리 이름 */
    allOf: '{name} 전체',
    sort: '정렬',
    sortTypes: { NEWEST: '신상품순', PRICE_ASC: '낮은 가격순', PRICE_DESC: '높은 가격순' },
    /** 모바일 하단 고정 버튼 · 바텀시트 제목 */
    sortAndFilter: '정렬 · 필터',
    closeSheet: '닫기',
    loadFailed: '상품을 불러오지 못했습니다. 잠시 후 다시 시도해 주세요.',
    reload: '다시 불러오기',
    loadMoreFailed: '상품을 더 불러오지 못했습니다.',
    empty: '아직 등록된 상품이 없습니다.',
    loading: '상품을 불러오는 중입니다.',
    retry: '다시 시도',
    more: '더 보기',
  },
  price: {
    /** 스크린리더용 — 숫자 앞뒤에 붙는다 */
    discountRate: '할인율',
    from: '부터',
    listPrice: '정가',
  },
  product: {
    imagePending: '이미지 준비 중',
    loadFailed: '상품 정보를 불러오지 못했습니다. 잠시 후 다시 시도해 주세요.',
    reload: '다시 불러오기',
    breadcrumb: '카테고리 경로',
    /** 상세 아래 공통 안내 아코디언 */
    info: {
      sizeGuide: '사이즈 가이드',
      shipping: '배송 · 교환',
      measures: '재는 방법',
      unit: '치수 단위',
    },
    /** 상품 사이즈표(#218) — 표 첫 칸 머리 · 단위 안내 */
    sizeChart: { size: '사이즈', unit: '단위 {unit}', units: { CM: 'cm', INCH: 'inch' } },
    gallery: {
      images: '{name} 이미지 {count}장',
      zoom: '{alt} 크게 보기',
      zoomTitle: '{name} 이미지',
      closeZoom: '크게 보기 닫기',
      prev: '이전 이미지',
      next: '다음 이미지',
      /** 착용 영상 — 포스터를 누르면 재생한다. {alt}: 대체 텍스트 */
      play: '{alt} 영상 재생',
      video: '{alt} 영상',
    },
    /** 프리오더(예약 판매). 목록 카드는 가격 줄 뒤 글자, 상세 · 장바구니는 발송 예정 안내 */
    preorder: {
      label: '프리오더',
      /** {date}: 로케일 날짜(예: 11월 20일) */
      shipsFrom: '프리오더 · {date}부터 순차 발송',
      shipDateTbd: '프리오더 · 발송일 추후 안내',
    },
    purchase: {
      selectOptions: '옵션을 선택해 주세요.',
      optionStatus: '선택한 옵션은 {status} 입니다.',
      ready: '선택한 옵션을 담을 수 있습니다.',
      fillRequired: '맞춤 제작 필수 항목을 입력해 주세요.',
      adding: '담는 중…',
      surcharge: '옵션 추가금 +{amount}',
      quantity: '수량',
      decrease: '수량 줄이기',
      increase: '수량 늘리기',
      maxPerOrder: '한 번에 최대 {count}개까지 주문할 수 있습니다.',
      addToCart: '장바구니 담기',
      buy: '구매하기',
      /** 모바일 구매 바텀시트 닫기 */
      closeSheet: '옵션 선택 닫기',
      /** 모바일 하단 바의 옵션 요약 버튼(화면 낭독용 덧붙임) */
      chooseOptions: '옵션 선택',
      /** 그 통화로 팔지 않는 SKU 가 있을 때 옵션 아래 안내(#20 C3) */
      someOptionsNotSold: '일부 옵션은 선택한 통화로 판매하지 않습니다.',
      /** 고른 옵션의 SKU 를 그 통화로 팔지 않을 때 담기 버튼 아래 안내(#20 C3) */
      optionNotSold: '선택한 옵션은 이 통화로 판매하지 않습니다.',
    },
    option: {
      soldOut: '품절',
      unavailable: '선택 불가',
      /** 명시 통화 조회에서 그 통화로 팔지 않는 옵션(#20 C3) — 품절 · 선택 불가와 다른 문구 */
      notSold: '이 통화로 판매하지 않음',
    },
    restock: {
      title: '재입고 알림',
      defaultOption: '기본 옵션',
      unlistedOption: '판매 목록에서 내려간 옵션 ({skuId})',
      signIn: '로그인하고 재입고 알림 신청',
      signInAgain: '다시 로그인하고 신청 상태 확인',
      loading: '신청 상태를 불러오는 중…',
      denied: '고객 계정에서 재입고 알림을 신청할 수 있습니다.',
      readFailed: '재입고 알림 신청을 불러오지 못했습니다.',
      retry: '신청 상태 다시 불러오기',
      subscribe: '알림 신청',
      cancel: '알림 해제',
      saving: '처리 중…',
      subscribed: '재입고 알림을 신청했습니다.',
      cancelled: '재입고 알림을 해제했습니다.',
      subscribeFailed: '알림을 신청하지 못했습니다. 다시 시도해 주세요.',
      cancelFailed: '알림을 해제하지 못했습니다. 다시 시도해 주세요.',
      unavailable: '이 옵션은 현재 알림을 신청할 수 없습니다.',
      limit: '재입고 알림 신청 한도에 도달했습니다.',
    },
    customOrder: {
      title: '맞춤 제작',
      leadTime: '제작 기간 약 {days}일',
      required: '필수',
      optional: '선택',
    },
    /** 상세 콘텐츠 블록(#60) — 블록 제목 · 유형 이름은 운영 데이터라 서버 값을 쓰고, 착용 정보 줄 라벨만 둔다 */
    contentBlocks: {
      modelHeight: '모델 키',
      /** {height}: cm 단위 정수 */
      heightValue: '{height}cm',
      wornSize: '착용 사이즈',
    },
  },
  home: {
    /** 05 Craft 확대에서 전신으로 돌아가기 */
    craftOverview: '전신 보기',
    /** 메인 전시 링크에 문구가 없을 때(히어로 · 스토리) */
    more: '더 보기',
    /** 메인 전시 상품 픽 링크에 문구가 없을 때 */
    viewAll: 'VIEW ALL',
    /** 메인 전시 히어로의 쇼핑 버튼(/shop) */
    shop: 'SHOP',
    /** 어드민 메인 전시 미리보기(#71, /preview/main) — 운영자만 보는 화면 */
    preview: {
      waiting: '어드민 메인 전시 화면에서 미리보기를 열면 편집 중인 메인이 여기에 보입니다.',
      failed: '미리보기를 그리지 못했습니다. 잠시 후 다시 시도해 주세요.',
    },
  },
  cart: {
    title: '장바구니',
    added: '장바구니에 담았습니다.',
    view: '장바구니 보기',
    /** 여러 상품을 차례로 담다 일부만 담겼을 때. {count}: 담긴 상품 수 */
    partlyAdded: '{count}개 상품은 담았습니다.',
    failed: '장바구니에 담지 못했습니다. 잠시 후 다시 시도해 주세요.',
    lineLimit: '장바구니에는 최대 50개 상품까지 담을 수 있습니다.',
    storageUnavailable: '이 브라우저에서는 장바구니를 저장할 수 없습니다. 로그인 후 담아 주세요.',
    /** 서버 오류 코드별 문구 — 없는 코드는 failed */
    errors: {
      CART_001: '장바구니에 없는 상품입니다. 화면을 새로 고쳐 주세요.',
      CART_002: '판매하지 않는 상품 옵션입니다.',
      CART_003: '지금은 구매할 수 없는 상품입니다.',
      CART_004: '맞춤 제작 입력을 담을 수 없는 상품입니다.',
      CART_005: '한 상품에 담을 수 있는 최대 수량을 넘었습니다.',
      CART_006: '장바구니에는 최대 50개 상품까지 담을 수 있습니다.',
      CART_007: '장바구니가 동시에 변경되었습니다. 다시 시도해 주세요.',
      CART_008: '상품 정보를 잠시 불러올 수 없습니다. 잠시 후 다시 시도해 주세요.',
      CART_115:
        '맞춤 제작 입력에 쓸 수 없는 문자(탭 · 줄바꿈 등)가 있습니다. 입력을 다시 확인해 주세요.',
      GATEWAY_006: '요청이 너무 많습니다. 잠시 후 다시 시도해 주세요.',
    } as Record<string, string>,
    empty: '장바구니가 비어 있습니다.',
    continueShopping: '쇼핑 계속하기',
    loading: '장바구니를 불러오는 중입니다.',
    loadFailed: '장바구니를 불러오지 못했습니다. 잠시 후 다시 시도해 주세요.',
    reload: '다시 불러오기',
    remove: '삭제',
    /** {name}: 상품명 — 스크린리더용 버튼 이름 */
    removeItem: '{name} 삭제',
    quantity: '수량',
    decrease: '수량 줄이기',
    increase: '수량 늘리기',
    /** 비회원 줄은 줄 금액을 계산하지 않고 단가만 보인다 */
    each: '개당 {amount}',
    total: '상품 합계',
    /** 배송비는 주문서에서 정해진다 */
    totalNote: '배송비는 주문서에서 계산됩니다.',
    /** {count}: 상한 */
    exceeded: '최대 {count}개까지 주문할 수 있어 합계에서 빠졌습니다.',
    excluded: '합계에서 빠집니다.',
    unavailableStatus: { SOLD_OUT: '품절', STOP_SELLING: '판매 중지' },
    checkout: '주문하기',
    guestSubtotal: '예상 상품 합계 (배송비 제외)',
    guestSubtotalNote:
      '상품 상세의 판매가와 현재 장바구니 수량으로 계산했습니다. 최신 가격은 주문서에서 확인할 수 있습니다.',
    guestNotice: '로그인하면 담은 상품을 회원 장바구니로 옮겨 주문할 수 있습니다.',
    login: '로그인하고 주문하기',
    productUnavailable: '판매하지 않는 상품입니다.',
    /** 로그인 직후 병합에서 건너뛴 상품. {count}: 건너뛴 수 */
    mergeSkipped: '담을 수 없는 상품 {count}개는 회원 장바구니로 옮기지 못했습니다.',
    /** 병합 응답을 받지 못했다(502 · 504) — 두 번 더하지 않으려고 다시 보내지 않는다 */
    mergeUnknown:
      '담아 둔 상품을 회원 장바구니로 옮겼는지 확인하지 못했습니다. 장바구니를 확인해 주세요.',
    /** 회원 장바구니 조회가 401 — 세션이 끝났다 */
    signInRequired: '로그인이 만료되었습니다. 다시 로그인해 주세요.',
    dismiss: '닫기',
  },
  /** 주문서(#26) — 금액은 서버 견적 값이다 */
  checkout: {
    title: '주문서',
    loading: '주문서를 불러오는 중입니다.',
    loadFailed: '주문서를 불러오지 못했습니다. 잠시 후 다시 시도해 주세요.',
    reload: '다시 불러오기',
    /** 장바구니 · 배송지 · 견적 API 가 401 — 세션이 끝났다 */
    signInRequired: '로그인이 만료되었습니다. 다시 로그인해 주세요.',
    login: '로그인',
    destination: '배송지',
    /** 배송지 고르기 라디오 묶음 이름 */
    chooseAddress: '배송지 선택',
    noSavedAddress: '저장한 배송지가 없습니다. 이 주문의 배송지를 입력해 주세요.',
    newAddress: '새 배송지 입력',
    newAddressTitle: '새 배송지',
    /** 새로 입력한 배송지는 이 주문에만 쓴다 */
    newAddressNote: '이 주문에만 쓰고 배송지 목록에는 저장하지 않습니다.',
    useAddress: '이 배송지 사용',
    editNewAddress: '수정',
    manageAddresses: '배송지 관리',
    items: '주문 상품',
    /** {count}: 수량 */
    quantity: '수량 {count}',
    /** {count}: 주문서에서 뺀 장바구니 줄 수 */
    excluded:
      '구매할 수 없거나 한 번에 주문할 수 있는 수량을 넘은 상품 {count}개는 주문서에서 빠졌습니다.',
    backToCart: '장바구니로 돌아가기',
    noLines: '주문할 수 있는 상품이 없습니다.',
    amounts: '결제 금액',
    itemsAmount: '상품 합계',
    shippingFee: '배송비',
    totalAmount: '총 결제 금액',
    freeShipping: '무료배송',
    baseFee: '기본 배송비 {amount}',
    /** {amount}: 무료배송 기준 */
    freeShippingThreshold: '{amount} 이상 무료배송',
    /** {name}: 도서산간 구간 이름, {amount}: 추가금 */
    remoteArea: '도서산간 추가 {amount} ({name})',
    remoteAreaUnnamed: '도서산간 추가 {amount}',
    /** {zone}: 해외 국가 그룹 이름, {amount}: 무게 요금 */
    weightFee: '무게 요금 {amount} ({zone})',
    weightFeeUnnamed: '무게 요금 {amount}',
    selectDestination: '배송지를 고르면 배송비와 결제 금액을 계산합니다.',
    calculating: '금액을 계산하는 중입니다.',
    recalculate: '다시 계산',
    quoteFailed: '금액을 계산하지 못했습니다. 잠시 후 다시 시도해 주세요.',
    cartInvalid: '장바구니 상품 정보를 확인할 수 없습니다. 장바구니를 확인해 주세요.',
    destinationInvalid: '이 배송지로는 금액을 계산할 수 없습니다. 배송지를 확인해 주세요.',
    /** 배송지 실패일 때 금액 칸 — 배송지를 바꾸거나 고치면 다시 계산한다 */
    destinationRetry: '배송지를 바꾸거나 고치면 다시 계산합니다.',
    /** 금액이 바뀌었을 때 스크린리더 안내. {amount}: 총 결제 금액 */
    totalAnnounce: '총 결제 금액 {amount}',
    placeOrder: '주문하기',
    placingOrder: '주문을 접수하는 중입니다.',
    /** 주문하기를 누를 수 없을 때 — 견적이 아직 없거나 실패했다 */
    placeOrderNeedsQuote: '결제 금액을 확인하면 주문할 수 있습니다.',
    orderFailed: '주문을 접수하지 못했습니다. 잠시 후 다시 시도해 주세요.',
    /** 주문 생성 뒤 결제 화면으로 옮기는 동안 */
    toPayment: '주문이 접수되었습니다. 결제 화면으로 이동합니다.',
    /** 활성 주문 시도 상한(409 ORDER_022) 아래 — 결제 대기 주문이 있으면 이어 결제할 수 있다 */
    ordersLink: '주문 내역 보기',
    /** 배송지 칸의 제어 문자(400 ORDER_143) — {field}: 아래 칸 이름 */
    invalidCharacterField:
      '배송지의 {field}에 쓸 수 없는 문자(줄바꿈 · 탭 등)가 있습니다. 배송지를 수정한 뒤 다시 주문해 주세요.',
    /** 어느 칸인지 모를 때 */
    invalidCharacterAddress:
      '배송지에 쓸 수 없는 문자(줄바꿈 · 탭 등)가 있습니다. 배송지를 수정한 뒤 다시 주문해 주세요.',
    /** 주문 배송지 칸 이름(오류 fieldErrors 의 shippingAddress.* 뒤) */
    addressFieldNames: {
      recipientName: '받는 사람',
      recipientPhone: '연락처',
      postalCode: '우편번호',
      addressLine1: '주소',
      addressLine2: '상세 주소',
      city: '도시',
      stateProvince: '주 · 도',
      deliveryMemo: '배송 요청 사항',
    } as Record<string, string>,
    /**
     * 주문 생성 오류 코드별 문구 — 없으면 위 errors(견적과 같은 코드), 그다음 국문 서버 문구 · 범용 문구다.
     * 배송지 칸 코드(117~128 · 138~140)의 서버 문구에는 필드 이름이 섞여 있어 여기 문구만 쓴다.
     */
    orderErrors: {
      ORDER_010: '주문 금액이 바뀌었습니다. 바뀐 금액을 확인하고 다시 주문해 주세요.',
      ORDER_016: '재고가 부족한 상품이 있습니다. 장바구니에서 수량을 확인해 주세요.',
      ORDER_017: '주문을 접수하지 못했습니다. 고객센터에 문의해 주세요.',
      ORDER_018: '주문을 처리하는 중입니다. 잠시 후 다시 눌러 주세요.',
      ORDER_021: '주문을 접수하지 못했습니다. 잠시 후 다시 시도해 주세요.',
      ORDER_022: '주문 시도가 너무 많습니다. 잠시 후 다시 시도해 주세요.',
      ORDER_065: '현재 USD 주문을 접수할 수 없습니다.',
      ORDER_117: '받는 분 이름을 입력해 주세요.',
      ORDER_118: '받는 분 이름은 50자 이하로 입력해 주세요.',
      ORDER_119: '받는 분 연락처를 입력해 주세요.',
      ORDER_120: '연락처 형식이 올바르지 않습니다. 배송지를 수정해 주세요.',
      ORDER_125: '주소를 입력해 주세요.',
      ORDER_126: '주소는 200자 이하로 입력해 주세요.',
      ORDER_127: '상세 주소는 200자 이하로 입력해 주세요.',
      ORDER_138: '해외 배송지는 도시가 필요합니다. 배송지를 수정해 주세요.',
      ORDER_139: '도시는 100자 이하로 입력해 주세요.',
      ORDER_140: '주 · 도는 100자 이하로 입력해 주세요.',
      GATEWAY_006: '요청이 너무 많습니다. 잠시 후 다시 주문해 주세요.',
    } as Record<string, string>,
    /**
     * 견적 오류 코드별 문구. 상품 이름 목록이 붙는 코드(ORDER_003 · 004 · 005 · 007 · 008)는 국문에서 비워 서버 문구(이름 포함)를 쓴다.
     * 없는 코드는 서버 문구다.
     */
    errors: {
      ORDER_002: '상품 정보를 잠시 불러올 수 없습니다. 잠시 후 다시 시도해 주세요.',
      ORDER_006: '통화가 다른 상품은 함께 주문할 수 없습니다. 장바구니를 확인해 주세요.',
      ORDER_011: '배송비를 잠시 계산할 수 없습니다. 잠시 후 다시 시도해 주세요.',
      ORDER_012: '지금은 이 배송지로 주문할 수 없습니다. 고객센터에 문의해 주세요.',
      ORDER_013: '배송할 수 없는 국가입니다. 다른 배송지를 골라 주세요.',
      ORDER_014: '이 스토어의 통화로는 이 배송지에 배송할 수 없습니다. 다른 배송지를 골라 주세요.',
      ORDER_015: '배송할 수 있는 무게를 넘었습니다. 주문 수량을 줄여 주세요.',
      ORDER_121: '배송지의 국가를 확인해 주세요.',
      ORDER_122: '배송지의 국가를 확인해 주세요.',
      ORDER_123: '국내 배송지는 우편번호가 필요합니다. 배송지를 수정해 주세요.',
      ORDER_124: '우편번호 형식이 올바르지 않습니다. 국내는 숫자 5자리입니다.',
      /** 맞춤 입력 value 의 제어 문자(400 ORDER_143) — 견적 · 주문 모두 고칠 곳은 장바구니다 */
      ORDER_143:
        '맞춤 제작 입력에 쓸 수 없는 문자(줄바꿈 · 탭 등)가 있습니다. 장바구니에서 해당 상품을 확인해 주세요.',
      GATEWAY_006: '요청이 너무 많습니다. 잠시 후 다시 계산해 주세요.',
    } as Record<string, string>,
  },
  /** 결제(#27) — 결제 화면 · 성공 · 실패 복귀 화면 */
  payment: {
    title: '결제',
    successTitle: '결제 확인',
    failTitle: '결제 실패',
    loading: '결제 정보를 불러오는 중입니다.',
    orderNumber: '주문 번호',
    orderName: '주문 상품',
    amount: '결제 금액',
    /** {time}: 결제 기한 */
    paymentDue: '{time}까지 결제하지 않으면 주문이 취소됩니다.',
    methods: '결제수단',
    pay: '결제하기',
    paying: '결제창을 여는 중입니다.',
    widgetLoading: '결제수단을 불러오는 중입니다.',
    widgetFailed: '결제수단을 불러오지 못했습니다. 잠시 후 다시 시도해 주세요.',
    retry: '다시 시도',
    /** 결제위젯 키가 없거나 결제 게이트가 닫혔다 */
    unavailable: '지금은 결제를 받을 수 없습니다. 잠시 후 다시 시도해 주세요.',
    invalidOrder: '결제할 수 없는 주문입니다. 장바구니에서 다시 주문해 주세요.',
    canceled: '결제를 취소했습니다. 다시 결제할 수 있습니다.',
    requestFailed: '결제창을 열지 못했습니다. 결제수단을 확인하고 다시 시도해 주세요.',
    prepareFailed: '결제를 준비하지 못했습니다. 잠시 후 다시 시도해 주세요.',
    alreadyPaid: '이미 결제가 완료된 주문입니다.',
    /** 준비 응답이 승인 중 · 확인 중 — 다시 결제하면 이중 결제 위험 */
    inProgress:
      '이 주문의 결제를 확인하고 있습니다. 결제가 중복되지 않도록 다시 결제하지 말고 잠시 후 확인해 주세요.',
    /** 결제 준비 오류 코드별 문구. 없으면 invalidOrder · prepareFailed */
    prepareErrors: {
      PAYMENT_002: '주문을 찾을 수 없습니다. 장바구니에서 다시 주문해 주세요.',
      PAYMENT_003: '결제할 수 없는 주문입니다. 이미 결제했거나 취소 · 만료된 주문입니다.',
      PAYMENT_004: '결제 기한이 얼마 남지 않았거나 지났습니다. 장바구니에서 다시 주문해 주세요.',
      PAYMENT_005: '이 통화로는 아직 결제할 수 없습니다.',
      PAYMENT_011: '주문 정보를 잠시 불러올 수 없습니다. 잠시 후 다시 시도해 주세요.',
      PAYMENT_012: '결제 요청이 겹쳤습니다. 잠시 후 다시 시도해 주세요.',
      GATEWAY_006: '요청이 너무 많습니다. 잠시 후 다시 시도해 주세요.',
    } as Record<string, string>,
    confirming: '결제를 확인하는 중입니다. 이 화면을 닫지 마세요.',
    done: '결제가 완료되었습니다',
    failed: '결제가 승인되지 않았습니다. 다시 결제해 주세요.',
    payAgain: '다시 결제하기',
    pending: '결제 결과를 확인하고 있습니다. 잠시만 기다려 주세요.',
    pendingLong:
      '결제 결과를 아직 확인하지 못했습니다. 결제가 중복되지 않도록 다시 결제하지 말고 잠시 후 다시 확인해 주세요.',
    checkAgain: '다시 확인',
    confirmRetry: '결제 결과를 확인하지 못했습니다. 잠시 후 다시 확인해 주세요.',
    mismatch: '결제 정보가 맞지 않습니다. 고객센터에 문의해 주세요.',
    invalidReturn: '결제 정보를 확인할 수 없습니다.',
    /** 결제 승인 오류 코드별 문구. 없으면 묶음별 문구 */
    confirmErrors: {
      PAYMENT_001: '결제 정보를 찾을 수 없습니다.',
      PAYMENT_002: '주문을 찾을 수 없습니다. 장바구니에서 다시 주문해 주세요.',
      PAYMENT_003: '결제할 수 없는 주문입니다. 이미 결제했거나 취소 · 만료된 주문입니다.',
      PAYMENT_004: '결제 기한이 지났습니다. 장바구니에서 다시 주문해 주세요.',
      PAYMENT_006: '이미 끝난 결제 시도입니다. 다시 결제해 주세요.',
      PAYMENT_007: '결제를 처리하는 중입니다. 잠시 후 다시 확인해 주세요.',
      PAYMENT_010: '결제사에 연결하지 못해 결제되지 않았습니다. 잠시 후 다시 확인해 주세요.',
      PAYMENT_011: '주문 정보를 잠시 불러올 수 없습니다. 잠시 후 다시 확인해 주세요.',
      PAYMENT_013: '결제 결과를 기록하지 못했습니다. 잠시 후 다시 확인해 주세요.',
    } as Record<string, string>,
    failGeneric: '결제를 완료하지 못했습니다.',
    failCanceled: '결제를 취소했습니다.',
    /** {message}: 토스 안내(국문 스토어만) */
  },
  /** 마이페이지 주문 내역 · 상세 · 결제 전 취소(#28 · BE #16) — 금액은 서버 값이다 */
  orders: {
    title: '주문 내역',
    detailTitle: '주문 상세',
    back: '주문 내역',
    loading: '주문 내역을 불러오는 중입니다.',
    loadFailed: '주문 내역을 불러오지 못했습니다. 잠시 후 다시 시도해 주세요.',
    reload: '다시 불러오기',
    empty: '아직 주문한 내역이 없습니다.',
    shop: '쇼핑하러 가기',
    more: '더 보기',
    loadingMore: '불러오는 중입니다.',
    /** {count}: 주문 줄 수 — 주문 이름이 없을 때 */
    itemCount: '상품 {count}개',
    orderNumber: '주문 번호',
    orderedAt: '주문 일시',
    viewDetail: '상세 보기',
    /** {time}: 결제 기한 */
    paymentDue: '{time}까지 결제하지 않으면 주문이 취소됩니다.',
    resumePayment: '결제 이어하기',
    notFound: '주문을 찾을 수 없습니다.',
    items: '주문 상품',
    /** {count}: 수량 */
    quantity: '수량 {count}',
    amounts: '결제 금액',
    shippingAddress: '배송지',
    deliveryMemo: '배송 메모',
    cancel: '주문 취소',
    cancelTitle: '주문을 취소할까요?',
    cancelReason: '취소 사유',
    /** 결제창을 연 채 취소하면 결제가 끝날 수 있다(BE 결제 → 주문 반영 #308 이 환불) */
    cancelCaution:
      '결제를 진행하는 중이라면 결제가 끝난 뒤 주문 상태를 확인해 주세요. 결제 전 주문만 바로 취소됩니다.',
    /** 결제 후 취소(BE #16 PR-2a-2) — 전액 환불(배송비 포함) 뒤 취소된다. 부분 취소 · 환불액 표시는 BE PR-2b 뒤 */
    cancelPaidCaution:
      '결제한 금액 전액(배송비 포함)을 환불한 뒤 주문이 취소됩니다. 환불 확인에 시간이 걸리면 잠시 취소 요청 상태로 보일 수 있습니다.',
    cancelConfirm: '취소하기',
    canceling: '취소하는 중입니다.',
    cancelClose: '닫기',
    canceled: '주문을 취소했습니다.',
    /** 결제 후 취소 응답이 CANCEL_REQUESTED — 환불 미확정 · 거절이라 서버가 이어서 처리한다 */
    cancelRequested: '취소를 접수했습니다. 환불이 확인되면 취소 완료로 바뀝니다.',
    /** 주문 상태가 CANCEL_REQUESTED 일 때 상세에 두는 안내와 다시 확인 버튼 */
    cancelInProgress:
      '취소를 처리하고 있습니다. 환불이 확인되면 주문 상태가 업데이트됩니다. 오래 바뀌지 않으면 고객센터에 문의해 주세요.',
    cancelRecheck: '취소 상태 다시 확인',
    /** 결제 후 취소를 접수하지 못했다(ORDER_033 · 034 · 035). 코드별 문구가 없을 때 */
    cancelSupport: '지금은 취소를 접수할 수 없습니다. 고객센터에 문의해 주세요.',
    cancelFailed: '주문을 취소하지 못했습니다. 잠시 후 다시 시도해 주세요.',
    /** 결과를 모른다 — 상세를 다시 읽었다 */
    cancelUnknown:
      '취소 결과를 확인하지 못했습니다. 주문 상태를 확인하고 필요하면 다시 시도해 주세요.',
    cancelReasons: {
      CHANGE_OF_MIND: '단순 변심',
      ORDER_MISTAKE: '주문 내용 잘못 선택',
      PAYMENT_ISSUE: '결제 문제',
      OTHER: '기타',
    } as Record<CancelReason, string>,
    /** 취소 오류 코드별 문구. 없으면 cancelFailed */
    cancelErrors: {
      ORDER_001: '주문을 찾을 수 없습니다.',
      ORDER_020:
        '주문 상태가 바뀌어 취소할 수 없습니다(결제 기한 경과 · 배송 시작 등). 주문 상태를 확인해 주세요.',
      ORDER_025: '주문 상태가 방금 바뀌었습니다. 주문 상태를 확인하고 필요하면 다시 시도해 주세요.',
      ORDER_033: '결제 정보를 확인할 수 없어 취소를 접수하지 못했습니다. 고객센터에 문의해 주세요.',
      ORDER_034: '결제 금액을 확인할 수 없어 취소를 접수하지 못했습니다. 고객센터에 문의해 주세요.',
      ORDER_035: '지금은 결제한 주문을 취소할 수 없습니다. 고객센터에 문의해 주세요.',
      ORDER_055: '이 주문은 취소가 처리되지 않았습니다. 자세한 내용은 고객센터에 문의해 주세요.',
      ORDER_100: '취소 사유를 다시 선택해 주세요.',
      ORDER_154: '취소 사유를 선택해 주세요.',
      GATEWAY_006: '요청이 너무 많습니다. 잠시 후 다시 시도해 주세요.',
    } as Record<string, string>,
    partialCancellation: {
      open: '일부 취소',
      selectTitle: '취소할 상품과 수량을 골라 주세요',
      quantity: '{name} 취소 수량',
      numberedItem: '{name} (주문 항목 {position})',
      signInToRetry:
        '로그인 세션이 만료되었습니다. 다른 탭에서 로그인한 뒤 이 화면에서 같은 요청으로 다시 시도해 주세요.',
      none: '선택 안 함',
      quote: '환불 금액 확인',
      quoting: '환불 금액 확인 중',
      confirmTitle: '일부 취소 내역 확인',
      itemsAmount: '취소 상품 금액',
      shippingFeeRefund: '환불되는 배송비',
      shippingFeeRecharge: '다시 부과되는 배송비',
      refundAmount: '예상 환불 금액',
      submit: '일부 취소 접수',
      submitting: '일부 취소 접수 중',
      edit: '상품 선택으로 돌아가기',
      retry: '같은 요청 다시 시도',
      accepted: '일부 취소를 접수했습니다.',
      processing: '취소 처리 중',
      refreshFailed: '최신 주문 상태를 불러오지 못했습니다. 주문 상태를 다시 확인해 주세요.',
      unavailable: '현재 일부 취소할 수 있는 상품이 없습니다.',
      selectionLimit: '한 번에 상품 항목을 최대 50개까지 선택할 수 있습니다.',
      quoteConflict:
        '주문 상태가 바뀌었습니다. 최신 주문을 확인한 뒤 환불 금액을 다시 확인해 주세요.',
      failed: '일부 취소 요청을 처리하지 못했습니다. 잠시 후 다시 시도해 주세요.',
      unknown:
        '접수 결과를 확인하지 못했습니다. 주문 상태를 확인하거나 같은 요청으로 다시 시도해 주세요.',
      errors: {
        ORDER_001: '주문을 찾을 수 없습니다.',
        ORDER_020: '현재 주문 상태에서는 일부 취소할 수 없습니다. 주문 상태를 확인해 주세요.',
        ORDER_025:
          '주문 상태가 바뀌었습니다. 주문 상태를 확인한 뒤 같은 요청으로 다시 시도해 주세요.',
        ORDER_033: '결제 정보를 확인할 수 없습니다. 계속되면 고객센터에 문의해 주세요.',
        ORDER_034:
          '취소 수량 또는 환불 금액을 확인할 수 없습니다. 계속되면 고객센터에 문의해 주세요.',
        ORDER_035: '현재 일부 취소를 이용할 수 없습니다. 잠시 후 다시 시도해 주세요.',
        ORDER_036: '환불은 완료되었습니다. 주문에 반영됐는지 주문 상태를 다시 확인해 주세요.',
        ORDER_047: '선택한 상품이나 수량을 확인하고 다시 골라 주세요.',
        ORDER_048: '남은 수량보다 많이 선택했습니다. 최신 주문을 기준으로 수량을 다시 골라 주세요.',
        ORDER_049:
          '이 요청에 사용한 키가 다른 접수에 사용되었습니다. 상품 선택부터 다시 시작해 주세요.',
        ORDER_050:
          '환불할 금액이 없습니다. 취소할 상품을 더 고르거나 이 화면을 닫고 전체 취소를 선택해 주세요.',
        ORDER_051: '환불 금액이 바뀌었습니다. 환불 금액을 다시 확인해 주세요.',
        ORDER_055: '이 주문의 일부 취소는 고객센터에 문의해 주세요.',
        ORDER_056:
          '이 결제수단은 일부 취소가 안 됩니다. 이 화면을 닫고 전체 취소를 선택하거나 고객센터에 문의해 주세요.',
        ORDER_174: '환불 금액이나 통화를 확인할 수 없습니다. 환불 금액을 다시 확인해 주세요.',
        ORDER_198: '취소 요청 정보가 올바르지 않습니다. 환불 금액 확인부터 다시 진행해 주세요.',
        ORDER_199: '취소 요청 정보가 없습니다. 환불 금액 확인부터 다시 진행해 주세요.',
        GATEWAY_006: '요청이 너무 많습니다. 잠시 후 다시 시도해 주세요.',
      } as Record<string, string>,
    },
    /** 구매 확정(#28 · BE #16) — 배송 완료 주문만. 확정 뒤에는 반품 · 교환을 요청할 수 없다 */
    confirm: '구매 확정',
    confirmTitle: '구매를 확정할까요?',
    confirmCaution:
      '구매를 확정하면 반품 · 교환을 요청할 수 없습니다. 상품을 받으셨는지 확인해 주세요.',
    confirmConfirm: '확정하기',
    confirming: '확정하는 중입니다.',
    confirmClose: '닫기',
    confirmed: '구매를 확정했습니다.',
    confirmFailed: '구매를 확정하지 못했습니다. 잠시 후 다시 시도해 주세요.',
    /** 결과를 모른다 — 상세를 다시 읽었다 */
    confirmUnknown:
      '구매 확정 결과를 확인하지 못했습니다. 주문 상태를 확인하고 필요하면 다시 시도해 주세요.',
    /** 구매 확정 오류 코드별 문구. 없으면 confirmFailed */
    confirmErrors: {
      ORDER_001: '주문을 찾을 수 없습니다.',
      ORDER_020: '배송 완료된 주문만 구매를 확정할 수 있습니다. 주문 상태를 확인해 주세요.',
      ORDER_025: '주문 상태가 방금 바뀌었습니다. 주문 상태를 확인해 주세요.',
      GATEWAY_006: '요청이 너무 많습니다. 잠시 후 다시 시도해 주세요.',
    } as Record<string, string>,
    /** 부분 반품 접수(#28 · BE #16) — 배송 완료 · 반품 요청 주문. 환불 금액 · 비용 부담은 판매자가 확인한 뒤 정한다 */
    requestReturn: '반품 요청',
    returnTitle: '반품할 상품을 골라 주세요',
    returnItems: '반품할 상품',
    /** {name}: 상품명 — 수량 선택의 접근 가능한 이름 */
    returnQuantity: '{name} 반품 수량',
    returnReason: '반품 사유',
    returnCaution:
      '반품을 접수하면 판매자가 확인한 뒤 회수 방법과 환불 금액을 안내합니다. 이미 접수한 수량을 넘으면 접수되지 않습니다.',
    returnConfirm: '반품 접수하기',
    returning: '반품을 접수하는 중입니다.',
    returnClose: '닫기',
    returned: '반품을 접수했습니다. 판매자가 확인한 뒤 안내해 드립니다.',
    returnFailed: '반품을 접수하지 못했습니다. 잠시 후 다시 시도해 주세요.',
    /** 결과를 모른다 — 같은 요청으로 다시 누르면 이미 접수됐어도 한 번만 접수된다 */
    returnUnknown: '반품 접수 결과를 확인하지 못했습니다. 다시 누르면 같은 요청으로 확인합니다.',
    returnReasons: {
      CHANGE_OF_MIND: '단순 변심',
      DEFECTIVE: '상품 불량',
      WRONG_ITEM: '오배송',
    } as Record<ReturnReason, string>,
    /** 반품 오류 코드별 문구. 없으면 returnFailed */
    returnErrors: {
      ORDER_001: '주문을 찾을 수 없습니다.',
      ORDER_020: '지금 주문 상태에서는 반품을 요청할 수 없습니다. 주문 상태를 확인해 주세요.',
      ORDER_025: '주문 상태가 방금 바뀌었습니다. 다시 눌러 주세요.',
      ORDER_029: '반품할 상품을 다시 골라 주세요.',
      ORDER_030:
        '이미 취소했거나 반품을 접수한 수량을 포함하면 주문 수량을 넘습니다. 수량을 줄여 주세요.',
      ORDER_031: '반품 내용이 바뀌었습니다. 다시 눌러 주세요.',
      GATEWAY_006: '요청이 너무 많습니다. 잠시 후 다시 시도해 주세요.',
    } as Record<string, string>,
    /** 영문 스토어의 상태 이름(국문은 서버 이름) */
    statuses: {} as Record<string, string>,
    /** 영문 스토어의 주문 상태 설명(국문은 서버 설명) */
    statusDescriptions: {} as Record<string, string>,
    delivery: '배송 정보',
    carrier: '택배사',
    trackingNumber: '송장 번호',
    shippedAt: '출고 일시',
    deliveredAt: '배송 완료 일시',
    track: '배송 조회',
    /** 택배사 조회 링크는 새 창으로 열린다 — 스크린리더용 */
    newWindow: '(새 창)',
    deliveryLoadFailed: '배송 정보를 불러오지 못했습니다.',
    /** 영문 스토어의 배송 상태 · 택배사 이름(국문은 서버 이름) */
    deliveryStatuses: {} as Record<string, string>,
    /** 영문 스토어의 배송 상태 설명(국문은 서버 설명) */
    deliveryStatusDescriptions: {} as Record<string, string>,
    carriers: {} as Record<string, string>,
    /** 내 주문 클레임(#28 · BE #609) — 반품 · 결제 후 취소 접수 내역 */
    claims: '취소 · 반품 내역',
    claimRequestedAt: '접수 일시',
    claimReason: '사유',
    /** 주문 상세에서 항목을 찾지 못했다 */
    claimUnknownItem: '주문 상품',
    claimsLoadFailed: '취소 · 반품 내역을 불러오지 못했습니다.',
    /** 고객용 클레임 상태(두 언어 모두 사전). 환불 · 재고 복원 실패 등 운영자 처리 대기는 처리 중이다 */
    claimStatuses: {
      requested: '접수',
      refunded: '환불 완료',
      completed: '처리 완료',
      rejected: '거절',
      processing: '처리 중',
    } as Record<ClaimStatusGroup, string>,
    /** 영문 스토어의 클레임 유형 이름(국문은 서버 이름) */
    claimTypes: {} as Record<string, string>,
  },
  account: {
    title: '마이페이지',
    nav: '마이페이지 메뉴',
    orders: '주문 내역',
    ordersNote: '주문 · 결제 상태를 확인합니다.',
    profileMenu: '회원 정보',
    profileMenuNote: '이름 · 연락처 · 마케팅 수신',
    addressMenu: '배송지 관리',
    addressMenuNote: '자주 쓰는 배송지를 저장합니다.',
    socialMenu: '간편 로그인 연결',
    socialMenuNote: '카카오 · 네이버 계정으로도 로그인합니다.',
    back: '마이페이지',
    loading: '불러오는 중입니다.',
    loadFailed: '정보를 불러오지 못했습니다. 잠시 후 다시 시도해 주세요.',
    reload: '다시 불러오기',
    /** 사전에 없는 칸 오류 코드의 범용 문구 — 영문 스토어만 쓴다(국문은 서버 문구) */
    fieldInvalid: '입력한 내용을 확인해 주세요.',
    /** API 가 401 — 세션이 끝났다 */
    signInRequired: '로그인이 만료되었습니다. 다시 로그인해 주세요.',
    login: '로그인',
    profile: {
      title: '회원 정보',
      email: '이메일',
      emailNote: '이메일은 바꿀 수 없습니다.',
      name: '이름',
      phone: '휴대폰 번호 (선택)',
      phoneNote: '비우고 저장하면 휴대폰 번호를 지웁니다.',
      marketing: '마케팅 정보 수신 동의',
      save: '저장',
      saving: '저장 중…',
      saved: '저장했습니다.',
      unchanged: '바뀐 내용이 없습니다.',
      /** 409 AUTH_004 — 다시 읽어 왔다 */
      conflict: '다른 곳에서 회원 정보가 바뀌어 새로 불러왔습니다. 확인 후 다시 저장해 주세요.',
      failed: '저장하지 못했습니다. 잠시 후 다시 시도해 주세요.',
    },
    withdrawal: {
      title: '회원 탈퇴 가능 여부',
      description: '확인하는 시점의 회원 탈퇴 가능 여부를 보여 드립니다.',
      check: '탈퇴 가능 여부 확인',
      retry: '다시 시도',
      loading: '탈퇴 가능 여부를 확인하고 있습니다.',
      eligible: '현재 회원 탈퇴가 가능한 상태입니다.',
      blocked: '다음 사유로 현재 회원 탈퇴가 어렵습니다.',
      unavailable: '지금은 탈퇴 가능 여부를 확인할 수 없습니다. 잠시 후 다시 시도해 주세요.',
      blockerCount: '{reason} ({count}건)',
      blockers: {
        ORDER_IN_PROGRESS: {
          name: '진행 중인 주문',
          description: '아직 완료되지 않은 주문이 있습니다.',
        },
        ORDER_AWAITING_PURCHASE_CONFIRMATION: {
          name: '구매 확정 전 주문',
          description: '배송이 완료되었지만 아직 구매 확정하지 않은 주문이 있습니다.',
        },
        CLAIM_IN_PROGRESS: {
          name: '처리 중인 취소 · 반품',
          description: '접수되었거나 승인되어 아직 처리가 끝나지 않은 취소 · 반품 요청이 있습니다.',
        },
        REFUND_UNRESOLVED: {
          name: '확인이 필요한 환불',
          description: '아직 처리되지 않아 확인이 필요한 환불이 있습니다.',
        },
      },
      /**
       * 탈퇴 실행(#1935 · BE #884). 서버가 탈퇴 실행을 켰을 때만 보인다. 정해지지 않은 것(정보 보관 기간 · 완료 메일 · 제공자 쪽 연결 기록 삭제)은
       * 약속하지 않고, 모든 정보를 지운다고도 하지 않는다. {provider}: 제공자 이름, {login}: signUpLogin 또는 anyLogin
       */
      run: {
        start: '탈퇴 진행하기',
        title: '회원 탈퇴',
        intro: '탈퇴하면 되돌릴 수 없습니다. 아래 내용을 확인해 주세요.',
        /** 이메일 앞에 붙는 이름표 — 폼과 마지막 확인에 보인다 */
        target: '탈퇴할 계정',
        warnings: [
          '회원 정보의 이메일 · 이름 · 휴대폰 번호, 저장한 배송지, 이 쇼핑몰의 간편 로그인 연결을 지웁니다.',
          '이 기기를 포함한 모든 기기에서 로그아웃됩니다. 다른 기기는 조금 늦게 로그아웃될 수 있습니다.',
          '지난 주문 내역을 마이페이지에서 더 볼 수 없습니다.',
          '다시 가입해도 새 계정이며 이전 주문이 이어지지 않습니다.',
        ],
        /** 연결된 제공자마다 하나씩 덧붙인다 */
        providerWarning:
          '{provider}의 "연결된 서비스" 목록에서는 지워지지 않습니다. 필요하면 {provider}에서 직접 연결을 끊어 주세요.',
        passwordNote: '본인 확인을 위해 현재 비밀번호를 입력해 주세요.',
        password: '현재 비밀번호',
        /** 비밀번호 칸 아래 재설정 링크(auth.passwordReset.forgot) 옆 */
        resetNote:
          '비밀번호를 재설정하면 로그아웃되고, 연결된 카카오 · 네이버 로그인이 모두 해제됩니다.',
        signUpLogin: '{provider} 로그인',
        anyLogin: '간편 로그인',
        /** 간편 로그인 전용 계정 — 비밀번호 칸 대신 */
        recentLogin:
          '{login}으로 가입한 계정입니다. 본인 확인을 위해 방금 로그인한 상태여야 합니다. 로그인한 지 시간이 지났다면 로그아웃하고 {login}으로 다시 로그인한 뒤 진행해 주세요.',
        submit: '탈퇴하기',
        cancel: '취소',
        confirmTitle: '정말 탈퇴할까요?',
        confirmText: '탈퇴하면 되돌릴 수 없습니다.',
        confirmSubmit: '확인하고 탈퇴',
        submitting: '탈퇴 처리 중입니다. 화면을 닫지 말고 기다려 주세요.',
        blocked: '끝나지 않은 주문 · 취소 · 반품 · 환불이 있어 탈퇴하지 않았습니다.',
        disabled: '지금은 회원 탈퇴를 이용할 수 없습니다. 회원 정보는 그대로입니다.',
        accountChanged:
          '확인하는 사이 계정 정보가 바뀌어 탈퇴하지 않았습니다. 내용을 확인하고 처음부터 다시 진행해 주세요.',
        /** 다른 탭 등에서 로그인한 계정이 바뀌었을 수 있다(세션 변경 알림 · BFF_008) */
        sessionChanged:
          '로그인 상태가 바뀌었을 수 있어 이 화면의 탈퇴 진행을 멈췄습니다. 화면을 새로 고쳐 계정을 확인해 주세요.',
        reloginTitle: '다시 로그인해 주세요',
        relogin:
          '최근에 로그인했는지 확인하지 못해 탈퇴하지 않았습니다. {login}으로 다시 로그인한 뒤 바로 진행해 주세요.',
        reloginSubmit: '로그아웃하고 다시 로그인',
        unknownTitle: '탈퇴 결과를 확인하지 못했습니다',
        unknown: [
          '탈퇴가 처리됐는지 아직 알 수 없고, 로그인이 끊겼을 수 있습니다. 다시 로그인해 확인해 주세요.',
          '로그인되지 않으면 이미 탈퇴됐을 수 있습니다.',
          '간편 로그인에서 새 가입 동의 화면이 나오면 이미 탈퇴됐을 수 있습니다. 다시 가입하려는 것이 아니면 동의하지 말고 화면을 닫아 주세요.',
        ],
        checkAgain: '다시 로그인하고 확인하기',
        moving: '이동 중…',
        failed: '탈퇴하지 못했습니다. 잠시 후 다시 시도해 주세요.',
        errors: {
          AUTH_058: '현재 비밀번호를 확인할 수 없습니다. 다시 입력해 주세요.',
          AUTH_060:
            '지금은 본인 확인을 할 수 없어 탈퇴하지 않았습니다. 회원 정보는 그대로입니다. 잠시 후 다시 시도해 주세요.',
          AUTH_065:
            '지금은 주문 상태를 확인할 수 없어 탈퇴하지 않았습니다. 회원 정보는 그대로입니다. 잠시 후 다시 시도해 주세요.',
          AUTH_074: '다른 요청과 겹쳐 탈퇴하지 않았습니다. 잠시 후 다시 시도해 주세요.',
          AUTH_105: '비밀번호는 64자까지 입력할 수 있습니다.',
        } as Record<string, string>,
      },
      /** 완료 화면(`/withdrawal/complete`). 방금 이 탭에서 탈퇴했을 때만 done, 결과를 모르면 run.unknown, 아니면 neutral 이다 */
      complete: {
        doneTitle: '탈퇴가 완료됐습니다',
        done: '이 기기에서 로그아웃했습니다. 다른 기기는 조금 늦게 로그아웃될 수 있습니다.',
        neutralTitle: '회원 탈퇴 안내',
        neutral: '탈퇴를 마친 직후에만 결과를 보여 드리는 화면입니다.',
        home: '홈으로 가기',
      },
    },
    address: {
      title: '배송지 관리',
      /** {count}: 저장한 수, {max}: 상한 */
      count: '{count} / {max}',
      empty: '저장한 배송지가 없습니다.',
      add: '새 배송지 추가',
      limitReached: '배송지는 최대 {max}개까지 저장할 수 있습니다.',
      default: '기본 배송지',
      setDefault: '기본 배송지로 지정',
      edit: '수정',
      remove: '삭제',
      /** {name}: 배송지 이름(별칭 또는 받는 사람) — 스크린리더용 버튼 이름 */
      editItem: '{name} 배송지 수정',
      removeItem: '{name} 배송지 삭제',
      setDefaultItem: '{name} 배송지를 기본으로 지정',
      confirmRemove: '이 배송지를 삭제할까요?',
      confirm: '삭제',
      cancel: '취소',
      addTitle: '새 배송지',
      editTitle: '배송지 수정',
      label: '배송지 이름 (선택)',
      labelPlaceholder: '예: 집, 회사',
      recipientName: '받는 사람',
      recipientPhone: '연락처',
      recipientPhoneNote: '국내는 숫자만(하이픈 가능), 해외는 국가번호를 포함해 입력해 주세요.',
      country: '국가',
      postalCode: '우편번호',
      postalCodeOptional: '우편번호 (선택)',
      search: '주소 검색',
      searchFailed: '주소 검색을 열지 못했습니다. 주소를 직접 입력해 주세요.',
      addressLine1: '주소',
      addressLine2: '상세 주소 (선택)',
      city: '도시',
      stateProvince: '주 · 도 (선택)',
      makeDefault: '기본 배송지로 저장',
      firstIsDefault: '첫 배송지는 기본 배송지가 됩니다.',
      save: '저장',
      saving: '저장 중…',
      /** 저장 · 삭제 · 기본 지정 결과 안내 */
      added: '배송지를 추가했습니다.',
      updated: '배송지를 수정했습니다.',
      removed: '배송지를 삭제했습니다.',
      defaultChanged: '기본 배송지를 바꿨습니다.',
      /** 020 · 022 — 목록을 다시 읽어 왔다 */
      stale: '다른 곳에서 배송지가 바뀌어 목록을 새로 불러왔습니다.',
      /** 502 · 504 · 연결 끊김 — 저장됐을 수 있어 다시 보내지 않고 목록을 다시 읽었다 */
      unknownOutcome: '처리 결과를 확인하지 못했습니다. 목록에서 반영 여부를 확인해 주세요.',
      failed: '배송지를 저장하지 못했습니다. 잠시 후 다시 시도해 주세요.',
      actionFailed: '처리하지 못했습니다. 잠시 후 다시 시도해 주세요.',
    },
    /**
     * 서버 오류 코드별 문구 — 영문 스토어에서도 같은 뜻으로 보이게 코드로 고른다.
     * 없는 코드는 칸이면 국문 스토어에서 서버 문구 · 영문 스토어에서 fieldInvalid, 폼이면 기본 문구다.
     */
    errors: {
      AUTH_004: '다른 곳에서 회원 정보가 바뀌었습니다. 다시 시도해 주세요.',
      AUTH_020: '이미 삭제된 배송지입니다.',
      AUTH_021: '저장할 수 있는 배송지 수를 넘었습니다.',
      AUTH_022: '다른 곳에서 배송지가 바뀌었습니다. 다시 시도해 주세요.',
      AUTH_023: '다른 배송지 변경을 처리하고 있습니다. 잠시 후 다시 시도해 주세요.',
      AUTH_107: '이름을 입력해 주세요.',
      AUTH_108: '이름은 50자 이하로 입력해 주세요.',
      AUTH_109: '휴대폰 번호 형식이 올바르지 않습니다.',
      AUTH_114: '이름은 공백만으로 입력할 수 없습니다.',
      AUTH_120: '배송지 이름은 30자 이하로 입력해 주세요.',
      AUTH_121: '받는 사람 이름은 1~50자로 입력해 주세요.',
      AUTH_122: '연락처를 입력해 주세요.',
      AUTH_123:
        '연락처 형식이 올바르지 않습니다. 국내는 0으로 시작하는 9~11자리, 해외는 국가번호를 포함한 7~15자리 숫자입니다.',
      AUTH_124: '국가를 선택해 주세요.',
      AUTH_125: '우편번호를 입력해 주세요.',
      AUTH_126:
        '우편번호 형식이 올바르지 않습니다. 국내는 숫자 5자리, 해외는 영문 · 숫자 · 공백 · 하이픈 20자 이하입니다.',
      AUTH_127: '주소를 입력해 주세요.',
      AUTH_128: '주소 · 상세 주소는 200자, 도시 · 주(도)는 100자 이하로 입력해 주세요.',
      AUTH_129: '도시를 입력해 주세요.',
      GATEWAY_006: '요청이 너무 많습니다. 잠시 후 다시 시도해 주세요.',
    } as Record<string, string>,
  },
  /** 배송비 정책 안내(상품 상세 · 장바구니). 금액은 서버 정책 값이다 */
  shipping: {
    baseFee: '배송비 {fee}',
    free: '무료배송',
    freeOver: '{amount} 이상 구매 시 무료배송',
    /** {areas}: remoteArea 를 쉼표로 이은 것 */
    remote: '제주 · 도서산간 지역은 추가 배송비가 있습니다({areas}). 무료배송이어도 붙습니다.',
    remoteArea: '{name} {fee}',
    /** 해외 배송비 = 기본료 + 무게 요금 */
    internationalBase: '해외 배송비 {fee}부터(무게에 따라 더해집니다)',
  },
  look: {
    selectOptions: '{names} 옵션을 선택해 주세요.',
    pickItems: '함께 담을 상품을 골라 주세요.',
    ready: '고른 상품을 한 번에 담을 수 있습니다.',
    current: '지금 보는 상품',
    customOrder: '맞춤 제작 상품은 치수를 받아야 해요.',
    orderFromProduct: '상품에서 주문하기',
    viewProduct: '상품 보기',
    addAll: '함께 담기',
  },
  legal: {
    terms: '이용약관',
    privacy: '개인정보처리방침',
    revision: '버전 {number}',
    publishedAt: '게시일 {date}',
    viewingPrevious: '이전 게시본(버전 {number})을 보고 있습니다.',
    viewCurrent: '현재 문서 보기',
    previousLabel: '이전 게시본 보기',
    previousHint: '버전 번호를 입력해 주세요. 게시된 적 있는 버전만 볼 수 있습니다.',
    previousSubmit: '보기',
    missing: '이 언어로 게시된 문서가 아직 없습니다.',
    revisionMissing: '버전 {number}은(는) 게시된 적이 없거나 없는 버전입니다.',
    loadFailed: '문서를 불러오지 못했습니다. 잠시 후 다시 시도해 주세요.',
    reload: '다시 불러오기',
  },
  notFound: {
    title: '준비 중이거나 없는 페이지입니다.',
    body: '주소를 확인하시거나 메인에서 다시 찾아 주세요.',
    home: '메인으로',
  },
  /** [locale]/error.tsx — 예상치 못한 렌더 오류. 오류 메시지 · digest 는 보이지 않는다 */
  // 루트 오류 경계(app/global-error.tsx)가 전체 사전 없이 쓰도록 정본은 global-error-copy.ts 에 있다
  routeError: globalErrorCopy.ko,
};

export type Dictionary = typeof ko;
