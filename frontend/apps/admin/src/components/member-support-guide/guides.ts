import type { Tour, TourStep } from '@/lib/tour/tours';

// 화면에서 직접 여는 안내다. 공통 등록 및 운영자 진행률은 #1411·#1412에서 연결한다.
export const MEMBER_DIRECTORY_TOUR: Tour = {
  id: 'member-directory-v1',
  steps: [
    {
      target: 'member-role-filter',
      title: '역할로 회원 찾기',
      body: '전체·고객·관리자 중 하나를 고르면 최근 가입순 첫 페이지를 봅니다. 직원 조회 권한이 없으면 고객만 조회되며 관리자 목록은 비어 있습니다.',
    },
    {
      target: null,
      title: '회원 정보와 상태 확인',
      body: '목록에서 역할·가입일·회원 번호를 확인합니다. 이름·이메일·휴대폰은 일부가 가려지고, 탈퇴한 고객 이름 옆에는 탈퇴가 표시됩니다. 문의 처리는 왼쪽 CS 메뉴의 상담 인박스에서 시작하세요.',
    },
  ],
};

export const SUPPORT_INBOX_TOUR: Tour = {
  id: 'support-inbox-v1',
  steps: [
    {
      target: 'support-inbox-status',
      title: '상태와 담당자로 문의 찾기',
      body: '수락 대기는 대기 시간으로 좁힐 수 있고, 분류와 긴급도로도 문의를 추릴 수 있습니다. 상담 진행에서 전체 담당 또는 내 담당을 고릅니다. 조건에 맞는 문의가 없으면 조건을 바꾸거나 새로고침하세요.',
    },
    {
      target: null,
      title: '상담 상세 열기',
      body: '목록에 결과가 있으면 상담 번호를 열어 문의 내용과 담당·상태를 확인하세요. 일별 지표에서는 날짜별 상담 집계를 볼 수 있습니다.',
    },
  ],
};

const CONVERSATION_ACCEPT: TourStep = {
  target: null,
  title: '대기 중인 상담 수락',
  body: '상담 정보에서 상태와 이관 사유를 확인하세요. 수락할 수 있는 대기 상담에서 내가 수락하기를 누르면 본인 담당으로 바뀝니다.',
};

const CONVERSATION_REPLY: TourStep = {
  target: null,
  title: '답장 보내기 전 확인',
  body: '내 담당 상담의 고객 문의와 답장 내용을 확인한 뒤 답장 보내기를 누르세요. 전송에 성공하면 고객의 대화에 답장이 추가됩니다.',
};

const CONVERSATION_CLOSE: TourStep = {
  target: 'support-conversation-events',
  title: '상담 종료 확인',
  body: '고객 문의가 해결됐다면 해결 처리를 누르고 해결 확인을, 더 진행하지 않을 상담이면 상담 종료를 누르고 종료 확인을 선택하세요. 상담 정보에서 바뀐 상태를, 처리 이력에서 상태 변경을 확인할 수 있습니다.',
};

export function supportConversationTour(canAccept: boolean, canReply: boolean): Tour {
  return {
    id: 'support-conversation-detail-v1',
    steps: [
      {
        target: 'support-conversation-overview',
        title: '상담 상태와 담당자 확인',
        body: '상담 정보에서 상태·담당자와 기록된 이관 사유를 확인합니다.',
      },
      ...(canAccept ? [CONVERSATION_ACCEPT] : []),
      {
        target: null,
        title: '고객과 상담원 대화 확인',
        body: '대화 이력에서 조회할 수 있는 고객·상담원 메시지를 확인합니다. 아직 메시지가 없으면 빈 이력이 표시됩니다.',
      },
      ...(canReply
        ? [CONVERSATION_REPLY, CONVERSATION_CLOSE]
        : [
            {
              target: 'support-conversation-events',
              title: '처리 이력 확인',
              body: '처리 이력에서 저장된 상태 변경을 확인합니다. 이 화면에서 답장이나 종료를 하려면 상담 처리 권한과 진행 중인 본인 담당 상담이 필요합니다.',
            },
          ]),
    ],
  };
}

export const SUPPORT_DAILY_METRICS_TOUR: Tour = {
  id: 'support-daily-metrics-v1',
  steps: [
    {
      target: 'support-metrics-period',
      title: '조회 기간 선택',
      body: '서울 날짜를 기준으로 시작일을 포함하고 종료일을 제외합니다. 최대 31일을 고른 뒤 조회를 누르세요.',
    },
    {
      target: null,
      title: '0건과 집계 없음 구분',
      body: '일별 표에서 날짜와 집계 시각을 함께 확인하세요. 0은 집계된 건수이며, 집계 없음은 그날 저장된 결과가 없음을 뜻합니다.',
    },
  ],
};

export type KnowledgeGuideAccess = 'read' | 'draft' | 'publish';

export function supportKnowledgeTour(access: KnowledgeGuideAccess): Tour {
  return {
    id: 'support-knowledge-v1',
    steps: [
      {
        target: 'support-knowledge-filters',
        title: '상담 지식 검색',
        body: '유형과 언어를 고른 뒤 검색하세요. 결과가 비면 조건을 초기화하고, 문서 제목을 열면 리비전과 내용을 확인할 수 있습니다.',
      },
      {
        target: null,
        title: '게시 상태 확인',
        body: '게시 열에서 게시 중인 리비전을 확인합니다. 새 초안을 고치는 동안에도 이전 게시본이 쓰일 수 있습니다.',
      },
      ...(access !== 'read'
        ? [
            {
              target: null,
              title: '문서 작성과 수정',
              body:
                access === 'draft'
                  ? '새 문서를 만들거나 기존 문서에서 초안을 고칩니다. 공개가 필요하면 승인·게시 권한이 있는 대표 관리자에게 넘기세요.'
                  : '새 문서를 만들거나 기존 문서에서 초안을 고칩니다. 게시 중인 문서를 바꾸려면 새 초안을 만드세요.',
            },
          ]
        : []),
      ...(access === 'publish'
        ? [
            {
              target: null,
              title: '초안 승인과 게시',
              body: '문서 상세에서 최신 초안을 확인하고 승인한 뒤 게시하세요. 게시가 완료되면 목록의 게시 상태에서 확인할 수 있습니다.',
            },
          ]
        : []),
    ],
  };
}
