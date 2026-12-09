/**
 * 청구·수납과 대시보드 지표 — 실제 백엔드 API (com.sigma.billing.invoice, com.sigma.settings.DashboardController).
 * 응답은 예시 데이터 함수(api/billing.ts, api/academy.ts getDashboard)와 같은 형태다.
 */
import { get, post } from './client'
import type { BatchPreviewRow, InvoiceRow, OverdueRow } from './billing'
import type { DashboardData } from './academy'
import type { InvoiceStatus, PaymentMethod } from './types'

export function listInvoices(filter: { month?: string; status?: InvoiceStatus | null; q?: string } = {}) {
  const p = new URLSearchParams()
  if (filter.month) p.set('month', filter.month)
  if (filter.status) p.set('status', filter.status)
  if (filter.q) p.set('q', filter.q)
  return get<InvoiceRow[]>(`/academy/invoices?${p}`)
}
export const listBillingMonths = () => get<string[]>('/academy/invoices/months')
export const previewMonthlyBatch = (month: string) => get<BatchPreviewRow[]>(`/academy/invoices/batch/preview?month=${month}`)
export const runMonthlyBatch = (month: string, dueDate: string, sendNow: boolean, studentIds?: string[]) =>
  post<{ created: number; skipped: number; total: number; sent: number }>('/academy/invoices/batch', { month, dueDate, sendNow, studentIds })
export const sendInvoices = (ids: string[]) => post<number>('/academy/invoices/send', { ids })
export const remindInvoices = (studentIds: string[]) => post<number>('/academy/invoices/remind', { studentIds })
export const recordOfflinePayment = (invoiceId: string, method: PaymentMethod, amount: number, paidAt: string) =>
  post<void>(`/academy/invoices/${invoiceId}/payments`, { method, amount, paidAt })
export const cancelInvoice = (invoiceId: string) => post<void>(`/academy/invoices/${invoiceId}/cancel`)
export const listOverdue = () => get<OverdueRow[]>('/academy/invoices/overdue')

export interface PaymentRow {
  id: string
  invoiceId: string
  studentId: string
  method: PaymentMethod
  channel: 'ONLINE' | 'OFFLINE'
  amount: number
  paidAt: string
  status: 'PAID' | 'CANCELED'
  studentName: string
  invoiceNo: string
  title: string
  /** 현금영수증 발행 여부 */
  cashReceipt?: boolean
}
export const listPayments = (month?: string) => get<PaymentRow[]>(`/academy/payments${month ? `?month=${month}` : ''}`)

export const getDashboard = () => get<DashboardData>('/academy/dashboard')
