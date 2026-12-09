/**
 * 학원 설정 > 휴대폰 문자: 문자(SMS·LMS)를 문자 대행사(솔라피 등, 메시지 포인트 차감)로 보낼지, 학원 휴대폰에 설치한 Sigma 문자·출결 앱(휴대폰 요금제)으로
 * 보낼지 정하고 휴대폰을 연결·관리한다 (SETTINGS_WRITE). 연결 키는 10분 동안 한 번만 쓸 수 있다.
 * 백엔드: /api/v1/academy/settings/sms-device, 앱 내려받기: /api/v1/public/sms-app/sigma-sms.apk
 */
import { API_ROOT, del, get, isReal, post, put, respond } from './client'

const REAL = isReal('messaging')
const BASE = '/academy/settings/sms-device'

export type SmsRoute = 'VENDOR' | 'DEVICE'

export interface SmsDevice {
  id: string
  name: string
  model: string | null
  appVersion: string | null
  enabled: boolean
  /** 최근 2분 안에 서버와 동기화했으면 true */
  online: boolean
  battery: number | null
  charging: boolean | null
  lastSeenAt: string | null
  lastError: string | null
  sentToday: number
  createdAt: string
}

export interface SmsDeviceSettings {
  route: SmsRoute
  dailyLimit: number
  /** 아직 쓰지 않은 연결 키의 만료 시각 */
  pairingExpiresAt: string | null
  devices: SmsDevice[]
  /** 휴대폰으로 보낼 차례를 기다리는 문자 수 */
  waiting: number
  serverUrl: string
  apkUrl: string
}

export interface PairingKey {
  key: string
  expiresAt: string
  serverUrl: string
}

export interface SmsAppInfo {
  available: boolean
  versionName?: string
  versionCode?: number
  size?: number
}

/** 지금 보고 있는 화면의 서버 주소 (휴대폰 앱에 입력할 값). 컨텍스트 경로가 있어도 맞게 API 주소에서 /api/v1을 뺀다 */
export function serverOrigin(): string {
  return location.origin + API_ROOT.replace(/\/api\/v1$/, '')
}

/** 앱(APK) 내려받기 주소 (QR·링크용 절대 주소) */
export function apkDownloadUrl(): string {
  return `${location.origin}${API_ROOT}/public/sms-app/sigma-sms.apk`
}

// 예시 데이터: 새로고침하면 처음으로 돌아간다
const mock: SmsDeviceSettings = {
  route: 'VENDOR',
  dailyLimit: 400,
  pairingExpiresAt: null,
  devices: [],
  waiting: 0,
  serverUrl: location.origin,
  apkUrl: '',
}

export function getSmsDevice(): Promise<SmsDeviceSettings> {
  if (REAL) return get<SmsDeviceSettings>(BASE)
  return respond({ ...mock, devices: [...mock.devices] })
}

export function saveSmsDevice(input: { route: SmsRoute; dailyLimit: number }): Promise<SmsDeviceSettings> {
  if (REAL) return put<SmsDeviceSettings>(BASE, input)
  if (input.route === 'DEVICE' && !mock.devices.some((d) => d.enabled)) return Promise.reject(new Error('먼저 휴대폰에 Sigma 문자 앱을 설치하고 연결 키로 연결하세요.'))
  Object.assign(mock, input)
  return getSmsDevice()
}

export function issuePairingKey(): Promise<PairingKey> {
  if (REAL) return post<PairingKey>(`${BASE}/pairing-key`)
  const expiresAt = new Date(Date.now() + 10 * 60_000).toISOString()
  mock.pairingExpiresAt = expiresAt
  // 예시: 연결 키를 발급하면 휴대폰 한 대가 연결된 것으로 보여 준다
  if (!mock.devices.length) {
    mock.devices.push({ id: 'mock-device', name: '원장실 휴대폰 (예시)', model: 'samsung SM-S921N', appVersion: '1.0.0', enabled: true, online: true, battery: 87, charging: true, lastSeenAt: new Date().toISOString(), lastError: null, sentToday: 12, createdAt: new Date().toISOString() })
  }
  return respond({ key: 'K7P2-QX9D', expiresAt, serverUrl: location.origin })
}

export function saveSmsDeviceItem(id: string, input: { name?: string; enabled?: boolean }): Promise<SmsDeviceSettings> {
  if (REAL) return put<SmsDeviceSettings>(`${BASE}/devices/${id}`, input)
  const d = mock.devices.find((x) => x.id === id)
  if (d) Object.assign(d, Object.fromEntries(Object.entries(input).filter(([, v]) => v !== undefined)))
  if (!mock.devices.some((x) => x.enabled)) mock.route = 'VENDOR'
  return getSmsDevice()
}

export function deleteSmsDevice(id: string): Promise<SmsDeviceSettings> {
  if (REAL) return del<SmsDeviceSettings>(`${BASE}/devices/${id}`)
  mock.devices = mock.devices.filter((x) => x.id !== id)
  if (!mock.devices.some((x) => x.enabled)) mock.route = 'VENDOR'
  return getSmsDevice()
}

export function getSmsAppInfo(): Promise<SmsAppInfo> {
  if (REAL) return get<SmsAppInfo>('/public/sms-app/info')
  return respond({ available: true, versionName: '1.0.0', versionCode: 1, size: 667182 })
}
