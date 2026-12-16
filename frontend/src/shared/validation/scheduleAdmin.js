import { z } from 'zod'
import { SCHEDULE_VISIBILITY } from '@/shared/constants/enums'

// 관리자 일정 등록 스키마. 공개 범위는 전체(all) 또는 공간(space)이고, 공간이면 하나 이상 골라야 한다.
export const adminScheduleFormSchema = z
  .object({
    title: z.string().min(1, '제목을 입력해 주세요.').max(200, '제목은 200자 이하여야 합니다.'),
    visibilityType: z.enum([SCHEDULE_VISIBILITY.ALL, SCHEDULE_VISIBILITY.SPACE], {
      message: '공개 범위를 선택해 주세요.',
    }),
    scopeKeys: z.array(z.string()).default([]),
    startAt: z.string().min(1, '시작 일시를 선택해 주세요.'),
    endAt: z.string().min(1, '종료 일시를 선택해 주세요.'),
    location: z.string().max(200).optional().or(z.literal('')),
    content: z.string().optional().or(z.literal('')),
  })
  .refine((v) => new Date(v.endAt) >= new Date(v.startAt), {
    path: ['endAt'],
    message: '종료 일시는 시작 일시 이후여야 합니다.',
  })
  .refine((v) => v.visibilityType !== SCHEDULE_VISIBILITY.SPACE || v.scopeKeys.length > 0, {
    path: ['scopeKeys'],
    message: '공개할 공간을 하나 이상 골라 주세요.',
  })
