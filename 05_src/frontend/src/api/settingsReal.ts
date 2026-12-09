/**
 * 학원 설정·구독·통계, 운영 콘솔 — 실제 백엔드 API (com.sigma.settings, com.sigma.platform).
 * 응답은 예시 데이터 함수(api/admin.ts, api/platform.ts)와 같은 형태다. 설계: 03_design/04_screens/01_real-data-connection.md
 */
import { get, post, put } from './client'
import type { MonthlySales, MonthlyStudents, Plan, Tenant, TenantStatus } from './types'

// ---------------------------------------------------------------- 학원 정보
export interface AcademyProfile {
  name: string
  branch: string
  owner: string
  businessNo: string
  academyRegNo: string
  address: string
  phone: string
  planCode?: string
  status?: string
}
export const getAcademyProfile = () => get<AcademyProfile>('/academy/settings/profile')
export const saveAcademyProfile = (p: AcademyProfile) =>
  put<AcademyProfile>('/academy/settings/profile', { name: p.name, branch: p.branch, owner: p.owner, businessNo: p.businessNo, academyRegNo: p.academyRegNo, address: p.address, phone: p.phone })

// ---------------------------------------------------------------- 자동 알림 규칙
export interface NotificationRule {
  code: string
  label: string
  desc: string
  enabled: boolean
  option: string
  /** 등원·하원 알림: '등하원 알림' 탭에서 설정 */
  managedByCheckin: boolean
}
export const getNotificationRules = () => get<NotificationRule[]>('/academy/settings/notification-rules')
export const saveNotificationRule = (code: string, enabled: boolean, option?: number) =>
  put<NotificationRule[]>('/academy/settings/notification-rules', { code, enabled, option })

// ---------------------------------------------------------------- 구독
export interface SubscriptionView {
  plan: Plan
  plans: Plan[]
  status: 'TRIAL' | 'ACTIVE' | 'PAST_DUE' | 'SUSPENDED' | 'CANCELED'
  billingCycle: 'MONTHLY' | 'YEARLY'
  price: number
  currentPeriodEnd: string
  cardDisplay: string | null
  usage: { students: number; studentLimit: number | null; staff: number; staffLimit: number | null; points: number }
  history: { id: string; period: string; amount: number; status: string; paidAt: string | null }[]
}
export const getSubscription = () => get<SubscriptionView>('/academy/subscription')
export const changePlan = (code: Plan['code']) => post<SubscriptionView>('/academy/subscription/change', { code })

/** 정기결제 상태 (FR-PA-013, 014). gateway가 없으면 결제사 연동 전 */
export interface SubscriptionBilling {
  gateway: string | null
  billingEnabled: boolean
  status: SubscriptionView['status']
  cardDisplay: string | null
  cancelAtPeriodEnd: boolean
  currentPeriodEnd: string | null
  suspendAt: string | null
  outstanding: { invoiceId: string; amount: number; failures: number; nextRetryAt: string | null; lastFailure: string | null } | null
}
export const getSubscriptionBilling = () => get<SubscriptionBilling>('/academy/subscription/billing')
export const registerPaymentMethod = (billingKey: string) => put<SubscriptionBilling>('/academy/subscription/payment-method', { billingKey })
export const scheduleCancel = (cancel: boolean) => post<SubscriptionBilling>('/academy/subscription/cancel', { cancel })

// ---------------------------------------------------------------- 통계
export interface Reports {
  monthlySales: MonthlySales[]
  monthlyStudents: MonthlyStudents[]
  billed: number
  paid: number
  discount: number
  byGrade: { grade: string; count: number }[]
  withdrawReasons: { reason: string; count: number }[]
  teacherLoad: { name: string; subject: string; students: number; classes: number }[]
  paymentMethods: { method: string; amount: number }[]
  leadSources: { source: string; total: number; converted: number }[]
  classAttendance: { name: string; rate: number; fill: number; subject: string }[]
  multiClassStudents: number
}
export const getReports = () => get<Reports>('/academy/reports')

// ---------------------------------------------------------------- 운영 콘솔
export interface PlatformDashboard {
  mrr: number
  arr: number
  mrrGrowth: number
  tenants: number
  byStatus: { status: TenantStatus; count: number }[]
  byPlan: { plan: string; count: number; mrr: number }[]
  churnRate: number
  mrrSeries: { month: string; mrr: number; newMrr: number; churnedMrr: number }[]
  pastDue: Tenant[]
  totalStudents: number
  recent: Tenant[]
}
export const getPlatformDashboard = () => get<PlatformDashboard>('/platform/dashboard')
export const listTenants = () => get<Tenant[]>('/platform/tenants')
export const setTenantStatus = (id: string, status: TenantStatus) => put<void>(`/platform/tenants/${id}/status`, { status })
export const listPlans = () => get<Plan[]>('/platform/plans')
export const updatePlan = (code: Plan['code'], patch: Partial<Pick<Plan, 'monthlyPrice' | 'yearlyPrice'>>) => put<void>(`/platform/plans/${code}`, patch)
