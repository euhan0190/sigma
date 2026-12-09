import dayjs from 'dayjs'
import 'dayjs/locale/ko'
import relativeTime from 'dayjs/plugin/relativeTime'

dayjs.locale('ko')
dayjs.extend(relativeTime)

export { dayjs }

const numberFormat = new Intl.NumberFormat('ko-KR')

/** 1234000 → '1,234,000원' */
export function won(value: number): string {
  return `${numberFormat.format(Math.round(value))}원`
}

/** 1234000 → '123만', 152000000 → '1.52억' */
export function wonCompact(value: number): string {
  const abs = Math.abs(value)
  if (abs >= 100_000_000) return `${trim(value / 100_000_000, 2)}억`
  if (abs >= 10_000) return `${numberFormat.format(Math.round(value / 10_000))}만`
  return numberFormat.format(value)
}

export function num(value: number): string {
  return numberFormat.format(value)
}

export function percent(value: number, digits = 1): string {
  return `${trim(value, digits)}%`
}

function trim(value: number, digits: number): string {
  return Number(value.toFixed(digits)).toString()
}

export function date(value: string | Date, pattern = 'YYYY.MM.DD'): string {
  return dayjs(value).format(pattern)
}

export function fromNow(value: string | Date): string {
  return dayjs(value).fromNow()
}

export const DAY_LABELS = ['', '월', '화', '수', '목', '금', '토', '일']

/** '010-1234-5678' → '010-****-5678' (API 규약 4.3과 같은 규칙) */
export function maskPhone(phone: string): string {
  if (!phone) return '-'
  if (phone.includes('*')) return phone // 서버에서 이미 마스킹한 값
  const digits = phone.replace(/\D/g, '')
  if (digits.length < 8) return '****'
  return `${digits.slice(0, 3)}-${'*'.repeat(digits.length - 7)}-${digits.slice(-4)}`
}
