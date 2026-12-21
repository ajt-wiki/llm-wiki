import { describe, expect, it } from 'vitest'
import { getPageTitle, navGroupsFor } from './navConfig'

const labelsOf = (groups) => groups.map((group) => [group.label, group.items.map((item) => item.label)])

describe('navGroupsFor', () => {
  it('관리하는 공간이 없으면 이름 없는 공통 메뉴만 보인다', () => {
    const groups = navGroupsFor({ isSuperAdmin: false, managesAnySpace: false })
    expect(labelsOf(groups)).toEqual([[null, ['홈', '위키', '달력', '내 자료', '공간', '문의하기']]])
  })

  it('「공간」 옆 숫자는 들어가기 요청이라고 읽어 준다', () => {
    const [common] = navGroupsFor({ isSuperAdmin: false, managesAnySpace: false })
    expect(common.items.find((item) => item.to === '/spaces').badgeLabel).toBe('들어가기 요청')
  })

  it('공간 관리자에게는 「관리」 묶음이 더해진다', () => {
    const groups = navGroupsFor({ isSuperAdmin: false, managesAnySpace: true })
    expect(groups.map((group) => group.label)).toEqual([null, '관리'])
  })

  it('공간 관리자에게는 누를 것 없는 직원 목록을 보이지 않는다', () => {
    // 공간에 사람을 넣는 일은 「공간」 화면의 「사람 넣기」에서 찾아 넣는다.
    const groups = navGroupsFor({ isSuperAdmin: false, managesAnySpace: true })
    expect(groups[1].items.map((item) => item.label)).not.toContain('직원')
  })

  it('최고관리자는 「관리」에서 직원 목록과 가입 신청을 본다', () => {
    const groups = navGroupsFor({ isSuperAdmin: true, managesAnySpace: true })
    expect(groups[1].items.map((item) => item.label)).toContain('직원')
  })

  it('최고관리자만 쓰는 메뉴는 「회사 설정」으로 따로 묶는다', () => {
    const groups = navGroupsFor({ isSuperAdmin: true, managesAnySpace: true })
    expect(groups.map((group) => group.label)).toEqual([null, '관리', '회사 설정'])
    expect(groups[2].items.map((item) => item.label)).toEqual(['부서 관리', '저장 공간'])
  })
})

describe('getPageTitle', () => {
  it('문서 관리의 세 화면은 아래 탭이 구분하므로 제목은 같다', () => {
    const paths = ['/admin/documents', '/admin/documents/source', '/admin/documents/summaries']
    expect(paths.map(getPageTitle)).toEqual(['문서 관리', '문서 관리', '문서 관리'])
  })

  it('공간 찾기는 공간 구성원 화면과 제목이 다르다', () => {
    expect(getPageTitle('/spaces/find')).toBe('공간 찾기')
    expect(getPageTitle('/spaces/S-hr')).toBe('공간 구성원')
  })

  it('찾은 결과와 달력에도 제목이 있다', () => {
    expect(getPageTitle('/search')).toBe('찾은 결과')
    expect(getPageTitle('/calendar')).toBe('달력')
  })
})
