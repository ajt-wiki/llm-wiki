import { useQueries } from '@tanstack/react-query'
import { qk } from '@/shared/api/queryKeys'
import { fetchInquiries } from './api'
import { INQUIRY_STATUS_FILTERS, toInquiryStatusParam } from './statusFilter'

// 탭마다 적을 개수. 어느 탭을 보고 있든 세 개수가 모두 보여야 하므로 목록과 따로, 개수만 묻는다.
// params 에는 목록과 같은 조건(내가 쓴 것, 맡은 것, 찾는 말)을 준다.
export function useInquiryTabs(params, filters = INQUIRY_STATUS_FILTERS) {
  const counts = useQueries({
    queries: filters.map(({ value }) => {
      const countParams = { ...params, status: toInquiryStatusParam(value), page: 1, size: 1 }
      return { queryKey: qk.inquiries.list(countParams), queryFn: () => fetchInquiries(countParams) }
    }),
  })
  return filters.map((tab, index) => ({ ...tab, count: counts[index].data?.totalCount }))
}
