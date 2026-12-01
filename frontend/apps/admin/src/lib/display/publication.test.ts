import { describe, expect, it } from 'vitest';
import { unchangedRequest } from './form';
import { isLiveRequest, savedMainMode } from './publication';
import { mediaItem, section } from './test-fixtures';

const NOW = '2026-12-01T15:00:00Z';
const FUTURE = '2026-12-01T15:00:01Z';
const now = Date.parse(NOW);
const request = unchangedRequest(section('STORY', { visible: true }), {});

describe('savedMainMode', () => {
  it('저장 상태에서 지금 노출 중인 섹션이 없으면 기본 화면이다', () => {
    expect(savedMainMode([])).toBe('default');
    expect(
      savedMainMode([
        section('STORY', {}, 'HIDDEN'),
        section('STORY', {}, 'SCHEDULED'),
        section('STORY', {}, 'ENDED'),
      ]),
    ).toBe('default');
    expect(savedMainMode([section('STORY')])).toBe('custom');
  });

  it('고객 메인이 건너뛰는 빈 스토리는 LIVE라도 제외한다', () => {
    const blank = section('STORY', { title: null, body: null, items: [] });
    expect(savedMainMode([blank])).toBe('default');
    expect(savedMainMode([{ ...blank, body: '본문' }])).toBe('custom');
    expect(savedMainMode([{ ...blank, items: [mediaItem()] }])).toBe('custom');
  });

  it('서버 상태를 모르면 기본 화면으로 단정하지 않는다', () => {
    const unknown = section('STORY', {
      liveStatus: { code: 'NEW_STATUS', name: '', description: '' },
    });
    expect(savedMainMode([unknown])).toBe('unknown');
    expect(savedMainMode([unknown, section('STORY')])).toBe('custom');
  });
});

describe('isLiveRequest', () => {
  it('시작을 포함하고 종료를 제외한다', () => {
    expect(isLiveRequest({ ...request, startAt: NOW, endAt: FUTURE }, now)).toBe(true);
    expect(isLiveRequest({ ...request, startAt: FUTURE }, now)).toBe(false);
    expect(isLiveRequest({ ...request, endAt: NOW }, now)).toBe(false);
  });

  it('숨김·잘못된 날짜·빈 스토리는 현재 노출을 만들지 않는다', () => {
    expect(isLiveRequest({ ...request, visible: false }, now)).toBe(false);
    expect(isLiveRequest({ ...request, startAt: 'invalid' }, now)).toBe(false);
    expect(isLiveRequest({ ...request, title: null, body: null, items: [] }, now)).toBe(false);
  });
});
