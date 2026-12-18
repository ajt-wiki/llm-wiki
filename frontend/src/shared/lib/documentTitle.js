import { useEffect } from 'react'

const SERVICE_NAME = 'AJT'

/** 브라우저 탭에 적을 제목. 여러 탭을 열어 두어도 구분되게 화면 이름을 앞에 적는다. */
export const documentTitle = (name) => (name && name !== SERVICE_NAME ? `${name} - ${SERVICE_NAME}` : SERVICE_NAME)

/** name 이 undefined 면 손대지 않는다(안쪽 화면이 정한다). */
export function useDocumentTitle(name) {
  useEffect(() => {
    if (name === undefined) return
    document.title = documentTitle(name)
  }, [name])
}
