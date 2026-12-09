<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { NAlert, NButton, NInput, NInputNumber, NPopconfirm, NQrCode, NRadioButton, NRadioGroup, NSpin, NSwitch, useMessage } from 'naive-ui'
import { BatteryCharging, Download, KeyRound, Smartphone, Trash2 } from '@lucide/vue'
import CopyField from '@/components/CopyField.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import {
  apkDownloadUrl,
  deleteSmsDevice,
  getSmsAppInfo,
  getSmsDevice,
  issuePairingKey,
  saveSmsDevice,
  saveSmsDeviceItem,
  serverOrigin,
  type PairingKey,
  type SmsAppInfo,
  type SmsDevice,
  type SmsDeviceSettings,
  type SmsRoute,
} from '@/api/smsDevice'
import { fromNow } from '@/utils/format'

/** 학원 설정 > 휴대폰 문자: 문자 발송 방식(대행사/학원 휴대폰), 앱 내려받기, 휴대폰 연결·관리 */
const message = useMessage()
const data = ref<SmsDeviceSettings | null>(null)
const app = ref<SmsAppInfo | null>(null)
const route = ref<SmsRoute>('VENDOR')
const dailyLimit = ref(400)
const saving = ref(false)
const issuing = ref(false)
const pairing = ref<PairingKey | null>(null)
const now = ref(Date.now())
const names = ref<Record<string, string>>({})
const apkUrl = apkDownloadUrl()
const server = serverOrigin()
let timer: ReturnType<typeof setInterval> | undefined

function apply(d: SmsDeviceSettings) {
  data.value = d
  route.value = d.route
  dailyLimit.value = d.dailyLimit
  names.value = Object.fromEntries(d.devices.map((x) => [x.id, x.name]))
  // 연결 키로 휴대폰이 연결되면 키 안내를 닫는다
  if (pairing.value && !d.pairingExpiresAt) pairing.value = null
}

async function load() {
  try {
    apply(await getSmsDevice())
  } catch (e) {
    message.error(e instanceof Error ? e.message : '휴대폰 문자 설정을 불러오지 못했습니다.')
  }
}

onMounted(async () => {
  await load()
  getSmsAppInfo()
    .then((i) => (app.value = i))
    .catch(() => (app.value = { available: false }))
  // 기기 상태(온라인·배터리·오늘 보낸 수)를 보여 주므로 10초마다 새로 읽는다
  timer = setInterval(() => {
    now.value = Date.now()
    if (Math.floor(now.value / 1000) % 10 === 0) void refresh()
  }, 1000)
})
onBeforeUnmount(() => clearInterval(timer))

async function refresh() {
  try {
    const d = await getSmsDevice()
    const changed = d.route !== data.value?.route || d.dailyLimit !== data.value?.dailyLimit
    data.value = d
    if (changed) apply(d)
    if (pairing.value && !d.pairingExpiresAt) pairing.value = null
  } catch {
    // 다음 주기에 다시 읽는다
  }
}

const enabledDevices = computed(() => data.value?.devices.filter((d) => d.enabled).length ?? 0)
const dirty = computed(() => !!data.value && (route.value !== data.value.route || dailyLimit.value !== data.value.dailyLimit))
const remaining = computed(() => {
  if (!pairing.value) return ''
  const s = Math.max(0, Math.floor((new Date(pairing.value.expiresAt).getTime() - now.value) / 1000))
  return s === 0 ? '만료됨' : `${Math.floor(s / 60)}분 ${String(s % 60).padStart(2, '0')}초 남음`
})
const appSize = computed(() => (app.value?.size ? `${(app.value.size / 1024 / 1024).toFixed(1)}MB` : ''))

async function save() {
  saving.value = true
  try {
    apply(await saveSmsDevice({ route: route.value, dailyLimit: dailyLimit.value }))
    message.success(route.value === 'DEVICE' ? '저장했습니다. 이제 문자는 학원 휴대폰으로 보냅니다.' : '저장했습니다. 문자는 문자 대행사로 보냅니다.')
  } catch (e) {
    message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  } finally {
    saving.value = false
  }
}

async function issue() {
  issuing.value = true
  try {
    pairing.value = await issuePairingKey()
    await refresh()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '연결 키를 발급하지 못했습니다.')
  } finally {
    issuing.value = false
  }
}

async function toggle(d: SmsDevice, enabled: boolean) {
  try {
    apply(await saveSmsDeviceItem(d.id, { enabled }))
  } catch (e) {
    message.error(e instanceof Error ? e.message : '바꾸지 못했습니다.')
  }
}
async function rename(d: SmsDevice) {
  const name = (names.value[d.id] ?? '').trim()
  if (!name || name === d.name) return
  try {
    apply(await saveSmsDeviceItem(d.id, { name }))
    message.success('이름을 바꿨습니다.')
  } catch (e) {
    message.error(e instanceof Error ? e.message : '이름을 바꾸지 못했습니다.')
  }
}
async function remove(d: SmsDevice) {
  try {
    apply(await deleteSmsDevice(d.id))
    message.success(`${d.name} 연결을 해제했습니다.`)
  } catch (e) {
    message.error(e instanceof Error ? e.message : '연결을 해제하지 못했습니다.')
  }
}

function deviceStatus(d: SmsDevice) {
  if (!d.enabled) return { tone: 'neutral', label: '사용 안 함' } as const
  if (d.online) return { tone: 'good', label: '연결됨' } as const
  return { tone: 'critical', label: '응답 없음' } as const
}
</script>

<template>
  <NSpin :show="!data">
    <div v-if="data" class="sms">
      <NAlert type="info" :bordered="false">
        <template #icon><Smartphone :size="18" /></template>
        학원 휴대폰(안드로이드)에 <strong>Sigma 문자·출결 앱</strong>을 설치하면 등하원 알림·수납 안내 같은 문자를 그 휴대폰의 요금제로 보낼 수 있습니다(메시지 포인트 차감 없음).
        같은 앱으로 학원 입구의 <strong>출결 등록 화면</strong>도 띄울 수 있습니다. 알림톡은 지금처럼 카카오로 나갑니다.
      </NAlert>

      <!-- 1. 발송 방식 -->
      <section class="box">
        <h3>문자 발송 방식</h3>
        <NRadioGroup v-model:value="route">
          <NRadioButton value="VENDOR">문자 대행사 (솔라피 등)</NRadioButton>
          <NRadioButton value="DEVICE" :disabled="!enabledDevices">학원 휴대폰 앱</NRadioButton>
        </NRadioGroup>
        <p class="muted small">
          <template v-if="route === 'VENDOR'">운영 콘솔에 등록된 문자 대행사로 보내고 건당 메시지 포인트(SMS·LMS 단가)를 씁니다. 가장 안정적입니다.</template>
          <template v-else>연결된 휴대폰이 문자를 받아 직접 보냅니다. 휴대폰이 꺼져 있으면 켜질 때까지 기다렸다가 보내고, 24시간 안에 못 보내면 실패로 처리합니다.</template>
          <template v-if="!enabledDevices"> 휴대폰 앱 방식은 아래에서 휴대폰을 먼저 연결해야 고를 수 있습니다.</template>
        </p>
        <div class="line">
          <span class="lbl">휴대폰 한 대의 하루 발송 한도</span>
          <NInputNumber v-model:value="dailyLimit" :min="1" :max="2000" :step="50" style="width: 140px">
            <template #suffix>건</template>
          </NInputNumber>
          <span class="muted small">통신사 무제한 요금제도 보통 하루 약 500건까지만 허용합니다. 넘으면 다음 날 이어서 보냅니다.</span>
        </div>
        <div v-if="data.waiting" class="muted small">휴대폰 발송 대기 중인 문자: <strong>{{ data.waiting }}건</strong></div>
        <div class="actions">
          <NButton type="primary" :disabled="!dirty" :loading="saving" @click="save">저장</NButton>
        </div>
      </section>

      <!-- 2. 앱 내려받기 -->
      <section class="box">
        <h3>1단계 · 휴대폰에 앱 설치</h3>
        <div class="install">
          <div class="qr">
            <NQrCode :value="apkUrl" :size="148" :padding="8" error-correction-level="M" />
            <span class="muted small">휴대폰 카메라로 찍기</span>
          </div>
          <div class="col grow">
            <template v-if="app?.available === false">
              <NAlert type="warning" :bordered="false">서버에 앱 파일이 없습니다. 관리자에게 앱 배포를 요청하세요.</NAlert>
            </template>
            <template v-else>
              <div>
                <NButton tag="a" :href="apkUrl" type="primary" download="sigma-sms.apk">
                  <template #icon><Download :size="16" /></template>
                  앱 내려받기 (APK{{ app?.versionName ? ` · v${app.versionName}` : '' }}{{ appSize ? ` · ${appSize}` : '' }})
                </NButton>
              </div>
              <CopyField :value="apkUrl" />
              <ol class="steps small">
                <li>학원 휴대폰에서 QR을 찍거나 위 주소를 열어 <strong>sigma-sms.apk</strong>를 내려받습니다.</li>
                <li>"이 유형의 파일은 기기에 손상을 줄 수 있습니다" 경고가 나오면 <strong>무시하고 다운로드</strong>를 누릅니다.</li>
                <li>파일을 열고 "출처를 알 수 없는 앱 설치"를 <strong>허용</strong>한 뒤 설치합니다.</li>
                <li>앱을 열고 <strong>문자 보내기·알림 권한을 허용</strong>, <strong>배터리 최적화 제외</strong>를 설정합니다.</li>
              </ol>
              <div class="restricted">
                <p class="lbl">문자 권한이 '앱의 액세스가 거부됨'으로 허용되지 않으면</p>
                <p class="muted small">APK로 직접 설치한 앱은 안드로이드가 문자 권한을 막아 둡니다(안드로이드 13 이상). 한 번만 풀어 주면 됩니다.</p>
                <ol class="steps small">
                  <li><strong>설정 → 애플리케이션 → Sigma 문자·출결</strong>로 들어갑니다. SMS 권한 화면이 아니라 앱 이름과 아이콘이 위에 나오는 첫 화면입니다.</li>
                  <li>오른쪽 위 <strong>⋮(점 3개)</strong>를 누릅니다.</li>
                  <li><strong>"제한된 설정 허용"</strong>을 누르고 PIN, 패턴 또는 지문으로 확인합니다.</li>
                  <li>같은 화면에서 <strong>권한 → SMS → 허용</strong>을 선택합니다.</li>
                  <li>앱으로 돌아가 <strong>「문자 발송 시작」</strong>을 누릅니다.</li>
                </ol>
                <p class="muted small">⋮에 "제한된 설정 허용"이 없으면 SMS 권한 화면에서 허용을 한 번 눌러 거부 안내를 띄운 뒤 다시 보세요. 그래도 없으면 설정 → 보안 및 개인정보 보호 → 보안 위험 자동 차단을 끕니다.</p>
              </div>
              <span class="muted small">안드로이드 8.0 이상만 지원합니다(아이폰은 문자 자동 발송이 불가능). 학원 전용 공기계에 문자 요금제 유심을 넣고 충전기에 꽂아 두는 것을 권장합니다.</span>
            </template>
          </div>
        </div>
      </section>

      <!-- 3. 연결 키 -->
      <section class="box">
        <h3>2단계 · 앱에서 학원 연결</h3>
        <p class="muted small">[연결 키 발급]을 누르고, 앱의 '문자 발송 연결'에 아래 서버 주소와 연결 키를 입력하세요. 키는 10분 동안 한 번만 쓸 수 있습니다.</p>
        <div v-if="pairing" class="pairing">
          <div class="field">
            <span class="lbl">서버 주소</span>
            <CopyField :value="server" />
          </div>
          <div class="field">
            <span class="lbl">연결 키</span>
            <div class="key">{{ pairing.key }}</div>
            <span class="muted small">{{ remaining }}</span>
          </div>
        </div>
        <div>
          <NButton :loading="issuing" @click="issue">
            <template #icon><KeyRound :size="16" /></template>
            {{ pairing ? '새 연결 키 발급' : '연결 키 발급' }}
          </NButton>
        </div>
      </section>

      <!-- 4. 연결된 휴대폰 -->
      <section class="box">
        <h3>연결된 휴대폰 <span class="muted">{{ data.devices.length }}대</span></h3>
        <p v-if="!data.devices.length" class="muted small">아직 연결된 휴대폰이 없습니다.</p>
        <div v-for="d in data.devices" :key="d.id" class="device">
          <div class="dev-head">
            <NInput v-model:value="names[d.id]" size="small" maxlength="40" style="max-width: 240px" @blur="rename(d)" @keyup.enter="rename(d)" />
            <StatusBadge :tone="deviceStatus(d).tone" :label="deviceStatus(d).label" />
            <span class="grow" />
            <NSwitch :value="d.enabled" size="small" @update:value="(v: boolean) => toggle(d, v)">
              <template #checked>사용</template>
              <template #unchecked>중지</template>
            </NSwitch>
            <NPopconfirm @positive-click="remove(d)">
              <template #trigger>
                <NButton size="small" quaternary type="error">
                  <template #icon><Trash2 :size="15" /></template>
                  연결 해제
                </NButton>
              </template>
              {{ d.name }}의 연결을 해제할까요? 이 휴대폰은 더 이상 문자를 받지 못하고, 다시 쓰려면 새 연결 키가 필요합니다.
            </NPopconfirm>
          </div>
          <div class="meta small muted">
            <span>{{ d.model || '기종 정보 없음' }}{{ d.appVersion ? ` · 앱 v${d.appVersion}` : '' }}</span>
            <span>오늘 <strong>{{ d.sentToday }}</strong>건 보냄</span>
            <span v-if="d.battery != null">
              <BatteryCharging v-if="d.charging" :size="13" /> 배터리 {{ d.battery }}%{{ d.charging ? ' (충전 중)' : '' }}
            </span>
            <span>마지막 응답 {{ d.lastSeenAt ? fromNow(d.lastSeenAt) : '없음' }}</span>
          </div>
          <div v-if="d.lastError" class="small err">앱 오류: {{ d.lastError }}</div>
        </div>
      </section>
    </div>
  </NSpin>
</template>

<style scoped>
.sms {
  display: flex;
  flex-direction: column;
  gap: 14px;
  max-width: 860px;
}
.box {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 16px 18px;
  border-radius: 14px;
  border: 1px solid var(--border);
  background: var(--surface);
}
h3 {
  margin: 0;
  font-size: 15px;
}
p {
  margin: 0;
}
.line {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
}
.lbl {
  font-size: 13px;
  font-weight: 600;
}
.install {
  display: flex;
  gap: 18px;
  align-items: flex-start;
}
.qr {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 6px;
  flex-shrink: 0;
}
.steps {
  margin: 0;
  padding-left: 18px;
  line-height: 1.7;
}
.restricted {
  display: flex;
  flex-direction: column;
  gap: 4px;
  margin-top: 8px;
  padding: 10px 12px;
  border-radius: 10px;
  border-left: 3px solid var(--warning-text, #fab219);
  background: var(--surface-2, rgba(250, 178, 25, 0.08));
}
.pairing {
  display: flex;
  flex-wrap: wrap;
  gap: 18px;
  padding: 14px;
  border-radius: 12px;
  background: var(--surface-2, rgba(91, 91, 240, 0.06));
}
.field {
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-width: 220px;
}
.key {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 28px;
  font-weight: 700;
  letter-spacing: 3px;
}
.device {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 12px 0;
  border-top: 1px solid var(--border);
}
.dev-head {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
}
.meta {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 16px;
}
.meta span {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}
.err {
  color: var(--critical, #dc2626);
}
.grow {
  flex: 1;
  min-width: 0;
}
.col {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.small {
  font-size: 12px;
}
.actions {
  display: flex;
  justify-content: flex-end;
}
@media (max-width: 700px) {
  .install {
    flex-direction: column;
    align-items: stretch;
  }
}
</style>
