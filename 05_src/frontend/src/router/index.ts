import { createRouter, createWebHashHistory, type RouteRecordRaw } from 'vue-router'
import { useAppStore } from '@/stores/app'
import { hasAccessToken, REAL_AUTH } from '@/api/client'
import { restoreSession } from '@/api/auth'
import { getPortalPreview } from '@/api/portalPreview'

// 해시 라우팅: 톰캣 컨텍스트 경로와 관계없이 새로고침해도 동작한다.
const routes: RouteRecordRaw[] = [
  { path: '/login', component: () => import('@/views/auth/LoginView.vue'), meta: { public: true, title: '로그인' } },
  // 출결 등록 앱(모바일 PWA): 화면 안에서 직접 로그인·세션 유지를 처리한다
  { path: '/checkin', component: () => import('@/views/checkin/CheckinAppView.vue'), meta: { public: true, title: '출결 등록' } },
  { path: '/signup', component: () => import('@/views/auth/SignupView.vue'), meta: { public: true, title: '학원 개설' } },
  // 학부모 포털 초대 링크 (문자로 받은 링크에서 가입)
  { path: '/portal/join', component: () => import('@/views/portal/PortalJoinView.vue'), meta: { public: true, title: '학부모 포털 가입' } },
  {
    path: '/',
    component: () => import('@/layouts/AcademyLayout.vue'),
    redirect: '/dashboard',
    children: [
      { path: 'dashboard', component: () => import('@/views/academy/DashboardView.vue'), meta: { title: '대시보드' } },
      { path: 'students', component: () => import('@/views/academy/students/StudentListView.vue'), meta: { title: '학생 관리' } },
      { path: 'students/:id', component: () => import('@/views/academy/students/StudentDetailView.vue'), meta: { title: '학생 상세' } },
      { path: 'consultations', component: () => import('@/views/academy/consultation/ConsultationView.vue'), meta: { title: '상담·입학' } },
      { path: 'classes', component: () => import('@/views/academy/classes/ClassManageView.vue'), meta: { title: '반 관리' } },
      { path: 'student-schedules', component: () => import('@/views/academy/classes/StudentScheduleView.vue'), meta: { title: '수업관리' } },
      { path: 'timetable', component: () => import('@/views/academy/classes/TimetableView.vue'), meta: { title: '시간표' } },
      { path: 'schedule', component: () => import('@/views/academy/classes/AcademyCalendarView.vue'), meta: { title: '학원 일정' } },
      { path: 'clinic', component: () => import('@/views/academy/classes/ClinicView.vue'), meta: { title: '클리닉' } },
      // 과목·강의실은 반 관리의 탭으로 합쳤다 (예전 주소 유지)
      { path: 'courses', redirect: { path: '/classes', query: { tab: 'courses' } } },
      { path: 'attendance', component: () => import('@/views/academy/attendance/AttendanceCheckView.vue'), meta: { title: '출결 체크' } },
      { path: 'attendance/stats', component: () => import('@/views/academy/attendance/AttendanceStatsView.vue'), meta: { title: '출결현황(주간)' } },
      { path: 'attendance/checkins', component: () => import('@/views/academy/attendance/CheckinBoardView.vue'), meta: { title: '등하원 현황' } },
      { path: 'attendance/students', component: () => import('@/views/academy/attendance/StudentLessonReportView.vue'), meta: { title: '출결현황(학생)' } },
      // 학습 관리: 오늘 수업 기록은 출결 체크 화면의 '오늘 학습'을 그대로 쓴다
      { path: 'learning/today', component: () => import('@/views/academy/attendance/AttendanceCheckView.vue'), props: { studyOnly: true }, meta: { title: '오늘 수업 기록' } },
      { path: 'learning/assignments', component: () => import('@/views/academy/learning/AssignmentView.vue'), meta: { title: '과제' } },
      { path: 'learning/exams', component: () => import('@/views/academy/learning/ExamView.vue'), meta: { title: '시험' } },
      // 교과과정은 학년별 진도표로 합쳤다 (예전 주소·바로가기 호환)
      { path: 'learning/curriculum', redirect: '/learning/progress-plans' },
      { path: 'learning/progress-plans', component: () => import('@/views/academy/learning/ProgressPlanView.vue'), meta: { title: '학년별 진도표' } },
      { path: 'learning/progress', component: () => import('@/views/academy/learning/StudentProgressView.vue'), meta: { title: '학생별 학습 현황' } },
      { path: 'learning/report', component: () => import('@/views/academy/learning/LearningReportView.vue'), meta: { title: '학습 리포트' } },
      { path: 'learning/unit-scores', component: () => import('@/views/academy/learning/UnitScoreView.vue'), meta: { title: '단원평가 성적표' } },
      { path: 'learning/worksheets', component: () => import('@/views/academy/learning/WorksheetListView.vue'), meta: { title: 'AI 학습지' } },
      { path: 'learning/worksheets/:id', component: () => import('@/views/academy/learning/WorksheetDetailView.vue'), meta: { title: '학습지' } },
      // 제출·채점은 과제와 AI 학습지를 한 곳에서 본다 (예전 주소 호환)
      { path: 'learning/submissions', component: () => import('@/views/academy/learning/WorksheetSubmissionsView.vue'), meta: { title: '제출·채점' } },
      { path: 'learning/events', component: () => import('@/views/academy/learning/PointEventView.vue'), meta: { title: '이벤트관리' } },
      { path: 'learning/worksheet-submissions', redirect: (to) => ({ path: '/learning/submissions', query: to.query }) },
      // 교육비 청구: 청구서·월 일괄 청구·개별 청구를 한 화면의 탭으로 (주소는 탭마다 그대로)
      { path: 'billing/invoices', component: () => import('@/views/academy/billing/InvoiceHubView.vue'), meta: { title: '교육비 청구' } },
      { path: 'billing/collect', component: () => import('@/views/academy/billing/CollectionView.vue'), meta: { title: '월별 수납' } },
      { path: 'billing/batch', component: () => import('@/views/academy/billing/InvoiceHubView.vue'), meta: { title: '교육비 청구' } },
      { path: 'billing/individual', component: () => import('@/views/academy/billing/InvoiceHubView.vue'), meta: { title: '교육비 청구' } },
      // 미납 관리·수납 내역은 월별 수납 화면의 탭으로 옮겼다 (예전 주소 호환)
      { path: 'billing/overdue', redirect: { path: '/billing/collect', query: { tab: 'overdue' } } },
      { path: 'billing/payments', redirect: { path: '/billing/collect', query: { tab: 'payments' } } },
      { path: 'billing/tuition', component: () => import('@/views/academy/billing/TuitionSettingsView.vue'), meta: { title: '교육비 관리' } },
      { path: 'billing/cash-receipts', component: () => import('@/views/academy/billing/CashReceiptView.vue'), meta: { title: '현금영수증' } },
      // 회계 관리 — 비용(지출증빙)
      { path: 'accounting/expenses', component: () => import('@/views/academy/accounting/ExpenseListView.vue'), meta: { title: '지출 관리' } },
      { path: 'accounting/import', component: () => import('@/views/academy/accounting/ExpenseImportView.vue'), meta: { title: '카드 내역 가져오기' } },
      { path: 'accounting/assets', component: () => import('@/views/academy/accounting/FixedAssetView.vue'), meta: { title: '고정자산·감가상각' } },
      { path: 'accounting/summary', component: () => import('@/views/academy/accounting/AnnualSummaryView.vue'), meta: { title: '연간 합계표' } },
      { path: 'accounting/guide', component: () => import('@/views/academy/accounting/ProofGuideView.vue'), meta: { title: '지출증빙 안내' } },
      { path: 'messages/send', component: () => import('@/views/academy/messaging/MessageSendView.vue'), meta: { title: '문자·알림톡 발송' } },
      { path: 'messages/history', component: () => import('@/views/academy/messaging/MessageHistoryView.vue'), meta: { title: '발송 이력' } },
      { path: 'notices', component: () => import('@/views/academy/messaging/NoticeView.vue'), meta: { title: '공지사항' } },
      { path: 'requests', component: () => import('@/views/academy/messaging/RequestListView.vue'), meta: { title: '요청/상담이력' } },
      { path: 'staff', component: () => import('@/views/academy/staff/StaffListView.vue'), meta: { title: '직원 목록' } },
      { path: 'staff/users', component: () => import('@/views/academy/staff/UserListView.vue'), meta: { title: '사용자' } },
      { path: 'staff/roles', component: () => import('@/views/academy/staff/RoleView.vue'), meta: { title: '권한 설정' } },
      { path: 'reports', component: () => import('@/views/academy/reports/ReportView.vue'), meta: { title: '통계·리포트' } },
      { path: 'ai-agent', component: () => import('@/views/academy/reports/AiAgentView.vue'), meta: { title: 'AI 에이전트' } },
      {
        path: 'settings',
        component: () => import('@/views/academy/settings/AcademySettingsView.vue'),
        meta: { title: '학원 정보' },
        // 알림 탭은 알림 설정으로 옮겼다 (예전 주소 /settings?tab=checkin 등)
        beforeEnter: (to) =>
          ['noti', 'checkin', 'billing-messages', 'sms-device'].includes(String(to.query.tab)) ? { path: '/settings/notifications', query: to.query } : true,
      },
      { path: 'settings/notifications', component: () => import('@/views/academy/settings/NotificationSettingsView.vue'), meta: { title: '알림 설정' } },
      { path: 'settings/attendance', component: () => import('@/views/academy/settings/AttendanceSettingsView.vue'), meta: { title: '출결 설정' } },
      { path: 'settings/ui', component: () => import('@/views/academy/settings/UiSettingsView.vue'), meta: { title: 'UI 관리' } },
      { path: 'settings/subscription', component: () => import('@/views/academy/settings/SubscriptionView.vue'), meta: { title: '구독·결제' } },
      { path: 'settings/codes', component: () => import('@/views/academy/settings/CommonCodeView.vue'), meta: { title: '공통코드' } },
    ],
  },
  {
    path: '/portal',
    component: () => import('@/layouts/PortalLayout.vue'),
    children: [
      { path: '', component: () => import('@/views/portal/PortalHomeView.vue'), meta: { title: '학부모 포털' } },
      { path: 'timetable', component: () => import('@/views/portal/PortalTimetableView.vue'), meta: { title: '시간표' } },
      { path: 'attendance', component: () => import('@/views/portal/PortalAttendanceView.vue'), meta: { title: '출결' } },
      { path: 'clinic', component: () => import('@/views/portal/PortalClinicView.vue'), meta: { title: '클리닉' } },
      { path: 'invoices', component: () => import('@/views/portal/PortalInvoiceView.vue'), meta: { title: '수납' } },
      { path: 'notices', component: () => import('@/views/portal/PortalNoticeView.vue'), meta: { title: '소통' } },
      { path: 'worksheets', component: () => import('@/views/portal/PortalWorksheetListView.vue'), meta: { title: '학습지' } },
      { path: 'worksheets/:id', component: () => import('@/views/portal/PortalWorksheetView.vue'), meta: { title: '학습지 풀기' } },
    ],
  },
  {
    path: '/platform',
    component: () => import('@/layouts/PlatformLayout.vue'),
    children: [
      { path: '', component: () => import('@/views/platform/PlatformDashboardView.vue'), meta: { title: '운영 현황' } },
      { path: 'tenants', component: () => import('@/views/platform/TenantListView.vue'), meta: { title: '학원(테넌트)' } },
      { path: 'plans', component: () => import('@/views/platform/PlanView.vue'), meta: { title: '요금제' } },
      { path: 'integrations', component: () => import('@/views/platform/IntegrationView.vue'), meta: { title: '연동 설정' } },
      { path: 'message-points', component: () => import('@/views/platform/MessagePointView.vue'), meta: { title: '메시지 포인트' } },
      { path: 'integrations/llm', component: () => import('@/views/platform/LlmIntegrationView.vue'), meta: { title: '운영사 공용 AI 키' } },
      { path: 'ai-billing', component: () => import('@/views/platform/AiBillingView.vue'), meta: { title: 'AI 사용량·과금' } },
      { path: 'inquiries', component: () => import('@/views/platform/InquiryConsoleView.vue'), meta: { title: '고객 문의' } },
    ],
  },
  { path: '/:pathMatch(.*)*', redirect: '/dashboard' },
]

export const router = createRouter({
  history: createWebHashHistory(),
  routes,
  scrollBehavior: () => ({ top: 0 }),
})

router.beforeEach(async (to) => {
  const app = useAppStore()
  if (to.meta.public) return true
  if (REAL_AUTH) {
    // 실제 인증: 메모리에 토큰이 없으면(새로고침 등) Refresh 쿠키로 세션을 복구한다
    if (!hasAccessToken() || !app.me) {
      const me = await restoreSession()
      if (!me) {
        app.logout()
        return { path: '/login', query: { redirect: to.fullPath } }
      }
      app.applyMe(me)
    }
    const operator = !!app.me?.operatorRole
    // 보호자·학생 계정은 포털만, 학원 직원은 포털 밖(포털 API는 보호자 계정에 연결된 자녀만 준다)
    const portalUser = app.session?.area === 'portal'
    if (portalUser && !to.path.startsWith('/portal')) return '/portal'
    // 직원은 '학부모 화면 미리보기'(학생 지정)로만 포털을 연다
    if (!portalUser && !operator && to.path.startsWith('/portal') && !getPortalPreview()) return '/dashboard'
    if (to.path.startsWith('/platform') && !operator) return '/dashboard'
    if (!to.path.startsWith('/platform') && !to.path.startsWith('/portal') && operator) return '/platform/integrations'
    return true
  }
  if (!app.session) return { path: '/login', query: { redirect: to.fullPath } }
  return true
})

window.addEventListener('sigma:session-expired', () => {
  // 출결 등록 앱은 화면 안에서 다시 로그인시킨다 (학생용 기기가 백오피스 로그인 화면으로 넘어가지 않게)
  if (router.currentRoute.value.path.startsWith('/checkin')) return
  useAppStore().logout()
  router.push({ path: '/login', query: { expired: '1' } })
})

router.afterEach((to) => {
  document.title = to.meta.title ? `${String(to.meta.title)} · Sigma 학원관리` : 'Sigma 학원관리'
})
