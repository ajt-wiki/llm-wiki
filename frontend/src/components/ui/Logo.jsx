// 로고. 색인 탭이 차례로 보이는 서류 세 장이다. 장식이라 화면 낭독기는 읽지 않는다.
// 모양을 바꾸면 public/favicon.svg 도 같이 바꾼다.
export default function Logo({ className }) {
  return (
    <svg viewBox="4 4 40 40" className={className} aria-hidden="true">
      <path
        d="M5 8.5A3.5 3.5 0 0 1 8.5 5h8A3.5 3.5 0 0 1 20 8.5V12h19.5a3.5 3.5 0 0 1 3.5 3.5V30H5z"
        fill="#a9c1ec"
      />
      <path
        d="M5 23.5A3.5 3.5 0 0 1 8.5 20H17v-1a3.5 3.5 0 0 1 3.5-3.5h7A3.5 3.5 0 0 1 31 19v1h8.5a3.5 3.5 0 0 1 3.5 3.5V36H5z"
        fill="#5679bd"
      />
      <path
        d="M5 34.5A3.5 3.5 0 0 1 8.5 31H29v-1.5a3.5 3.5 0 0 1 3.5-3.5h7a3.5 3.5 0 0 1 3.5 3.5v10a3.5 3.5 0 0 1-3.5 3.5h-31A3.5 3.5 0 0 1 5 39.5z"
        fill="#1c2f55"
      />
    </svg>
  )
}
