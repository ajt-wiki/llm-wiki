import { useState } from 'react'
import { Pause, Play } from 'lucide-react'
import { cn } from '@/shared/lib/cn'
import CalendarStory from './CalendarStory'
import WikiStory from './WikiStory'
import './AuthScene.css'

const SCENES = [
  { lines: ['흩어진 회사 자료를', '위키 하나로 정리합니다'], Story: WikiStory },
  { lines: ['파일 속 일정을 찾아', '달력 하나로 모읍니다'], Story: CalendarStory },
]

// 로그인 화면의 그림. 위키와 일정, 두 장면을 천천히 되풀이한다.
// 장면의 길이와 차례는 모두 AuthScene.css 에 있다. 장면 시계(scene-clock)가 끝나면 다음 장면을 새로 그린다.
// 시계도 CSS 움직임이라, 멈추거나 창을 가리면 그림과 함께 멈춘다. 움직임을 줄인 설정에서는 시계가 돌지 않아
// 정리된 위키가 그대로 보인다.
export default function AuthScene() {
  const [round, setRound] = useState(0)
  const [paused, setPaused] = useState(false)
  const { lines, Story } = SCENES[round % SCENES.length]
  const PauseIcon = paused ? Play : Pause

  return (
    <>
      <button
        type="button"
        aria-label={paused ? '그림 다시 움직이기' : '그림 멈추기'}
        title={paused ? '다시 움직이기' : '멈추기'}
        onClick={() => setPaused((value) => !value)}
        className="focus-ring absolute top-11 right-10 grid size-9 cursor-pointer place-items-center rounded-lg text-slate-500 transition-colors hover:bg-white/70 hover:text-slate-900 motion-reduce:hidden short:top-7 xl:right-14"
      >
        <PauseIcon className="size-4" />
      </button>

      <p className="sr-only">흩어진 회사 자료를 위키 하나로, 파일 속 일정을 달력 하나로 정리합니다.</p>

      <div
        key={round}
        aria-hidden="true"
        className={cn('scene flex min-h-0 flex-1 flex-col', round > 0 && 'scene-again', paused && 'scene-paused')}
        onAnimationEnd={(event) => {
          if (event.animationName === 'scene-clock') setRound((value) => value + 1)
        }}
      >
        <p className="scene-heading mt-[clamp(1.5rem,7vh,7rem)] text-4xl leading-snug font-extrabold tracking-tight text-primary-800 short:mt-7 short:text-3xl short:leading-snug 2xl:text-5xl 2xl:leading-snug">
          {lines[0]}
          <br />
          {lines[1]}
        </p>
        <div className="scene-stage @container relative mt-[clamp(3.25rem,8.5vh,6.5rem)] flex-1 short:mt-12 min-[2200px]:[zoom:1.35]">
          <Story />
        </div>
      </div>
    </>
  )
}
