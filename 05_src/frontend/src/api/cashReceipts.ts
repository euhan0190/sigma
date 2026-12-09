/**
 * 회계 관리 > 수납 > 현금영수증 (백엔드 com.sigma.billing.cashreceipt, 토스페이먼츠 현금영수증 API).
 * 현장에서 받은 현금·계좌이체 수납에 현금영수증을 발급·취소한다. 테스트 키(test_sk_…)로는 국세청에 실제로 발급되지 않는다.
 */
import { get, post, put } from './client'

export type ReceiptType = '소득공제' | '지출증빙'
export type ReceiptStatus = 'REQUESTED' | 'ISSUED' | 'FAILED' | 'CANCELED' | 'PARTIAL_CANCELED'

export interface CashReceipt {
  id: string
  paymentId: string | null
  orderId: string
  orderName: string
  type: ReceiptType
  /** 가린 번호 (예: 010-****-1234, 010-000-1234 (자진발급)) */
  identity: string
  amount: number
  canceledAmount: number
  testMode: boolean
  status: ReceiptStatus
  /** 토스 issueStatus: IN_PROGRESS · COMPLETED · FAILED */
  issueStatus: string | null
  issueNumber: string | null
  receiptUrl: string | null
  failureMessage: string | null
  requestedAt: string
  canceledAt: string | null
  studentName: string | null
}

export interface ReceiptCandidate {
  paymentId: string
  paidAt: string
  method: 'CASH' | 'TRANSFER'
  amount: number
  studentName: string
  invoiceNo: string
  title: string
  /** 기본 보호자 휴대폰 (가림). 없으면 자진발급 */
  guardianPhone: string | null
  /** 예전 방식(체크만)으로 발행 표시한 건 */
  manualIssued: boolean
  receipt: CashReceipt | null
}

export interface CashReceiptSettings {
  enabled: boolean
  keyConfigured: boolean
  keyLast4: string | null
  testMode: boolean | null
  keyUpdatedAt: string | null
  defaultType: ReceiptType
  status: 'OFF' | 'NOT_TESTED' | 'OK' | 'ERROR'
  lastTestedAt: string | null
  lastTestMessage: string | null
}

export interface IssueRequest {
  paymentId?: string | null
  amount?: number | null
  orderName?: string | null
  type?: ReceiptType | null
  /** 휴대폰·현금영수증카드·사업자번호. 비우면 보호자 휴대폰 → 없으면 자진발급 */
  identity?: string | null
}

export const RECEIPT_STATUS: Record<ReceiptStatus, { label: string; tone: 'good' | 'warning' | 'critical' | 'neutral' | 'info' }> = {
  REQUESTED: { label: '발급 요청', tone: 'info' },
  ISSUED: { label: '발급 완료', tone: 'good' },
  FAILED: { label: '발급 실패', tone: 'critical' },
  CANCELED: { label: '취소', tone: 'neutral' },
  PARTIAL_CANCELED: { label: '부분 취소', tone: 'warning' },
}

export const getCashReceiptSettings = () => get<CashReceiptSettings>('/academy/cash-receipts/settings')
export const saveCashReceiptSettings = (body: { enabled: boolean; defaultType: ReceiptType; secretKey?: string | null }) =>
  put<CashReceiptSettings>('/academy/cash-receipts/settings', body)
export const testCashReceiptSettings = () => post<{ ok: boolean; message: string }>('/academy/cash-receipts/settings/test', {})
export const listCashReceipts = (month: string) => get<CashReceipt[]>(`/academy/cash-receipts?month=${month}`)
export const listReceiptCandidates = (month: string) => get<ReceiptCandidate[]>(`/academy/cash-receipts/candidates?month=${month}`)
export const issueCashReceipt = (body: IssueRequest) => post<CashReceipt>('/academy/cash-receipts', body)
export const cancelCashReceipt = (id: string, amount?: number | null) => post<CashReceipt>(`/academy/cash-receipts/${id}/cancel`, amount ? { amount } : {})
export const refreshCashReceipts = (month: string) => post<{ checked: number; updated: number }>(`/academy/cash-receipts/refresh?month=${month}`, {})
