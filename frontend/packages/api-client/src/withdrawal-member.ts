/**
 * 회원 탈퇴(`POST /api/v1/members/me/withdrawal`)에서 화면이 "탈퇴할 계정" 으로 보인 회원 아이디(#1935).
 * BFF 가 실제로 보낼 access 토큰의 회원과 맞는지 보고, 게이트웨이로는 넘기지 않는다.
 */
export const WITHDRAWAL_MEMBER_HEADER = 'x-cf-withdrawal-member';
