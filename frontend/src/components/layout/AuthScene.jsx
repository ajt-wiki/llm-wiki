import { FileText } from 'lucide-react'
import { cn } from '@/shared/lib/cn'
import './AuthScene.css'

// 흩어진 파일들. 자료가 정리되지 않은 회사에서 흔히 보는 이름이다.
// x, y, tilt 는 근거 문서 자리에서 얼마나 떨어져 흩어져 있다가 들어오는지다.
const FILES = [
  { name: '취업규칙_최종.pdf', x: '1cqw', y: '-272px', tilt: '-5deg' },
  { name: '연차안내(수정)2.docx', x: '-7cqw', y: '-228px', tilt: '4deg' },
  { name: '휴가공지_진짜최종.pdf', x: '9cqw', y: '-196px', tilt: '3deg' },
  { name: '2025 휴가 정리.txt', x: '1cqw', y: '-128px', tilt: '-4deg' },
]

// source 는 그 문장이 나온 파일의 번호(위 목록 순서)다. 파일이 꽂힐 때 그 문장이 나타난다.
const SECTIONS = [
  {
    title: '연차',
    lines: [
      { text: '1년 동안 80% 넘게 출근하면 15일이 생깁니다.', source: 1 },
      { text: '입사 첫해에는 한 달을 개근할 때마다 하루씩 생깁니다.', source: 2 },
    ],
  },
  {
    title: '신청하는 방법',
    lines: [
      { text: '쉬는 날 3일 전까지 팀장에게 신청합니다.', source: 3 },
      { text: '급한 일이면 당일 아침에 알리고 나중에 신청합니다.', source: 4 },
    ],
  },
  {
    title: '남은 연차',
    lines: [{ text: '그해에 쓰지 못한 연차는 다음 해로 넘어가지 않습니다.', source: 4 }],
    tallOnly: true,
  },
]

const SLOTS = 'grid grid-cols-2 gap-2'
const PAPER_PADDING = 'px-6 xl:px-8'

function Number({ children, className }) {
  return (
    <span
      className={cn(
        'grid h-[18px] min-w-[18px] place-items-center rounded bg-primary-100 px-1 text-xs leading-none font-bold text-slate-900',
        className,
      )}
    >
      {children}
    </span>
  )
}

// 로그인 화면의 그림. 흩어진 파일이 위키 한 장의 근거 문서로 들어가고, 파일마다 그 파일에서 나온 문장이 적힌다.
// 한 번만 움직이고 멈춘다. 옆에서 이메일과 비밀번호를 적는 동안 계속 움직이면 눈에 걸린다.
// 움직임이 없거나 줄인 설정에서는 정리된 위키가 처음부터 보인다.
export default function AuthScene({ className }) {
  return (
    <div className={cn('@container relative', className)} aria-hidden="true">
      <div className="scene-paper absolute inset-0">
        <span className="absolute bottom-full left-0 rounded-t-lg bg-primary-600 px-4 pt-1.5 pb-1 text-sm font-bold text-white">
          인사 규정
        </span>
        <div className="h-full rounded-tr-lg bg-white" />
      </div>

      <div className={cn('relative pt-7 pb-8 short:pt-5 short:pb-6', PAPER_PADDING)}>
        <div className="scene-paper">
          <p className="text-2xl font-extrabold tracking-tight text-slate-900">휴가 규정</p>
          {SECTIONS.map(({ title, lines, tallOnly }) => (
            <div key={title} className={cn('mt-4 short:mt-3 tall:mt-5', tallOnly && 'hidden tall:block')}>
              <p className="text-base font-bold text-slate-900">{title}</p>
              {lines.map(({ text, source }) => (
                <p
                  key={text}
                  data-cites={source}
                  className="scene-line mt-1 text-[0.9375rem] leading-relaxed text-slate-700 tall:text-base"
                  style={{ '--i': source - 1 }}
                >
                  <span className="scene-ink">{text}</span>
                  <Number className="ml-1.5 inline-grid align-[-1px]">{source}</Number>
                </p>
              ))}
            </div>
          ))}
          <p className="mt-5 border-t border-slate-200 pt-4 short:mt-4 short:pt-3 text-sm font-bold text-slate-900">근거 문서</p>
          <div className={cn('mt-2.5', SLOTS)}>
            {FILES.map(({ name }) => (
              <span key={name} className="h-10 rounded-lg border border-dashed border-slate-300" />
            ))}
          </div>
        </div>

        {/* 종이와 따로 움직여야 해서 빈자리 위에 겹쳐 둔다. */}
        <ul className={cn('absolute inset-x-0 bottom-8 short:bottom-6', SLOTS, PAPER_PADDING)}>
          {FILES.map(({ name, x, y, tilt }, index) => (
            <li
              key={name}
              data-source={index + 1}
              className="scene-file flex h-10 min-w-0 items-center gap-2 rounded-lg border border-slate-300 bg-white px-3 text-sm font-semibold text-slate-900"
              style={{ '--i': index, '--x': x, '--y': y, '--tilt': tilt }}
            >
              <span className="grid shrink-0 place-items-center *:col-start-1 *:row-start-1">
                <FileText className="scene-file-icon size-[18px] text-slate-500 opacity-0" />
                <Number className="scene-file-number">{index + 1}</Number>
              </span>
              <span className="truncate">{name}</span>
            </li>
          ))}
        </ul>
      </div>
    </div>
  )
}
