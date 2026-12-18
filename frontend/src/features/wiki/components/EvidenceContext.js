import { createContext } from 'react'

/**
 * 본문의 각주와 아래쪽 근거 문서 단추가 함께 보는 상태. 위키 화면에서만 있고, 문서 미리보기처럼
 * 근거 문서 목록이 없는 곳에서는 null 이다.
 *
 * 컴포넌트를 다시 만들지 않으려고 props 가 아니라 컨텍스트로 준다 — react-markdown 에 넘기는
 * 컴포넌트가 바뀌면 본문 전체(다이어그램 포함)가 새로 그려진다.
 *
 * @type {import('react').Context<null | {byLabel: object, activeId: string|null, onSelect: (documentId: string) => void}>}
 */
export const EvidenceContext = createContext(null)
