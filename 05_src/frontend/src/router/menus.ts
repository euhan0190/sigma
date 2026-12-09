import type { Component } from 'vue'
import {
  BookOpen,
  Bot,
  CalendarCheck,
  ChartColumn,
  Coins,
  Crown,
  Headset,
  KeyRound,
  Layers,
  LayoutDashboard,
  MessageSquareText,
  MessagesSquare,
  Receipt,
  School,
  Send,
  Settings,
  UserCog,
  Users,
} from '@lucide/vue'

/** 사이드바 메뉴. id는 01_specs/01_menu-structure.md의 메뉴 ID */
export interface MenuNode {
  id: string
  label: string
  icon?: Component
  to?: string
  /** 같은 메뉴로 표시할 다른 화면 주소 (한 메뉴 안의 탭 화면) */
  also?: string[]
  badge?: string
  /** 하위 메뉴 묶음 제목 (예: 회계 관리 > 수납 · 경비). 같은 값이 이어진 항목을 한 묶음으로 보여 준다 */
  section?: string
  children?: MenuNode[]
}

export const academyMenu: MenuNode[] = [
  // 대시보드(M-AC-01)는 상단 로고로 들어가므로 메뉴에 두지 않는다
  { id: 'M-AC-02', label: '학생 관리', icon: Users, to: '/students' },
  { id: 'M-AC-03', label: '상담·입학', icon: MessagesSquare, to: '/consultations' },
  {
    id: 'M-AC-04',
    label: '수업 관리',
    icon: Layers,
    children: [
      { id: 'M-AC-04-1', label: '반 관리', to: '/classes' },
      { id: 'M-AC-04-5', label: '수업관리', to: '/student-schedules' },
      { id: 'M-AC-04-2', label: '시간표', to: '/timetable' },
      { id: 'M-AC-04-3', label: '학원 일정', to: '/schedule' },
      { id: 'M-AC-04-4', label: '클리닉', to: '/clinic' },
    ],
  },
  {
    id: 'M-AC-05',
    label: '출결 관리',
    icon: CalendarCheck,
    children: [
      { id: 'M-AC-05-1', label: '출결 체크', to: '/attendance' },
      { id: 'M-AC-05-4', label: '출결현황(학생)', to: '/attendance/students' },
      { id: 'M-AC-05-2', label: '출결현황(주간)', to: '/attendance/stats' },
      { id: 'M-AC-05-3', label: '등하원 현황', to: '/attendance/checkins' },
    ],
  },
  {
    id: 'M-AC-06',
    label: '학습 관리',
    icon: BookOpen,
    children: [
      // 업무 순서: 수업 기록 → 과제 내기 → 제출 확인 → 평가 → 학생별 결과, 기본 설정(진도표)은 맨 아래
      { id: 'M-AC-06-9', label: '오늘 수업 기록', to: '/learning/today' },
      { id: 'M-AC-06-1', label: '과제·학습지', to: '/learning/assignments', also: ['/learning/worksheets'] },
      { id: 'M-AC-06-5', label: '제출·채점', to: '/learning/submissions' },
      { id: 'M-AC-06-2', label: '평가·성적', to: '/learning/exams', also: ['/learning/unit-scores'] },
      { id: 'M-AC-06-7', label: '학생별 학습 현황', to: '/learning/progress', also: ['/learning/report'] },
      { id: 'M-AC-06-3', label: '진도표 설정', to: '/learning/progress-plans' },
      { id: 'M-AC-06-10', label: '이벤트관리', to: '/learning/events' },
    ],
  },
  {
    id: 'M-AC-07',
    label: '회계 관리',
    icon: Receipt,
    children: [
      // 수납(수입): 수납 → 청구 → 교육비 기준 → 현금영수증
      { id: 'M-AC-07-7', section: '수납', label: '월별 수납', to: '/billing/collect' },
      // 청구서·월 일괄 청구·개별 청구를 한 메뉴의 탭으로 (예전 M-AC-07-2·07-6)
      { id: 'M-AC-07-1', section: '수납', label: '교육비 청구', to: '/billing/invoices', also: ['/billing/batch', '/billing/individual'] },
      { id: 'M-AC-07-5', section: '수납', label: '교육비 관리', to: '/billing/tuition' },
      { id: 'M-AC-07-14', section: '수납', label: '현금영수증', to: '/billing/cash-receipts' },
      // 경비(비용): 5월 종합소득세 신고 준비 (지출증빙)
      { id: 'M-AC-07-10', section: '경비', label: '지출 관리', to: '/accounting/expenses', also: ['/accounting/guide'] },
      { id: 'M-AC-07-11', section: '경비', label: '카드 내역 가져오기', to: '/accounting/import' },
      { id: 'M-AC-07-12', section: '경비', label: '고정자산·감가상각', to: '/accounting/assets' },
      { id: 'M-AC-07-13', section: '경비', label: '연간 합계표', to: '/accounting/summary' },
    ],
  },
  {
    id: 'M-AC-08',
    label: '커뮤니케이션',
    icon: Send,
    children: [
      { id: 'M-AC-08-1', label: '문자·알림톡 발송', to: '/messages/send' },
      { id: 'M-AC-08-2', label: '발송 이력', to: '/messages/history' },
      { id: 'M-AC-08-3', label: '공지사항', to: '/notices' },
      { id: 'M-AC-08-4', label: '요청/상담이력', to: '/requests' },
    ],
  },
  {
    id: 'M-AC-09',
    label: '사용자·권한',
    icon: UserCog,
    children: [
      { id: 'M-AC-09-1', label: '직원 목록', to: '/staff' },
      { id: 'M-AC-09-3', label: '사용자', to: '/staff/users' },
      { id: 'M-AC-09-2', label: '권한 설정', to: '/staff/roles' },
    ],
  },
  { id: 'M-AC-10', label: '통계·리포트', icon: ChartColumn, to: '/reports' },
  // 학원 자체 LLM 키가 없으면 숨긴다 (AcademyLayout)
  { id: 'M-AC-12', label: 'AI 에이전트', icon: Bot, to: '/ai-agent' },
  {
    id: 'M-AC-11',
    label: '학원 설정',
    icon: Settings,
    children: [
      { id: 'M-AC-11-1', label: '학원 정보', to: '/settings' },
      { id: 'M-AC-11-4', label: '알림 설정', to: '/settings/notifications' },
      { id: 'M-AC-11-6', label: '출결 설정', to: '/settings/attendance' },
      { id: 'M-AC-11-5', label: 'UI 관리', to: '/settings/ui' },
      { id: 'M-AC-11-2', label: '구독·결제', to: '/settings/subscription' },
      { id: 'M-AC-11-3', label: '공통코드', to: '/settings/codes' },
    ],
  },
]

export const platformMenu: MenuNode[] = [
  { id: 'M-PA-01', label: '운영 현황', icon: LayoutDashboard, to: '/platform' },
  { id: 'M-PA-02', label: '학원(테넌트)', icon: School, to: '/platform/tenants' },
  { id: 'M-PA-03', label: '요금제', icon: Crown, to: '/platform/plans' },
  { id: 'M-PA-06-5', label: '연동 설정', icon: KeyRound, to: '/platform/integrations' },
  { id: 'M-PA-06-8', label: '메시지 포인트', icon: MessageSquareText, to: '/platform/message-points' },
  { id: 'M-PA-06-6', label: '공용 AI 키', icon: Bot, to: '/platform/integrations/llm' },
  { id: 'M-PA-06-7', label: 'AI 사용량·과금', icon: Coins, to: '/platform/ai-billing' },
  { id: 'M-PA-07', label: '고객 문의', icon: Headset, to: '/platform/inquiries' },
]
