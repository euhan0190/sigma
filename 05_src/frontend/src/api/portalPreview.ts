/**
 * 학원 직원의 '학부모 화면 미리보기': 지정한 학생 보호자가 보는 포털을 읽기 전용으로 연다 (탭 이동·새로고침에도 유지).
 * 라우터가 쓰므로 예시 데이터를 끌어오지 않게 따로 둔다.
 */
export interface PortalPreview {
  studentId: string
  studentName: string
}
const PREVIEW_KEY = 'sigma.portalPreview'
export function getPortalPreview(): PortalPreview | null {
  try {
    const raw = sessionStorage.getItem(PREVIEW_KEY)
    return raw ? (JSON.parse(raw) as PortalPreview) : null
  } catch {
    return null
  }
}
export function setPortalPreview(p: PortalPreview | null) {
  try {
    if (p) sessionStorage.setItem(PREVIEW_KEY, JSON.stringify(p))
    else sessionStorage.removeItem(PREVIEW_KEY)
  } catch {
    /* 저장소를 못 쓰면 미리보기는 이번 화면에서만 유지 */
  }
}
