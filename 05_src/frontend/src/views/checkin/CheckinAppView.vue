<script setup lang="ts">
import logo from '@/assets/logo.svg'
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { NButton, NInput } from 'naive-ui'
import { ArrowLeftRight, Delete, Download, Expand, Gift, Trophy, LogIn, LogOut, MonitorSmartphone, Moon, School, Settings, Sun, SunDim, X } from '@lucide/vue'
import { checkin, kioskEvents, lookupStudent, type CheckinLookup, type KioskBoard, type CheckinResult, type Direction } from '@/api/checkin'
import { refreshAccessToken } from '@/api/client'
import { login, logout, me as fetchMe, realAuth, restoreSession, selectSession, type LoginResult, type Me, type TenantOption } from '@/api/auth'
import { academy as mockAcademy } from '@/api/mock/db'
import { useAppStore } from '@/stores/app'
import { useKioskDevice } from '@/composables/useKioskDevice'
import KioskStudyPanel from './KioskStudyPanel.vue'

/**
 * 출결 등록 앱 (모바일·태블릿 PWA). 학원 입구에 두고 학생이 자기 번호를 눌러 등원·하원한다.
 *  - 앱 안에서 로그인하고, 로그인은 기기에 유지된다(Refresh 토큰 14일, 10분마다 갱신 → 켜 둔 동안 끊기지 않음)
 *  - 비밀번호는 저장하지 않는다. 아이디와 학원만 기억한다
 *  - 화면 꺼짐 방지(Wake Lock), 홈 화면에 설치, 전체 화면
 *  - '오늘 학습' 탭: 하원 전에 오늘 공부한 진도(진도표 항목·문제집·진행중/완료)를 등록한다
 *    학원 설정 > 출결 설정의 '하원 시 학습 등록'에 따라 필수(등록해야 하원)·선택(바로 하원 가능)·사용 안 함(탭 숨김)
 */
const app = useAppStore()
const router = useRouter()
const REAL = realAuth()

const KEEPALIVE_MS = 10 * 60 * 1000
const STORE_LOGIN = 'sigma.checkin.loginId'
const STORE_TENANT = 'sigma.checkin.tenantId'

function remember(key: string, value?: string | null) {
  try {
    if (value === undefined) return localStorage.getItem(key)
    if (value === null) localStorage.removeItem(key)
    else localStorage.setItem(key, value)
  } catch {
    /* 저장소를 쓸 수 없는 환경 */
  }
  return null
}

// ---------------------------------------------------------------------
// 로그인·세션 유지
// ---------------------------------------------------------------------
const phase = ref<'loading' | 'login' | 'tenant' | 'ready'>('loading')
const academyName = ref('')
const operator = ref('')
const loginForm = ref({ loginId: remember(STORE_LOGIN) ?? '', password: '' })
const loggingIn = ref(false)
const loginError = ref('')
const loginResult = ref<LoginResult | null>(null)
const tenantChoices = computed<TenantOption[]>(() => (loginResult.value?.tenants ?? []).filter((t) => t.roleCode !== 'GUARDIAN' && t.roleCode !== 'STUDENT'))

function ready(m: Me) {
  if (!m.tenant || !m.permissions.includes('CHECKIN_OPERATE')) {
    loginError.value = '이 계정은 출결 등록 권한이 없습니다. 원장·실장 또는 키오스크 계정으로 로그인하세요.'
    phase.value = 'login'
    return
  }
  app.applyMe(m)
  academyName.value = m.tenant.name
  operator.value = m.member?.displayName ?? m.name
  phase.value = 'ready'
}

async function submitLogin() {
  loginError.value = ''
  if (!loginForm.value.loginId || !loginForm.value.password) {
    loginError.value = '아이디와 비밀번호를 입력하세요.'
    return
  }
  loggingIn.value = true
  try {
    loginResult.value = await login(loginForm.value.loginId.trim(), loginForm.value.password)
    loginForm.value.password = ''
    remember(STORE_LOGIN, loginForm.value.loginId.trim())
    const choices = tenantChoices.value
    if (!choices.length) {
      loginError.value = '소속된 학원이 없는 계정입니다.'
      return
    }
    const saved = choices.find((t) => t.tenantId === remember(STORE_TENANT))
    if (saved || choices.length === 1) await enter(saved ?? choices[0]!)
    else phase.value = 'tenant'
  } catch (e) {
    loginError.value = e instanceof Error ? e.message : '로그인하지 못했습니다.'
  } finally {
    loggingIn.value = false
  }
}

async function enter(t: TenantOption) {
  try {
    await selectSession(loginResult.value!.loginToken, { tenantId: t.tenantId })
    remember(STORE_TENANT, t.tenantId)
    ready(await fetchMe())
  } catch (e) {
    loginError.value = e instanceof Error ? e.message : '학원에 들어가지 못했습니다.'
    phase.value = 'login'
  }
}

/** 세션 유지: Access 토큰(15분)이 끝나기 전에 Refresh 토큰으로 갱신한다. 실패하면 다시 로그인 화면 */
async function keepAlive() {
  if (!REAL || phase.value !== 'ready') return
  if (!(await refreshAccessToken())) {
    phase.value = 'login'
    loginError.value = '로그인이 만료되었습니다. 다시 로그인하세요.'
  }
}

async function signOut() {
  // 학생이 실수로 누르지 않게 한 번 더 눌러야 로그아웃
  if (!confirmSignOut.value) {
    confirmSignOut.value = true
    return
  }
  adminOpen.value = false
  if (REAL) await logout().catch(() => undefined)
  app.logout()
  remember(STORE_TENANT, null)
  phase.value = REAL ? 'login' : 'ready'
}

// ---------------------------------------------------------------------
// 기기: 화면 꺼짐 방지·설치·전체 화면
// ---------------------------------------------------------------------
const device = useKioskDevice({
  onVisible: () => void keepAlive(),
})

// ---------------------------------------------------------------------
// 키패드
// ---------------------------------------------------------------------
const digits = ref('')
const shake = ref(false)
const errorText = ref('')
const busy = ref(false)
const candidate = ref<CheckinLookup | null>(null)
const result = ref<CheckinResult | null>(null)
let confirmTimer: number | undefined
let resultTimer: number | undefined

function press(d: string) {
  errorText.value = ''
  if (digits.value.length < 10) digits.value += d
}
function back() {
  digits.value = digits.value.slice(0, -1)
}
function clear() {
  digits.value = ''
  errorText.value = ''
}
function fail(text: string) {
  errorText.value = text
  shake.value = true
  navigator.vibrate?.([60, 40, 60])
  setTimeout(() => (shake.value = false), 450)
}

async function confirmNumber() {
  if (!digits.value) return fail('학생 번호를 누르세요')
  busy.value = true
  try {
    candidate.value = await lookupStudent(digits.value)
    sheetTab.value = 'checkin'
    studyNotice.value = ''
    studySaved.value = 0
    clearTimeout(confirmTimer)
    confirmTimer = window.setTimeout(cancel, 20_000) // 그냥 두고 가면 20초 뒤 처음 화면으로
  } catch (e) {
    fail(e instanceof Error ? e.message : '학생을 찾지 못했습니다')
    digits.value = ''
  } finally {
    busy.value = false
  }
}

function cancel() {
  clearTimeout(confirmTimer)
  candidate.value = null
  digits.value = ''
  sheetTab.value = 'checkin'
  studyNotice.value = ''
}

// ---------------------------------------------------------------------
// 오늘 학습 (하원 전 진도 등록)
// ---------------------------------------------------------------------
const sheetTab = ref<'checkin' | 'study'>('checkin')
const studyPanel = ref<InstanceType<typeof KioskStudyPanel> | null>(null)
const studyNotice = ref('')
const studySaved = ref(0)
/** 학원 설정 > 출결 설정: 하원 시 오늘 학습 등록 (예전 서버 응답에는 없으므로 기본 필수) */
const studyMode = computed(() => candidate.value?.studyOnCheckout ?? 'REQUIRED')
const studyEnabled = computed(() => studyMode.value !== 'OFF')
/** 학습 탭을 쓰는 동안은 2분 동안 아무것도 안 누르면 처음 화면으로 */
function touch() {
  clearTimeout(confirmTimer)
  confirmTimer = window.setTimeout(cancel, 120_000)
}
function openStudy(notice = '') {
  sheetTab.value = 'study'
  studyNotice.value = notice
  touch()
}
async function saveStudy(thenOut: boolean) {
  const panel = studyPanel.value
  if (!panel) return
  touch()
  if (thenOut && studyMode.value === 'REQUIRED' && panel.hasPlan && !panel.entries.length) {
    studyNotice.value = '오늘 공부한 항목을 하나 이상 체크하세요.'
    return
  }
  if (!(await panel.save())) return
  studyNotice.value = thenOut ? '' : '저장했습니다.'
  if (thenOut) await submit('OUT', true)
}

async function submit(direction: Direction, studyDone = false) {
  if (!candidate.value || busy.value) return
  // 하원은 오늘 학습을 등록한 뒤에 (진도표가 없으면 그냥 하원)
  if (direction === 'OUT' && !studyDone && studyMode.value === 'REQUIRED' && studyPanel.value?.hasPlan && !studySaved.value) {
    openStudy('하원하기 전에 오늘 공부한 내용을 등록해 주세요.')
    return
  }
  busy.value = true
  clearTimeout(confirmTimer)
  try {
    result.value = await checkin(candidate.value.studentNo, direction)
    navigator.vibrate?.(40)
    candidate.value = null
    digits.value = ''
    clearTimeout(resultTimer)
    // 포인트 이벤트를 보여 줄 때는 읽을 시간을 더 준다
    resultTimer = window.setTimeout(() => (result.value = null), result.value.points?.length ? 9000 : 4000)
  } catch (e) {
    candidate.value = null
    digits.value = ''
    fail(e instanceof Error ? e.message : '처리하지 못했습니다')
  } finally {
    busy.value = false
  }
}

const NOTIFY_TEXT = computed(() => {
  const r = result.value
  if (!r) return ''
  if (r.duplicate) return '방금 처리된 기록이 있어 다시 기록하지 않았습니다.'
  if (r.notifyStatus === 'QUEUED') return '보호자님께 알림을 보냅니다.'
  // 알림을 못 보낸 경우(SKIPPED)는 출석 화면에 띄우지 않는다: 학생이 볼 화면이고, 실패 건은 학원이 발송 이력에서 재발송한다
  return ''
})

function time(iso: string | null) {
  return iso ? new Date(iso).toLocaleTimeString('ko-KR', { hour: '2-digit', minute: '2-digit', hour12: false }) : ''
}

const ATTEND_LABEL: Record<string, string> = { PRESENT: '출석', LATE: '지각', EARLY_LEAVE: '조퇴', ABSENT: '결석', EXCUSED: '공결' }

// 물리 키보드(태블릿 키보드·PC)로도 입력
function onKey(e: KeyboardEvent) {
  if (phase.value !== 'ready' || adminOpen.value) return
  if (candidate.value) {
    if (e.key === 'Escape') cancel()
    else if (sheetTab.value === 'study') return
    else if (e.key === 'Enter') void submit(candidate.value.suggested)
    return
  }
  if (/^\d$/.test(e.key)) press(e.key)
  else if (e.key === 'Backspace') back()
  else if (e.key === 'Enter') void confirmNumber()
  else if (e.key === 'Escape') clear()
}

// ---------------------------------------------------------------------
// 시계·관리 메뉴(로그아웃은 한 번 더 눌러야 실행 → 학생이 실수로 로그아웃하지 않게)
// ---------------------------------------------------------------------
const nowText = ref('')
const dateText = ref('')
function tick() {
  const d = new Date()
  nowText.value = d.toLocaleTimeString('ko-KR', { hour: '2-digit', minute: '2-digit', hour12: false })
  dateText.value = d.toLocaleDateString('ko-KR', { month: 'long', day: 'numeric', weekday: 'short' })
}
// 'Event' 화면: 학원이 '출결화면에 이벤트 현황 표시'를 켠 진행 중 이벤트의 기간과 전체 포인트 순위 (선물은 보이지 않음)
const eventBoard = ref<KioskBoard | null>(null)
const eventOpen = ref(false)
let eventTimer: number | undefined
let eventRefresh: number | undefined
async function loadEvents() {
  eventBoard.value = await kioskEvents().catch(() => eventBoard.value)
}
/** 그냥 두고 가면 1분 뒤 출석 화면으로 (랭킹을 스크롤하는 동안은 다시 1분) */
function bumpEventTimer() {
  clearTimeout(eventTimer)
  eventTimer = window.setTimeout(closeEvents, 60_000)
}
async function openEvents() {
  eventOpen.value = true
  bumpEventTimer()
  await loadEvents()
}
function closeEvents() {
  clearTimeout(eventTimer)
  eventOpen.value = false
}
const shortDate = (d: string) => d.replaceAll('-', '.')
watch(
  () => phase.value,
  (p) => {
    clearInterval(eventRefresh)
    if (p === 'ready') {
      loadEvents()
      eventRefresh = window.setInterval(loadEvents, 5 * 60 * 1000)
    } else {
      eventBoard.value = null
      eventOpen.value = false
    }
  },
  { immediate: true },
)
onBeforeUnmount(() => {
  clearInterval(eventRefresh)
  clearTimeout(eventTimer)
})

const adminOpen = ref(false)
const confirmSignOut = ref(false)
function openAdmin() {
  confirmSignOut.value = false
  adminOpen.value = true
}

let clockTimer: number | undefined
let aliveTimer: number | undefined
function onExpired() {
  if (REAL) {
    phase.value = 'login'
    loginError.value = '로그인이 만료되었습니다. 다시 로그인하세요.'
  }
}

onMounted(async () => {
  tick()
  clockTimer = window.setInterval(tick, 1000)
  aliveTimer = window.setInterval(() => void keepAlive(), KEEPALIVE_MS)
  window.addEventListener('keydown', onKey)
  window.addEventListener('sigma:session-expired', onExpired)
  if (!REAL) {
    academyName.value = mockAcademy.name
    operator.value = '데스크'
    phase.value = 'ready'
    return
  }
  const m = await restoreSession()
  if (m) ready(m)
  else phase.value = 'login'
})

onBeforeUnmount(() => {
  clearInterval(clockTimer)
  clearInterval(aliveTimer)
  clearTimeout(confirmTimer)
  clearTimeout(resultTimer)
  window.removeEventListener('keydown', onKey)
  window.removeEventListener('sigma:session-expired', onExpired)
})

const KEYS = ['1', '2', '3', '4', '5', '6', '7', '8', '9']
</script>

<template>
  <div class="kiosk" :class="{ standalone: device.standalone.value }">
    <!-- 상단 -->
    <header class="top">
      <div class="brand">
        <img :src="logo" alt="" width="30" height="30" />
        <div>
          <strong>{{ academyName || 'Sigma' }}</strong>
          <span>출결 등록</span>
        </div>
        <button v-if="phase === 'ready' && eventBoard?.events.length" class="event-link" aria-label="이벤트 현황 보기" @click="openEvents">
          <Trophy :size="16" />Event
        </button>
      </div>
      <div class="clock" aria-live="off">
        <b>{{ nowText }}</b>
        <span>{{ dateText }}</span>
      </div>
      <button
        class="gear"
        aria-label="관리 메뉴"
        title="관리 메뉴"
        @click="openAdmin"
      >
        <component :is="device.wake.value === 'on' ? Sun : SunDim" :size="16" />
        <Settings :size="18" />
      </button>
    </header>

    <!-- 로그인 -->
    <main v-if="phase === 'loading'" class="center"><div class="spinner" aria-label="불러오는 중" /></main>

    <main v-else-if="phase === 'login'" class="center">
      <form class="login card" @submit.prevent="submitLogin">
        <div class="login-head">
          <MonitorSmartphone :size="28" />
          <h1>출결 등록 앱 로그인</h1>
          <p>학원 입구 기기에서 한 번 로그인하면 계속 유지됩니다.</p>
        </div>
        <NInput v-model:value="loginForm.loginId" size="large" placeholder="아이디" :input-props="{ autocomplete: 'username', autocapitalize: 'off' }" />
        <NInput v-model:value="loginForm.password" size="large" type="password" show-password-on="click" placeholder="비밀번호" :input-props="{ autocomplete: 'current-password' }" />
        <p v-if="loginError" class="err" role="alert">{{ loginError }}</p>
        <NButton type="primary" size="large" block attr-type="submit" :loading="loggingIn"><template #icon><LogIn :size="18" /></template>로그인</NButton>
        <p class="hint">원장·실장 계정 또는 '등하원 키오스크' 역할 계정을 쓰세요. 비밀번호는 기기에 저장하지 않습니다.</p>
      </form>
    </main>

    <main v-else-if="phase === 'tenant'" class="center">
      <div class="login card">
        <div class="login-head"><School :size="28" /><h1>학원 선택</h1><p>이 기기에서 출결을 받을 학원을 고르세요.</p></div>
        <button v-for="t in tenantChoices" :key="t.tenantId" class="tenant" @click="enter(t)">
          <School :size="18" /><span>{{ t.name }}</span>
        </button>
      </div>
    </main>

    <!-- 키패드 -->
    <main v-else class="pad-area">
      <section class="display" :class="{ shake }">
        <p class="label">학생 번호를 누르고 확인을 누르세요</p>
        <div class="number" :class="{ empty: !digits }">{{ digits || '번호' }}</div>
        <p class="error" role="alert">{{ errorText }}</p>
      </section>

      <section class="keypad" aria-label="숫자 키패드">
        <button v-for="k in KEYS" :key="k" class="key" @click="press(k)">{{ k }}</button>
        <button class="key soft" aria-label="모두 지우기" @click="clear">지움</button>
        <button class="key" @click="press('0')">0</button>
        <button class="key soft" aria-label="한 글자 지우기" @click="back"><Delete :size="26" /></button>
        <button class="key ok" :disabled="busy" @click="confirmNumber">확인</button>
      </section>

    </main>

    <!-- 학생 확인 → 등원/하원 선택 -->
    <Transition name="sheet">
      <div v-if="candidate" class="overlay" @click.self="cancel">
        <div class="sheet" :class="{ wide: sheetTab === 'study' }" role="dialog" aria-modal="true" :aria-label="`${candidate.name} 학생 등하원`">
          <button class="close" aria-label="취소" @click="cancel"><X :size="22" /></button>
          <div v-if="studyEnabled" class="sheet-tabs" role="tablist">
            <button role="tab" :aria-selected="sheetTab === 'checkin'" :class="{ on: sheetTab === 'checkin' }" @click="sheetTab = 'checkin'; touch()">등원·하원</button>
            <button role="tab" :aria-selected="sheetTab === 'study'" :class="{ on: sheetTab === 'study' }" @click="openStudy()">
              오늘 학습<span v-if="studySaved" class="badge">{{ studySaved }}</span>
            </button>
          </div>
          <div v-if="studyEnabled" v-show="sheetTab === 'study'" class="study-tab">
            <h3>{{ candidate.name }} · 오늘 공부한 내용</h3>
            <p v-if="studyNotice" class="notice" role="alert">{{ studyNotice }}</p>
            <KioskStudyPanel ref="studyPanel" :student-no="candidate.studentNo" @touch="touch" @saved="(n: number) => (studySaved = n)" />
            <div class="study-actions">
              <NButton size="large" secondary :disabled="busy" @click="saveStudy(false)">저장</NButton>
              <NButton size="large" type="primary" :disabled="busy" @click="saveStudy(true)"><template #icon><LogOut :size="18" /></template>저장하고 하원</NButton>
            </div>
          </div>
          <template v-if="sheetTab === 'checkin'">
          <div class="avatar">{{ candidate.name.slice(0, 1) }}</div>
          <h2>{{ candidate.name }}</h2>
          <p class="muted">{{ candidate.grade ?? '' }} · {{ candidate.studentNo }}번</p>
          <p v-if="candidate.lastDirection" class="last">오늘 {{ time(candidate.lastCheckedAt) }} {{ candidate.lastDirection === 'IN' ? '등원' : '하원' }}함</p>
          <div class="choices">
            <button class="choice IN" :class="{ suggested: candidate.suggested === 'IN' }" :disabled="busy" @click="submit('IN')">
              <LogIn :size="30" /><span>등원</span>
            </button>
            <button class="choice OUT" :class="{ suggested: candidate.suggested === 'OUT' }" :disabled="busy" @click="submit('OUT')">
              <LogOut :size="30" /><span>하원</span>
            </button>
          </div>
          <p class="muted tiny">본인이 아니면 취소를 누르세요<template v-if="studyMode === 'REQUIRED'"> · 하원 전에 '오늘 학습'을 등록하세요</template></p>
          </template>
        </div>
      </div>
    </Transition>

    <!-- 처리 결과 -->
    <Transition name="fade">
      <div v-if="result" class="overlay result" :class="result.direction" @click="result = null">
        <div class="done">
          <div class="check"><component :is="result.direction === 'IN' ? LogIn : LogOut" :size="54" /></div>
          <h2>{{ result.studentName }} 학생</h2>
          <p class="big">{{ time(result.checkedAt) }} {{ result.direction === 'IN' ? '등원' : '하원' }} 완료</p>
          <p v-for="l in result.lessons" :key="l.className" class="lesson">{{ l.className }} · {{ ATTEND_LABEL[l.status] ?? l.status }}</p>
          <p v-if="NOTIFY_TEXT" class="notify">{{ NOTIFY_TEXT }}</p>
          <!-- 포인트 이벤트 (학습 관리 > 이벤트관리에서 '출결화면 표기'를 켠 이벤트) -->
          <div v-for="p in result.points ?? []" :key="p.eventId" class="pt">
            <p class="pt-msg">출석점수 {{ p.attendancePoints.toLocaleString() }} point 적립되었습니다.<span v-if="p.todayAttendancePoints" class="pt-today"> (오늘 +{{ p.todayAttendancePoints }})</span></p>
            <div class="pt-name"><Gift :size="16" /> {{ p.eventName }}</div>
            <div class="pt-nums">
              <div><span>현재 포인트</span><b>{{ p.points.toLocaleString() }}P</b></div>
              <div v-if="p.basisPoints != null"><span>기준 포인트</span><b>{{ p.basisPoints.toLocaleString() }}P</b></div>
            </div>
            <p class="pt-sub">출결 {{ p.attendancePoints }} · 과제 {{ p.assignmentPoints }} · 특별 {{ p.specialPoints }}</p>
            <p v-if="p.nextGift && p.basisPoints != null" class="pt-sub">{{ (p.basisPoints - p.points).toLocaleString() }}P 더 모으면 '{{ p.nextGift }}'</p>
            <p v-else-if="p.gift" class="pt-sub">'{{ p.gift }}' 받을 수 있어요!</p>
          </div>
          <p class="tiny">{{ result.direction === 'IN' ? '오늘도 화이팅!' : '조심히 들어가세요!' }}</p>
        </div>
      </div>
    </Transition>

    <!-- 관리 메뉴 -->
    <Transition name="sheet">
      <div v-if="eventOpen" class="overlay" @click.self="closeEvents">
        <div class="sheet event-sheet" role="dialog" aria-modal="true" aria-label="이벤트 현황">
          <button class="close" aria-label="닫기" @click="closeEvents"><X :size="22" /></button>
          <!-- 가로 화면: 왼쪽 이벤트 기본 정보 · 오른쪽 랭킹 / 세로 화면: 위아래 -->
          <div class="event-body">
            <section class="event-info">
              <h2><Trophy :size="22" /> 이벤트 현황</h2>
              <ul class="event-list">
                <li v-for="e in eventBoard?.events ?? []" :key="e.id">
                  <b>{{ e.name }}</b>
                  <span>{{ shortDate(e.startDate) }} ~ {{ shortDate(e.endDate) }}</span>
                </li>
              </ul>
              <NButton size="large" block secondary class="event-close wide-only" @click="closeEvents">닫기</NButton>
            </section>
            <section class="event-rank">
              <h3>포인트 랭킹 <small class="muted">TOP 10</small></h3>
              <ol v-if="eventBoard?.ranking.length" class="ranking" @scroll.passive="bumpEventTimer">
                <li v-for="(r, i) in eventBoard.ranking" :key="i" :class="`top${r.rank}`">
                  <span class="rank">{{ r.rank }}</span>
                  <span class="name">{{ r.name }}</span>
                  <b>{{ r.points.toLocaleString() }}P</b>
                </li>
              </ol>
              <p v-else class="muted">아직 쌓인 포인트가 없습니다.</p>
            </section>
          </div>
          <NButton size="large" block secondary class="event-close narrow-only" @click="closeEvents">닫기</NButton>
        </div>
      </div>
      <div v-else-if="adminOpen" class="overlay" @click.self="adminOpen = false">
        <div class="sheet admin" role="dialog" aria-modal="true" aria-label="관리 메뉴">
          <button class="close" aria-label="닫기" @click="adminOpen = false"><X :size="22" /></button>
          <h2>관리 메뉴</h2>
          <p class="muted">{{ academyName }} · {{ operator }}</p>
          <ul class="status">
            <li><span>화면 꺼짐 방지</span><b :class="device.wake.value">{{ device.wake.value === 'on' ? '켜짐' : device.wake.value === 'off' ? '대기 (화면을 한 번 누르세요)' : '이 브라우저는 지원 안 함' }}</b></li>
            <li><span>로그인 유지</span><b class="on">{{ REAL ? '10분마다 자동 갱신' : '예시 모드' }}</b></li>
            <li><span>화면 색상</span><b>{{ app.isDark ? '야간 (어두운 화면)' : '주간 (밝은 화면)' }}</b></li>
            <li><span>설치</span><b>{{ device.standalone.value ? '앱으로 실행 중' : '브라우저에서 실행 중' }}</b></li>
          </ul>
          <div class="admin-actions">
            <NButton v-if="device.canInstall.value" type="primary" size="large" @click="device.install()"><template #icon><Download :size="18" /></template>홈 화면에 설치</NButton>
            <p v-else-if="!device.standalone.value && device.isIos" class="hint">iPhone·iPad: Safari 공유 버튼 → '홈 화면에 추가'</p>
            <NButton size="large" secondary @click="app.toggleTheme()"><template #icon><component :is="app.isDark ? Sun : Moon" :size="18" /></template>{{ app.isDark ? '주간 모드로 바꾸기' : '야간 모드로 바꾸기' }}</NButton>
            <NButton size="large" secondary @click="device.toggleFullscreen()"><template #icon><Expand :size="18" /></template>전체 화면</NButton>
            <NButton size="large" secondary @click="router.push('/dashboard')"><template #icon><ArrowLeftRight :size="18" /></template>백오피스로</NButton>
            <NButton size="large" type="error" :ghost="!confirmSignOut" @click="signOut"><template #icon><LogOut :size="18" /></template>{{ confirmSignOut ? '한 번 더 누르면 로그아웃' : '로그아웃' }}</NButton>
          </div>
        </div>
      </div>
    </Transition>
  </div>
</template>

<style scoped>
.kiosk {
  min-height: 100dvh;
  display: flex;
  flex-direction: column;
  background:
    radial-gradient(circle at 15% 0%, rgba(124, 116, 255, 0.22), transparent 45%),
    radial-gradient(circle at 90% 100%, rgba(34, 211, 238, 0.16), transparent 45%),
    var(--page);
  color: var(--text-1);
  padding: env(safe-area-inset-top) env(safe-area-inset-right) env(safe-area-inset-bottom) env(safe-area-inset-left);
  user-select: none;
  -webkit-tap-highlight-color: transparent;
  touch-action: manipulation;
}
.top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 14px 18px;
}
.brand {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
}
.event-link {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  margin-left: 4px;
  padding: 7px 14px;
  border: none;
  border-radius: 999px;
  background: var(--brand-grad);
  color: #fff;
  font-size: 14px;
  font-weight: 800;
  cursor: pointer;
  white-space: nowrap;
}
/* .sheet(520px)보다 뒤에 와도 이기도록 .sheet.event-sheet 로 쓴다 */
.sheet.event-sheet {
  width: min(760px, 96vw);
  max-height: 92vh;
  overflow: auto;
  text-align: left;
}
.event-sheet h2 {
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 0 0 14px;
  font-size: 22px;
}
.event-sheet h3 {
  margin: 18px 0 8px;
  font-size: 17px;
}
.event-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.event-list li {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 16px;
  white-space: nowrap;
  padding: 10px 14px;
  border-radius: 12px;
  background: var(--surface-2);
}
.event-list b {
  font-size: 16px;
}
.event-list span {
  color: var(--text-2);
  font-variant-numeric: tabular-nums;
}
.event-sheet {
  display: flex;
  flex-direction: column;
}
/* 랭킹은 전체를 보여 주고, 많으면 이 목록만 세로로 스크롤한다 (이벤트·닫기 버튼은 그대로 보임) */
.ranking {
  list-style: none;
  margin: 0;
  padding: 0 4px 0 0;
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-height: 0;
  max-height: 46vh;
  overflow-y: auto;
  overscroll-behavior: contain;
  -webkit-overflow-scrolling: touch;
}
.ranking li {
  flex: none;
}
.ranking li {
  display: grid;
  grid-template-columns: 40px 1fr auto;
  white-space: nowrap;
  align-items: center;
  gap: 10px;
  padding: 9px 14px;
  border-radius: 12px;
  border: 1px solid var(--border);
  font-size: 17px;
}
.ranking .rank {
  font-weight: 800;
  color: var(--text-2);
  text-align: center;
}
.ranking .name {
  font-weight: 700;
}
.ranking b {
  font-variant-numeric: tabular-nums;
}
.ranking li.top1 {
  background: color-mix(in srgb, #f5b301 18%, transparent);
  border-color: #f5b301;
}
.ranking li.top2 {
  background: color-mix(in srgb, #9aa4b2 16%, transparent);
}
.ranking li.top3 {
  background: color-mix(in srgb, #c47a3a 14%, transparent);
}
.event-close {
  margin-top: 16px;
}
.event-body {
  display: flex;
  flex-direction: column;
  min-height: 0;
}
.event-info,
.event-rank {
  display: flex;
  flex-direction: column;
  min-height: 0;
}
.wide-only {
  display: none;
}
/* 가로 화면(태블릿 눕힘 등): 왼쪽 이벤트 기본 정보, 오른쪽 랭킹 */
@media (orientation: landscape) and (min-width: 700px) {
  .sheet.event-sheet {
    width: min(1200px, 96vw);
    max-height: 92vh;
  }
  .event-body {
    display: grid;
    grid-template-columns: minmax(340px, 1fr) minmax(360px, 1fr);
    gap: 24px;
    align-items: stretch;
  }
  .event-info {
    padding-right: 24px;
    border-right: 1px solid var(--border);
  }
  .event-info .event-list {
    flex: 1;
  }
  .event-rank h3 {
    margin-top: 0;
    line-height: 34px;
  }
  .event-rank .ranking {
    max-height: calc(92vh - 140px);
  }
  .wide-only {
    display: flex;
  }
  .narrow-only {
    display: none;
  }
}
.brand div {
  display: flex;
  flex-direction: column;
  min-width: 0;
}
.brand strong {
  font-size: 15px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.brand span,
.clock span {
  font-size: 12px;
  color: var(--text-3);
}
.clock {
  display: flex;
  flex-direction: column;
  align-items: center;
}
.clock b {
  font-size: 22px;
  font-variant-numeric: tabular-nums;
  letter-spacing: 0.02em;
}
.gear {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 8px 10px;
  border-radius: 12px;
  border: 1px solid var(--border);
  background: var(--surface);
  color: var(--text-2);
  cursor: pointer;
}
.center {
  flex: 1;
  display: grid;
  place-items: center;
  padding: 16px;
}
.card {
  background: var(--surface);
  border: 1px solid var(--border);
  border-radius: 22px;
}
.login {
  width: min(420px, 100%);
  display: grid;
  gap: 12px;
  padding: 24px;
}
.login-head {
  text-align: center;
  display: grid;
  justify-items: center;
  gap: 6px;
  margin-bottom: 6px;
}
.login-head h1 {
  margin: 0;
  font-size: 20px;
}
.login-head p,
.hint {
  margin: 0;
  font-size: 12.5px;
  color: var(--text-3);
  text-align: center;
}
.err {
  margin: 0;
  color: var(--critical-text, #e66767);
  font-size: 13px;
}
.tenant {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 14px;
  border-radius: 14px;
  border: 1px solid var(--border);
  background: var(--surface-2);
  color: inherit;
  font: inherit;
  font-weight: 700;
  cursor: pointer;
}
.spinner {
  width: 36px;
  height: 36px;
  border-radius: 50%;
  border: 3px solid var(--border);
  border-top-color: var(--brand);
  animation: spin 0.8s linear infinite;
}
@keyframes spin {
  to {
    transform: rotate(360deg);
  }
}

/* 키패드 */
.pad-area {
  flex: 1;
  width: min(520px, 100%);
  margin: 0 auto;
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: 4px 16px 16px;
}
.display {
  text-align: center;
  padding: 10px 0 0;
}
.display .label {
  margin: 0 0 8px;
  color: var(--text-2);
  font-size: 15px;
}
.number {
  font-size: clamp(44px, 12vw, 64px);
  font-weight: 800;
  letter-spacing: 0.12em;
  font-variant-numeric: tabular-nums;
  min-height: 1.25em;
  line-height: 1.2;
}
.number.empty {
  color: var(--text-3);
  opacity: 0.45;
  letter-spacing: 0;
}
.display .error {
  min-height: 20px;
  margin: 6px 0 0;
  color: var(--critical-text, #e66767);
  font-weight: 700;
  font-size: 14px;
}
.shake {
  animation: shake 0.4s;
}
@keyframes shake {
  20%,
  60% {
    transform: translateX(-10px);
  }
  40%,
  80% {
    transform: translateX(10px);
  }
}
.keypad {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 10px;
}
.key {
  height: clamp(62px, 9.5dvh, 86px);
  border-radius: 18px;
  border: 1px solid var(--border);
  background: var(--surface);
  color: var(--text-1);
  font: inherit;
  font-size: 30px;
  font-weight: 700;
  cursor: pointer;
  display: grid;
  place-items: center;
  transition:
    transform 0.08s,
    background 0.15s;
}
.key:active {
  transform: scale(0.96);
  background: var(--surface-2);
}
.key.soft {
  font-size: 17px;
  color: var(--text-2);
  background: transparent;
}
.key.ok {
  grid-column: 1 / -1;
  font-size: 22px;
  color: #fff;
  border: none;
  background: var(--brand-grad);
  box-shadow: 0 12px 30px -12px rgba(124, 116, 255, 0.7);
}
.key.ok:disabled {
  opacity: 0.6;
}
/* 등원·하원 색 */
.choice.IN,
.result.IN .check {
  background: #0c8a5a;
}
.choice.OUT,
.result.OUT .check {
  background: #2f6fd6;
}
.muted {
  color: var(--text-3);
}
.tiny {
  font-size: 12px;
}

/* 확인 시트 */
.overlay {
  position: fixed;
  inset: 0;
  background: rgba(5, 8, 20, 0.6);
  backdrop-filter: blur(6px);
  display: grid;
  place-items: end center;
  z-index: 20;
}
.sheet {
  position: relative;
  width: min(520px, 100%);
  background: var(--surface);
  border: 1px solid var(--border);
  border-radius: 28px 28px 0 0;
  padding: 28px 20px calc(24px + env(safe-area-inset-bottom));
  text-align: center;
}
@media (min-width: 700px) {
  .overlay {
    place-items: center;
  }
  .sheet {
    border-radius: 28px;
  }
}
.sheet.wide {
  width: min(980px, 100%);
}
.sheet-tabs {
  display: inline-flex;
  gap: 4px;
  padding: 4px;
  border-radius: 14px;
  background: var(--surface-2);
  margin-bottom: 8px;
}
.sheet-tabs button {
  border: none;
  background: transparent;
  color: var(--text-2);
  font: inherit;
  font-size: 16px;
  font-weight: 600;
  padding: 8px 18px;
  border-radius: 10px;
  cursor: pointer;
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.sheet-tabs button.on {
  background: var(--surface);
  color: var(--brand);
  box-shadow: 0 1px 3px rgba(0, 0, 0, 0.12);
}
.badge {
  background: var(--brand);
  color: #fff;
  border-radius: 999px;
  font-size: 12px;
  padding: 0 7px;
}
.study-tab h3 {
  margin: 6px 0 8px;
  font-size: 20px;
}
.notice {
  color: #b45309;
  font-weight: 700;
}
.study-actions {
  display: flex;
  justify-content: flex-end;
  gap: 10px;
  margin-top: 12px;
}
.sheet h2 {
  margin: 10px 0 2px;
  font-size: 30px;
}
.sheet p {
  margin: 4px 0;
}
.close {
  position: absolute;
  top: 14px;
  right: 14px;
  border: none;
  background: var(--surface-2);
  color: var(--text-2);
  border-radius: 50%;
  width: 40px;
  height: 40px;
  display: grid;
  place-items: center;
  cursor: pointer;
}
.avatar {
  width: 72px;
  height: 72px;
  margin: 0 auto;
  border-radius: 50%;
  display: grid;
  place-items: center;
  font-size: 30px;
  font-weight: 800;
  color: #fff;
  background: var(--brand-grad);
}
.last {
  color: var(--text-2);
  font-weight: 700;
}
.choices {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
  margin: 20px 0 10px;
}
.choice {
  height: 120px;
  border: 3px solid transparent;
  border-radius: 22px;
  color: #fff;
  font: inherit;
  font-size: 26px;
  font-weight: 800;
  display: grid;
  place-items: center;
  align-content: center;
  gap: 6px;
  cursor: pointer;
  opacity: 0.8;
}
.choice.suggested {
  opacity: 1;
  border-color: #fff;
  box-shadow: 0 0 0 4px rgba(255, 255, 255, 0.18);
}
.choice:active {
  transform: scale(0.97);
}

/* 포인트 이벤트 */
.pt {
  margin: 14px 0 4px;
  padding: 12px 14px;
  border-radius: 16px;
  background: var(--surface-2);
  text-align: center;
}
.pt-msg {
  margin: 0 0 8px;
  font-size: 17px;
  font-weight: 700;
}
.pt-today {
  font-weight: 600;
  color: var(--text-2);
}
.pt-name {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-weight: 700;
  color: var(--text-2);
}
.pt-nums {
  display: flex;
  justify-content: center;
  gap: 28px;
  margin: 8px 0 4px;
}
.pt-nums div {
  display: grid;
  gap: 2px;
}
.pt-nums span {
  font-size: 12.5px;
  color: var(--text-2);
}
.pt-nums b {
  font-size: 24px;
}
.pt-sub {
  margin: 2px 0 0;
  font-size: 13px;
  color: var(--text-2);
}

/* 결과 */
.result {
  place-items: center;
}
.done {
  width: min(460px, calc(100% - 32px));
  text-align: center;
  background: var(--surface);
  border-radius: 28px;
  padding: 30px 22px;
  border: 1px solid var(--border);
  max-height: calc(100dvh - 32px);
  overflow-y: auto;
}
.check {
  width: 96px;
  height: 96px;
  margin: 0 auto 10px;
  border-radius: 50%;
  display: grid;
  place-items: center;
  color: #fff;
  animation: pop 0.35s ease-out;
}
@keyframes pop {
  from {
    transform: scale(0.6);
    opacity: 0;
  }
}
.done h2 {
  margin: 4px 0;
  font-size: 26px;
}
.big {
  font-size: 21px;
  font-weight: 800;
  margin: 4px 0 10px;
}
.lesson {
  margin: 2px 0;
  color: var(--text-2);
}
.notify {
  margin: 10px 0 4px;
  color: var(--text-2);
  font-size: 14px;
}

/* 관리 메뉴 */
.admin h2 {
  font-size: 22px;
}
.status {
  list-style: none;
  padding: 0;
  margin: 16px 0;
  text-align: left;
}
.status li {
  display: flex;
  justify-content: space-between;
  gap: 12px;
  padding: 10px 2px;
  border-bottom: 1px solid var(--border);
  font-size: 14px;
}
.status b.on {
  color: var(--good-text, #3ccf8e);
}
.status b.off {
  color: var(--warning-text, #fab219);
}
.admin-actions {
  display: grid;
  gap: 10px;
}

.sheet-enter-active,
.sheet-leave-active,
.fade-enter-active,
.fade-leave-active {
  transition: opacity 0.2s;
}
.sheet-enter-active .sheet,
.sheet-leave-active .sheet {
  transition: transform 0.25s ease;
}
.sheet-enter-from,
.sheet-leave-to,
.fade-enter-from,
.fade-leave-to {
  opacity: 0;
}
.sheet-enter-from .sheet,
.sheet-leave-to .sheet {
  transform: translateY(40px);
}
/* 휴대폰 가로: 높이가 낮으니 번호는 왼쪽, 키패드는 오른쪽에 두고 키 높이를 화면 높이에 맞춘다 */
@media (orientation: landscape) and (max-height: 600px) {
  .top {
    padding: 6px 16px;
  }
  .clock b {
    font-size: 18px;
  }
  .pad-area {
    width: min(960px, 100%);
    flex-direction: row;
    align-items: center;
    gap: 24px;
    padding: 0 20px 10px;
  }
  .display {
    flex: 1;
    padding: 0;
  }
  .number {
    font-size: clamp(36px, 11dvh, 60px);
  }
  .keypad {
    flex: 1.2;
    gap: 8px;
  }
  .key {
    height: clamp(40px, calc((100dvh - 110px) / 5), 72px);
    border-radius: 14px;
    font-size: 24px;
  }
  .key.ok {
    font-size: 19px;
  }
  .overlay {
    place-items: center;
  }
  .sheet,
  .done {
    max-height: calc(100dvh - 16px);
    overflow-y: auto;
    border-radius: 24px;
  }
  .sheet {
    padding: 16px 20px;
  }
  .avatar {
    width: 48px;
    height: 48px;
    font-size: 22px;
  }
  .sheet h2 {
    margin-top: 4px;
    font-size: 24px;
  }
  .choices {
    margin: 12px 0 6px;
  }
  .choice {
    height: 84px;
    font-size: 22px;
  }
  .done {
    padding: 18px 22px;
  }
  .check {
    width: 64px;
    height: 64px;
  }
  .center {
    padding: 8px 16px;
  }
}
@media (prefers-reduced-motion: reduce) {
  .shake,
  .check {
    animation: none;
  }
}
</style>
