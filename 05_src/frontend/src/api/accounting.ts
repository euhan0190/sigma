/**
 * 회계 관리 — 지출(경비)·증빙·고정자산·연간 합계표 (백엔드 com.sigma.billing.expense).
 * 5월 종합소득세 신고 때 간편장부·필요경비 명세에 옮겨 적을 장부를 만드는 도구다. 세액은 계산하지 않는다.
 * 증빙 기준 문구는 국세청 일반 기준과 세무 안내 자료를 정리한 것으로, 신고 전 세무사·국세청(126) 확인을 권한다.
 */
import { del, get, getBlob, post, postForm, put } from './client'
import type { GridBulkResult, GridSaveRow } from '@/components/GridEditor.vue'

export type PayMethod = 'OWN_CARD' | 'SPOUSE_CARD' | 'TRANSFER' | 'CASH' | 'OTHER'
export type ProofType = 'CARD' | 'CASH_RECEIPT' | 'TAX_INVOICE' | 'INVOICE' | 'SIMPLE_RECEIPT' | 'EVENT_NOTICE' | 'OTHER_DOC' | 'NONE'
export type ExpenseFlag = 'NOT_DEDUCTIBLE' | 'PENALTY' | 'EVENT_NO_NOTICE' | 'ASSET' | 'SPOUSE' | 'ENT_SPOUSE' | 'NO_FILE' | 'RATIO'
export type AssetCategory = 'EQUIPMENT' | 'INTERIOR' | 'SIGN' | 'VEHICLE' | 'OTHER'

export interface FileRef {
  id: string
  fileName: string
  contentType: string
  sizeBytes: number
}

export interface Expense {
  id: string
  spentOn: string
  amount: number
  merchant: string
  account: string
  accountLabel: string
  payMethod: PayMethod
  proofType: ProofType
  businessRatio: number
  counterparty: string | null
  memo: string | null
  spouseExcluded: boolean
  source: 'MANUAL' | 'IMPORT'
  /** 경비로 넣을 금액 (사업 사용 비율 반영, 불인정 가능성 큰 건은 0) */
  deductible: number
  flags: ExpenseFlag[]
  files: FileRef[]
  createdAt: string
}

export interface ExpenseSave {
  spentOn: string
  amount: number
  merchant: string
  account: string
  payMethod: PayMethod
  proofType: ProofType
  businessRatio: number
  counterparty: string | null
  memo: string | null
  spouseExcluded: boolean
}

export interface ImportRow {
  spentOn: string
  amount: number
  merchant: string
  account: string
  payMethod: PayMethod
  proofType: ProofType
  memo?: string | null
  importKey: string
}

export interface YearDep {
  year: number
  depreciation: number
  disposalLoss: number
  accumulated: number
  bookValue: number
}

export interface FixedAsset {
  id: string
  name: string
  category: AssetCategory
  acquiredOn: string
  cost: number
  usefulYears: number
  proofType: ProofType
  disposedOn: string | null
  memo: string | null
  thisYear: YearDep
  schedule: YearDep[]
}
export type FixedAssetSave = Omit<FixedAsset, 'id' | 'thisYear' | 'schedule'>

export interface AccountingSetting {
  proofThreshold: number
  eventGiftLimit: number
  assetThreshold: number
  entertainmentBase: number
  /** 1/10000 단위. 30 = 0.3% */
  entertainmentRateBp: number
  closedYears: number[]
}

export interface AccountingSummary {
  year: number
  closed: boolean
  income: number
  expenseAmount: number
  expenseDeductible: number
  depreciation: number
  disposalLoss: number
  totalDeductible: number
  accounts: { account: string; label: string; count: number; amount: number; deductible: number }[]
  months: { month: number; income: number; expense: number }[]
  flags: { flag: ExpenseFlag; count: number; amount: number }[]
  entertainment: { used: number; limit: number; months: number }
  years: number[]
}

// ---------------------------------------------------------------------
// API
// ---------------------------------------------------------------------
export const listExpenses = (from: string, to: string) => get<Expense[]>(`/academy/expenses?from=${from}&to=${to}`)
export const createExpense = (body: ExpenseSave) => post<Expense>('/academy/expenses', body)
export const updateExpense = (id: string, body: ExpenseSave) => put<Expense>(`/academy/expenses/${id}`, body)
export const deleteExpense = (id: string) => del<void>(`/academy/expenses/${id}`)
/** 그리드 입력 저장: 행마다 따로 처리하고 행별 결과(오류 칸)를 돌려준다 */
export const bulkSaveExpenses = (rows: GridSaveRow[]) => post<GridBulkResult>('/academy/expenses/bulk', { rows })
export const setSpouseExcluded = (ids: string[], excluded: boolean) => put<number>('/academy/expenses/spouse-excluded', { ids, excluded })
export const uploadExpenseFiles = (id: string, files: File[]) => postForm<Expense>(`/academy/expenses/${id}/files`, { files })
export const loadExpenseFile = (fileId: string) => getBlob(`/academy/expense-files/${fileId}`)
export const deleteExpenseFile = (fileId: string) => del<void>(`/academy/expense-files/${fileId}`)
export const listMerchantRules = () => get<{ merchantKey: string; account: string }[]>('/academy/expense-rules')
export const importExpenses = (rows: ImportRow[], learn: boolean) => post<{ created: number; skipped: number }>('/academy/expenses/import', { rows, learn })

export const listFixedAssets = (year: number) => get<FixedAsset[]>(`/academy/fixed-assets?year=${year}`)
export const createFixedAsset = (body: FixedAssetSave) => post<FixedAsset>('/academy/fixed-assets', body)
export const updateFixedAsset = (id: string, body: FixedAssetSave) => put<FixedAsset>(`/academy/fixed-assets/${id}`, body)
export const deleteFixedAsset = (id: string) => del<void>(`/academy/fixed-assets/${id}`)

export const getAccountingSummary = (year: number, months: number) => get<AccountingSummary>(`/academy/accounting/summary?year=${year}&months=${months}`)
export const getAccountingSetting = () => get<AccountingSetting>('/academy/accounting/settings')
export const saveAccountingSetting = (s: Omit<AccountingSetting, 'closedYears'>) => put<AccountingSetting>('/academy/accounting/settings', s)
export const setYearClosed = (year: number, closed: boolean) => put<AccountingSetting>('/academy/accounting/settings/closed-years', { year, closed })

export const DEFAULT_SETTING: AccountingSetting = {
  proofThreshold: 30000,
  eventGiftLimit: 200000,
  assetThreshold: 1000000,
  entertainmentBase: 36000000,
  entertainmentRateBp: 30,
  closedYears: [],
}

// ---------------------------------------------------------------------
// 코드·안내
// ---------------------------------------------------------------------
export interface AccountDef {
  code: string
  label: string
  /** 예시 지출 */
  examples: string
  /** 챙길 증빙 */
  proof: string
  /** 입력할 때 보여 줄 주의 */
  tip?: string
}

/** 계정과목. 백엔드 Accounting.ACCOUNTS와 순서·코드가 같다 */
export const ACCOUNTS: AccountDef[] = [
  { code: 'RENT', label: '임차료·관리비', examples: '월세, 건물 관리비', proof: '세금계산서·계산서. 못 받으면 임대차계약서와 이체 내역', tip: '임대 보증금은 돌려받는 돈이라 경비가 아닙니다. 자택 공부방이면 수업에 쓰는 면적 비율만 넣으세요.' },
  { code: 'UTILITY', label: '수도광열비', examples: '전기, 수도, 가스', proof: '고지서, 카드·이체 내역', tip: '자택과 함께 쓰면 사업 사용 비율을 정해 일부만 넣습니다.' },
  { code: 'COMMUNICATION', label: '통신비', examples: '인터넷, 교습소 전화, 업무용 휴대폰', proof: '사업자 명의 청구서, 카드·이체 내역', tip: '개인 휴대폰은 업무에 쓴 비율만 넣는 것이 안전합니다.' },
  { code: 'BOOKS', label: '교재·도서비', examples: '문제집, 참고서, 수업 연구용 도서', proof: '계산서(도서는 면세), 카드 전표' },
  { code: 'SUPPLIES', label: '소모품비', examples: '복사 용지, 토너, 필기구, 마커, 청소용품', proof: '카드 전표, 현금영수증' },
  { code: 'EQUIPMENT', label: '비품(소액)', examples: '책상, 의자, 화이트보드, 공기청정기', proof: '카드 전표, 세금계산서', tip: '건당 100만 원을 넘는 비품은 고정자산으로 등록해 몇 년에 나눠 감가상각합니다.' },
  { code: 'RENTAL', label: '렌탈·구독료', examples: '정수기·복합기 렌탈, 학원 관리 프로그램, 문제은행 서비스', proof: '카드 전표, 세금계산서' },
  { code: 'ADVERTISING', label: '광고선전비', examples: '전단지, 현수막, 네이버 광고, 홍보 물품', proof: '카드 전표, 세금계산서' },
  { code: 'SALARY', label: '인건비', examples: '보조 인력 급여', proof: '원천징수 신고·지급명세서 제출, 이체 내역', tip: '원천징수 신고가 되어 있어야 경비로 인정됩니다. 가족 급여는 실제 근무를 입증할 수 있어야 합니다. 대표 본인 급여는 경비가 아닙니다.' },
  { code: 'SOCIAL_INSURANCE', label: '4대보험(사업주 부담)', examples: '직원 4대보험 사업주 부담금', proof: '납부 확인서' },
  { code: 'HEALTH_INSURANCE', label: '본인 건강보험료', examples: '지역가입자 건강보험료', proof: '납부 확인서', tip: '국민연금·노란우산공제는 경비가 아니라 소득공제 항목이라 여기에 넣지 않습니다.' },
  { code: 'INSURANCE', label: '보험료', examples: '화재보험, 배상책임보험', proof: '보험 증권, 납입 내역' },
  { code: 'STUDENT_WELFARE', label: '원생 간식·행사비', examples: '원생 간식, 시상품, 행사 비용', proof: '카드 전표. 사용 목적을 메모에 적기' },
  { code: 'TRAINING', label: '교육·연수비', examples: '본인 직무 연수, 세미나', proof: '계산서, 카드 전표' },
  { code: 'ENTERTAINMENT', label: '접대비(기업업무추진비)', examples: '학부모·거래처 선물, 식사', proof: '본인 명의 카드 전표 등 적격증빙', tip: '3만 원을 넘는데 적격증빙이 없으면 가산세가 아니라 경비 자체가 인정되지 않습니다. 본인 명의 카드로 결제하세요.' },
  { code: 'EVENT_GIFT', label: '경조사비', examples: '재원생 학부모·거래처·직원 경조사', proof: '청첩장·부고 캡처(날짜·장소·당사자) + 이체 내역', tip: '청첩장·부고로 인정되는 것은 건당 20만 원까지입니다(넘으면 전액 불인정 위험). 상대방에 "원생 ○○○ 학부모 부친상"처럼 사업과의 관계를 적으세요. 친구·친척 경조사는 넣으면 안 됩니다.' },
  { code: 'FEE', label: '지급수수료', examples: '카드 결제 수수료, 결제 대행 수수료, 세무 대리 수수료', proof: '정산 내역, 세금계산서' },
  { code: 'INTEREST', label: '이자비용', examples: '사업 자금 대출 이자', proof: '이자 납입 증명서. 대출금을 사업에 쓴 근거' },
  { code: 'TAX_DUES', label: '세금과공과', examples: '등록면허세, 교육청 수수료, 협회비', proof: '납부 영수증', tip: '소득세·지방소득세·벌금·과태료·가산세는 경비가 아닙니다.' },
  { code: 'VEHICLE', label: '차량유지비', examples: '업무용 주유, 주차, 차량 보험', proof: '카드 전표, 운행 기록', tip: '개인 용도와 섞이므로 업무에 쓴 비율만 넣으세요.' },
  { code: 'REPAIR', label: '수선비', examples: '시설 수리, 원상복구 비용', proof: '세금계산서, 카드 전표' },
  { code: 'OTHER', label: '기타', examples: '위에 없는 사업 관련 지출', proof: '적격증빙', tip: '어떤 지출인지 메모에 꼭 적어 두세요.' },
]
export const accountOf = (code: string) => ACCOUNTS.find((a) => a.code === code)
export const accountOptions = ACCOUNTS.map((a) => ({ label: a.label, value: a.code }))

export const PAY_METHODS: Record<PayMethod, string> = {
  OWN_CARD: '본인 카드',
  SPOUSE_CARD: '배우자 카드',
  TRANSFER: '계좌이체',
  CASH: '현금',
  OTHER: '기타',
}
export const payOptions = (Object.keys(PAY_METHODS) as PayMethod[]).map((k) => ({ label: PAY_METHODS[k], value: k }))

export const PROOF_TYPES: Record<ProofType, string> = {
  CARD: '카드 전표',
  CASH_RECEIPT: '현금영수증(지출증빙)',
  TAX_INVOICE: '세금계산서',
  INVOICE: '계산서',
  SIMPLE_RECEIPT: '간이영수증',
  EVENT_NOTICE: '청첩장·부고',
  OTHER_DOC: '계약서·이체내역 등',
  NONE: '없음',
}
export const QUALIFIED: ProofType[] = ['CARD', 'CASH_RECEIPT', 'TAX_INVOICE', 'INVOICE']
export const proofOptions = (Object.keys(PROOF_TYPES) as ProofType[]).map((k) => ({ label: PROOF_TYPES[k] + (QUALIFIED.includes(k) ? ' ✓적격' : ''), value: k }))

export const ASSET_CATEGORIES: Record<AssetCategory, string> = {
  EQUIPMENT: '비품(컴퓨터·냉난방기 등)',
  INTERIOR: '인테리어·시설',
  SIGN: '간판',
  VEHICLE: '차량',
  OTHER: '기타',
}

export const FLAGS: Record<ExpenseFlag, { label: string; tone: 'critical' | 'serious' | 'warning' | 'info' | 'neutral'; help: string }> = {
  NOT_DEDUCTIBLE: { label: '불인정 위험', tone: 'critical', help: '접대비 3만 원 초과인데 적격증빙이 없거나, 경조사비가 건당 한도를 넘었습니다. 경비로 인정되지 않을 가능성이 커 합계에서 뺐습니다.' },
  PENALTY: { label: '가산세 대상', tone: 'serious', help: '3만 원 초과인데 적격증빙이 없습니다. 경비는 인정될 수 있지만 금액의 2% 증빙불비가산세가 붙습니다(소규모사업자는 면제).' },
  EVENT_NO_NOTICE: { label: '경조 증빙 없음', tone: 'serious', help: '경조사비는 청첩장·부고 캡처가 증빙입니다. 증빙 종류를 "청첩장·부고"로 고르고 캡처를 첨부하세요.' },
  ASSET: { label: '고정자산 대상', tone: 'warning', help: '건당 100만 원을 넘는 비품은 한 번에 경비로 넣지 않고 고정자산으로 등록해 감가상각합니다.' },
  SPOUSE: { label: '배우자 공제 제외', tone: 'warning', help: '배우자 카드 결제분은 배우자 연말정산 신용카드 공제에서 빼야 이중공제가 되지 않습니다. 뺐다면 "배우자 공제 제외 완료"로 표시하세요.' },
  ENT_SPOUSE: { label: '본인 카드 아님', tone: 'serious', help: '접대비·경조사비는 사업자 본인 명의 카드로 결제해야 적격증빙으로 봅니다. 배우자 카드 접대비는 인정받기 어렵습니다.' },
  NO_FILE: { label: '파일 미첨부', tone: 'info', help: '홈택스에 자동으로 남지 않는 증빙입니다(배우자 카드·간이영수증·청첩장 등). 영수증 사진이나 캡처를 첨부해 5년간 보관하세요.' },
  RATIO: { label: '일부만 경비', tone: 'neutral', help: '사업 사용 비율만큼만 경비로 넣었습니다.' },
}

/** 카드 가맹점 이름으로 계정과목 추천 (학습된 규칙이 먼저) */
const KEYWORDS: [RegExp, string][] = [
  [/교보|영풍|yes24|알라딘|서점|문고|북스|출판/i, 'BOOKS'],
  [/문구|오피스|알파|모닝글로리|다이소|토너|잉크/i, 'SUPPLIES'],
  [/kt|skt|sk텔레콤|lg유플러스|u\+|텔레콤|브로드밴드|인터넷/i, 'COMMUNICATION'],
  [/한국전력|한전|도시가스|수도|가스/i, 'UTILITY'],
  [/코웨이|쿠쿠|렌탈|청호|sk매직/i, 'RENTAL'],
  [/네이버\s*광고|카카오\s*광고|인쇄|현수막|전단|애드/i, 'ADVERTISING'],
  [/보험|화재/i, 'INSURANCE'],
  [/주유|오일|sk에너지|gs칼텍스|s-oil|에쓰오일|현대오일|주차/i, 'VEHICLE'],
  [/세무|회계|수수료|pg|토스페이먼츠|kcp|이니시스/i, 'FEE'],
]
/** 생활비로 보여 기본으로 제외할 가맹점 */
export const PERSONAL_HINT = /마트|이마트|홈플러스|롯데마트|코스트코|식당|치킨|피자|배달의민족|요기요|카페|스타벅스|편의점|gs25|cu\b|세븐일레븐|병원|약국|의원|백화점|미용|헤어|영화|cgv|메가박스/i

export function merchantKey(m: string) {
  const k = m.toLowerCase().replace(/\(.*?\)/g, '').replace(/\s+/g, '')
  return k.length > 40 ? k.slice(0, 40) : k
}
export function suggestAccount(merchant: string, rules: Map<string, string>): string {
  const learned = rules.get(merchantKey(merchant))
  if (learned) return learned
  for (const [re, code] of KEYWORDS) if (re.test(merchant)) return code
  return 'SUPPLIES'
}

/** 입력 중 화면 안내 (서버 flags와 같은 규칙) */
export function liveFlags(s: AccountingSetting, f: Pick<ExpenseSave, 'account' | 'amount' | 'payMethod' | 'proofType' | 'businessRatio' | 'spouseExcluded'>, fileCount: number): ExpenseFlag[] {
  const out: ExpenseFlag[] = []
  const q = QUALIFIED.includes(f.proofType)
  if (f.account === 'EVENT_GIFT') {
    if (!q && f.amount > s.eventGiftLimit) out.push('NOT_DEDUCTIBLE')
    if (!q && f.proofType !== 'EVENT_NOTICE') out.push('EVENT_NO_NOTICE')
  } else if (!q && f.amount > s.proofThreshold) out.push(f.account === 'ENTERTAINMENT' ? 'NOT_DEDUCTIBLE' : 'PENALTY')
  if (f.account === 'EQUIPMENT' && f.amount > s.assetThreshold) out.push('ASSET')
  if (f.payMethod === 'SPOUSE_CARD') {
    if (!f.spouseExcluded) out.push('SPOUSE')
    if (f.account === 'ENTERTAINMENT' || f.account === 'EVENT_GIFT') out.push('ENT_SPOUSE')
  }
  const autoKept = (f.payMethod === 'OWN_CARD' && f.proofType === 'CARD') || ['CASH_RECEIPT', 'TAX_INVOICE', 'INVOICE'].includes(f.proofType)
  if (fileCount === 0 && !autoKept) out.push('NO_FILE')
  if (f.businessRatio < 100) out.push('RATIO')
  return out
}

/** CSV 한 칸 (따옴표·줄바꿈 처리) */
export function csvCell(v: string | number | null | undefined) {
  const s = v === null || v === undefined ? '' : String(v)
  return /[",\n]/.test(s) ? `"${s.replace(/"/g, '""')}"` : s
}
/** 엑셀에서 한글이 깨지지 않도록 BOM을 붙여 CSV를 내려받는다 */
export function downloadCsv(fileName: string, rows: (string | number | null | undefined)[][]) {
  const text = '﻿' + rows.map((r) => r.map(csvCell).join(',')).join('\r\n')
  const url = URL.createObjectURL(new Blob([text], { type: 'text/csv;charset=utf-8' }))
  const a = document.createElement('a')
  a.href = url
  a.download = fileName
  a.click()
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}
