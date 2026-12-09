/** 사용자 문서 목록 (07_docs/sigma_doc.html 과 같은 순서·그룹·설명). 본문은 /docs/doc/<name>.html 에서 읽는다 */
export interface DocEntry {
  name: string
  title: string
  desc: string
}
export interface DocGroup {
  label: string
  items: DocEntry[]
}

export const DOC_GROUPS: DocGroup[] = [
  {
    label: '시작',
    items: [
      { name: '01-getting-started', title: '시작하기', desc: '학원 개설(가입), 로그인, 화면 구성, 알림, 비밀번호 변경' },
      { name: '02-dashboard', title: '대시보드', desc: '오늘 수업·출결·미납·상담 일정 등 한눈에 보기' },
    ],
  },
  {
    label: '학원 운영',
    items: [
      { name: '03-students', title: '학생 관리', desc: '학생 등록·엑셀 업로드, 학생 상세, 휴원·퇴원, 보호자 포털 초대·계정' },
      { name: '04-consultation', title: '상담·입학', desc: '문의 → 상담 예약 → 상담 완료 → 등록 전환 단계 관리' },
      { name: '05-classes', title: '수업 관리', desc: '반 관리(반, 과목·강의실), 시간표, 학원 일정' },
      { name: '06-attendance', title: '출결 관리', desc: '출결 체크, 출결현황(학생·주간), 등하원 현황, 출결 등록 앱' },
      { name: '07-learning', title: '학습 관리', desc: '오늘 수업 기록, 과제·학습지(AI 문제 생성), 제출·채점, 평가·성적, 학생별 학습 현황, 진도표' },
      { name: '08-billing', title: '수납 관리', desc: '청구서, 월 일괄·개별 청구, 미납 관리, 수납 내역, 수강료 관리' },
      { name: '09-communication', title: '커뮤니케이션', desc: '문자·알림톡 발송, 발송 이력, 공지사항, 요청/상담이력' },
      { name: '10-staff', title: '강사·직원', desc: '직원 등록·수정·중지, 메뉴별로 묶인 역할 권한 설정' },
      { name: '11-reports', title: '통계·리포트', desc: '매출·운영 지표 보기, AI 에이전트(학원 데이터 질문·학생 리포트)' },
      { name: '12-settings', title: '학원 설정', desc: '학원 정보·AI 연동, 알림 설정, UI 관리, 구독·결제, 공통코드' },
    ],
  },
  {
    label: '학부모·운영사',
    items: [
      { name: '13-parent-portal', title: '학부모 포털', desc: '가입, 시간표·출결·수납, 학습지 풀기, 요청사항, 알림' },
      { name: '14-platform-admin', title: '운영 콘솔', desc: '학원·요금제, 연동 설정, 메시지 포인트, 공용 AI 키, AI 사용량·과금, 고객 문의' },
    ],
  },
  {
    label: '참고',
    items: [{ name: '15-faq', title: '자주 묻는 질문·용어', desc: '역할별 권한 표, 자주 묻는 질문, 용어 설명' }],
  },
]

export const ALL_DOCS = DOC_GROUPS.flatMap((g) => g.items)
export const findDoc = (name: string | null) => ALL_DOCS.find((d) => d.name === name) ?? null
