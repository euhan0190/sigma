<script setup lang="ts">
import { computed, h, onMounted, reactive, ref } from 'vue'
import {
  NAlert,
  NButton,
  NDataTable,
  NDrawer,
  NDrawerContent,
  NForm,
  NFormItem,
  NInput,
  NInputNumber,
  NModal,
  NSelect,
  NSwitch,
  NTabPane,
  NTabs,
  useDialog,
  useMessage,
  type DataTableColumns,
} from 'naive-ui'
import { History, KeyRound, Mail, MessageSquareText, PlugZap, Save, Search, ShieldCheck, Users } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import SecretField from '@/components/SecretField.vue'
import CopyField from '@/components/CopyField.vue'
import ProviderLogo from '@/components/ProviderLogo.vue'
import { SOCIAL_LABEL, type SocialProvider } from '@/api/auth'
import {
  chargePoints,
  getMailSetting,
  getMessagingSetting,
  getSocialLoginMaster,
  integrationsReal,
  listIntegrationAudit,
  listSocialLogins,
  listTenantChannels,
  listTenantMails,
  MESSAGING_VENDORS,
  saveMailSetting,
  saveMessagingSetting,
  saveSocialLogin,
  saveSocialLoginMaster,
  saveTenantChannel,
  saveTenantMail,
  testMail,
  testMessaging,
  testTenantMail,
  testSms,
  testSocialLogin,
  type ChannelStatus,
  type IntegrationStatus,
  type MailSetting,
  type MessagingSetting,
  type MessagingVendor,
  type SocialLoginSetting,
  type TenantChannel,
  type TenantMail,
} from '@/api/integrations'
import { date, fromNow } from '@/utils/format'

/**
 * 외부 연동 설정 (플랫폼 운영 콘솔, SUPER_ADMIN 전용, FR-PA-026)
 *  - 간편 로그인: 카카오·네이버·구글 OAuth 키
 *  - 메시지 발송: 알림톡·문자 대행사 키, 문자 발신번호, 공용 카카오톡 채널
 *  - 학원별 카카오톡 채널: 학원 이름으로 알림톡을 보내기 위한 발신 프로필 키
 */
const message = useMessage()
const dialog = useDialog()

const STATUS: Record<IntegrationStatus, { tone: 'good' | 'neutral' | 'warning' | 'critical'; label: string }> = {
  CONNECTED: { tone: 'good', label: '연결됨' },
  DISABLED: { tone: 'neutral', label: '사용 안 함' },
  NOT_CONFIGURED: { tone: 'warning', label: '미설정' },
  ERROR: { tone: 'critical', label: '오류' },
}
const CHANNEL_STATUS: Record<ChannelStatus, { tone: 'good' | 'neutral' | 'warning' | 'critical' | 'info'; label: string }> = {
  CONNECTED: { tone: 'good', label: '연결됨' },
  PENDING: { tone: 'info', label: '심사 중' },
  NOT_REGISTERED: { tone: 'neutral', label: '미등록' },
  ERROR: { tone: 'critical', label: '오류' },
}

// 외부 개발자 콘솔에서 값을 찾는 위치 안내
const GUIDE: Record<SocialProvider, { console: string; idLabel: string; secretLabel: string; steps: string[] }> = {
  kakao: {
    console: 'Kakao Developers',
    idLabel: 'REST API 키',
    secretLabel: 'Client Secret',
    steps: ['내 애플리케이션 → 앱 키 → REST API 키', '카카오 로그인 → 활성화 ON, 동의항목에 닉네임(필수)·이메일(선택) 설정', '카카오 로그인 → 보안 → Client Secret (활성화 상태로)', '카카오 로그인 → Redirect URI에 아래 주소 등록'],
  },
  naver: {
    console: 'NAVER Developers',
    idLabel: 'Client ID',
    secretLabel: 'Client Secret',
    steps: ['Application → 내 애플리케이션 → 개요', '사용 API: 네이버 로그인 (이름·이메일 제공 항목 선택)', '로그인 오픈 API 서비스 환경 → Callback URL에 아래 주소 등록'],
  },
  google: {
    console: 'Google Cloud Console',
    idLabel: '클라이언트 ID',
    secretLabel: '클라이언트 보안 비밀번호',
    steps: ['API 및 서비스 → 사용자 인증 정보 → OAuth 2.0 클라이언트 ID (웹 애플리케이션)', 'OAuth 동의 화면 게시 상태 확인', '승인된 리디렉션 URI에 아래 주소 등록'],
  },
}

// =====================================================================
// 간편 로그인
// =====================================================================
const socials = ref<SocialLoginSetting[]>([])
const socialForm = reactive<Record<SocialProvider, { enabled: boolean; clientId: string; clientSecret: string | null }>>({
  kakao: { enabled: false, clientId: '', clientSecret: null },
  naver: { enabled: false, clientId: '', clientSecret: null },
  google: { enabled: false, clientId: '', clientSecret: null },
})
const socialKey = ref(0)
const busy = ref<string | null>(null)

/** 간편 로그인 전체 사용 여부. 끄면 로그인 화면에서 소셜 로그인 버튼이 모두 사라진다 */
const socialMaster = ref(true)
async function loadSocialMaster() {
  socialMaster.value = (await getSocialLoginMaster()).enabled
}
function toggleSocialMaster(enabled: boolean) {
  dialog.warning({
    title: enabled ? '간편 로그인 사용' : '간편 로그인 사용 안 함',
    content: enabled
      ? '로그인 화면에 카카오·네이버·구글 로그인 버튼이 다시 보입니다. 변경 내역은 감사 로그에 남습니다.'
      : '로그인 화면에서 소셜 로그인 버튼이 모두 사라집니다. 사용자는 아이디·비밀번호로만 로그인합니다. 변경 내역은 감사 로그에 남습니다.',
    positiveText: enabled ? '사용' : '사용 안 함',
    negativeText: '취소',
    onPositiveClick: async () => {
      busy.value = 'social-master'
      try {
        socialMaster.value = (await saveSocialLoginMaster(enabled)).enabled
        message.success(enabled ? '간편 로그인을 켰습니다.' : '간편 로그인을 껐습니다. 로그인 화면에서 소셜 로그인 버튼이 사라집니다.')
        await loadAudit()
      } catch (e) {
        message.error((e as Error).message)
      } finally {
        busy.value = null
      }
    },
  })
}

async function loadSocials() {
  socials.value = await listSocialLogins()
  for (const s of socials.value) socialForm[s.provider] = { enabled: s.enabled, clientId: s.clientId, clientSecret: null }
  socialKey.value++
}

function saveSocial(s: SocialLoginSetting) {
  const f = socialForm[s.provider]
  dialog.warning({
    title: `${SOCIAL_LABEL[s.provider]} 간편 로그인 저장`,
    content: `저장하면 실제 로그인 화면에 바로 적용됩니다.${f.clientSecret ? ' Client Secret이 새 값으로 교체됩니다.' : ''} 변경 내역은 감사 로그에 남습니다.`,
    positiveText: '저장',
    negativeText: '취소',
    onPositiveClick: async () => {
      busy.value = `save-${s.provider}`
      try {
        await saveSocialLogin(s.provider, { enabled: f.enabled, clientId: f.clientId, clientSecret: f.clientSecret || null })
        message.success(`${SOCIAL_LABEL[s.provider]} 설정을 저장했습니다.`)
        await Promise.all([loadSocials(), loadAudit()])
      } catch (e) {
        message.error((e as Error).message)
      } finally {
        busy.value = null
      }
    },
  })
}

async function testSocial(provider: SocialProvider) {
  busy.value = `test-${provider}`
  const r = await testSocialLogin(provider)
  busy.value = null
  r.ok ? message.success(`${SOCIAL_LABEL[provider]}: ${r.message}`) : message.error(`${SOCIAL_LABEL[provider]}: ${r.message}`)
  await loadSocials()
}

// =====================================================================
// 메시지 발송
// =====================================================================
const messaging = ref<MessagingSetting | null>(null)
const msgForm = reactive({ vendor: 'NHN_CLOUD' as MessagingVendor, apiKey: '', apiSecret: null as string | null, smsSenderNumber: '', sharedChannelId: '', sharedSenderKey: null as string | null, smsFallback: true, smsAppKey: '', smsSecret: null as string | null })
const msgKey = ref(0)
const testForm = reactive({ phone: '', templateCode: '', templateContent: '' })

async function loadMessaging() {
  messaging.value = await getMessagingSetting()
  const m = messaging.value
  Object.assign(msgForm, { vendor: m.vendor, apiKey: m.apiKey, apiSecret: null, smsSenderNumber: m.smsSenderNumber, sharedChannelId: m.sharedChannelId, sharedSenderKey: null, smsFallback: m.smsFallback, smsAppKey: m.smsAppKey ?? '', smsSecret: null })
  msgKey.value++
}

function saveMessaging() {
  dialog.warning({
    title: '메시지 발송 설정 저장',
    content: '모든 학원의 알림톡·문자 발송에 바로 적용됩니다. 잘못된 키를 저장하면 발송이 실패합니다. 저장 후 연결 테스트를 해 주세요.',
    positiveText: '저장',
    negativeText: '취소',
    onPositiveClick: async () => {
      busy.value = 'save-msg'
      try {
        await saveMessagingSetting({ ...msgForm, apiSecret: msgForm.apiSecret || null, sharedSenderKey: msgForm.sharedSenderKey || null, smsSecret: msgForm.smsSecret || null })
        message.success('메시지 발송 설정을 저장했습니다.')
        await Promise.all([loadMessaging(), loadAudit()])
      } catch (e) {
        message.error((e as Error).message)
      } finally {
        busy.value = null
      }
    },
  })
}

async function runMessagingTest() {
  if (!testForm.phone || !testForm.templateCode) {
    message.warning('받을 번호와 카카오에서 승인된 템플릿 코드를 입력하세요.')
    return
  }
  busy.value = 'test-msg'
  const r = await testMessaging({ ...testForm }).catch((e: Error) => ({ ok: false, message: e.message }))
  busy.value = null
  r.ok ? message.success(r.message) : message.error(r.message)
  await loadMessaging()
}

const smsTest = reactive({ phone: '', text: '[Sigma] 문자 발송 테스트입니다.' })
async function runSmsTest() {
  if (!smsTest.phone || !smsTest.text) {
    message.warning('받을 번호와 내용을 입력하세요.')
    return
  }
  busy.value = 'test-sms'
  const r = await testSms({ ...smsTest }).catch((e: Error) => ({ ok: false, message: e.message }))
  busy.value = null
  r.ok ? message.success(r.message) : message.error(r.message)
}

// =====================================================================
// 학원별 카카오톡 채널
// =====================================================================
const channels = ref<TenantChannel[]>([])
const channelQuery = ref('')
const channelStatus = ref<ChannelStatus | null>(null)
const shownChannels = computed(() =>
  channels.value.filter((c) => (!channelQuery.value || c.tenantName.includes(channelQuery.value) || (c.channelId ?? '').includes(channelQuery.value)) && (!channelStatus.value || c.status === channelStatus.value)),
)
const channelSummary = computed(() => ({
  connected: channels.value.filter((c) => c.status === 'CONNECTED').length,
  pending: channels.value.filter((c) => c.status === 'PENDING').length,
  none: channels.value.filter((c) => c.status === 'NOT_REGISTERED').length,
}))

async function loadChannels() {
  channels.value = await listTenantChannels()
}

const editing = ref<TenantChannel | null>(null)
const chForm = reactive({ channelId: '', senderKey: null as string | null, status: 'NOT_REGISTERED' as ChannelStatus, useSharedChannel: false })
const chKey = ref(0)
function openChannel(c: TenantChannel) {
  editing.value = c
  Object.assign(chForm, { channelId: c.channelId ?? '', senderKey: null, status: c.status, useSharedChannel: c.useSharedChannel })
  chKey.value++
}
async function saveChannel() {
  busy.value = 'save-ch'
  try {
    await saveTenantChannel(editing.value!.tenantId, { ...chForm, senderKey: chForm.senderKey || null })
    message.success(`${editing.value!.tenantName} 채널 설정을 저장했습니다.`)
    editing.value = null
    await Promise.all([loadChannels(), loadAudit()])
  } catch (e) {
    message.error((e as Error).message)
  } finally {
    busy.value = null
  }
}
// 메시지 포인트 충전 (FR-PA-017)
const charging = ref<TenantChannel | null>(null)
const chargeForm = reactive({ amount: 1000 as number | null, memo: '' })
function openCharge(c: TenantChannel) {
  charging.value = c
  chargeForm.amount = 1000
  chargeForm.memo = ''
}
async function saveCharge() {
  if (!chargeForm.amount) return message.warning('충전할 포인트를 입력하세요.')
  busy.value = 'charge'
  try {
    const r = await chargePoints(charging.value!.tenantId, chargeForm.amount, chargeForm.memo || '운영자 충전')
    message.success(`${charging.value!.tenantName} 잔액 ${r.balance.toLocaleString('ko-KR')}P`)
    charging.value = null
    await loadChannels()
  } catch (e) {
    message.error((e as Error).message)
  } finally {
    busy.value = null
  }
}

const statusOptions = (Object.keys(CHANNEL_STATUS) as ChannelStatus[]).map((s) => ({ label: CHANNEL_STATUS[s].label, value: s }))

const channelColumns: DataTableColumns<TenantChannel> = [
  { title: '학원', key: 'tenantName', render: (c) => h('div', null, [h('div', { style: 'font-weight:600' }, c.tenantName), h('div', { class: 'muted small' }, c.planCode)]) },
  { title: '카카오톡 채널', key: 'channelId', render: (c) => c.channelId ?? h('span', { class: 'muted' }, '-') },
  {
    title: '발신 프로필 키',
    key: 'senderKey',
    render: (c) => (c.senderKey.configured ? h('code', { class: 'mask' }, `••••${c.senderKey.last4}`) : h('span', { class: 'muted' }, '없음')),
  },
  integrationsReal
    ? { title: '메시지 포인트', key: 'pointBalance', width: 120, render: (c) => `${(c.pointBalance ?? 0).toLocaleString('ko-KR')}P` }
    : { title: '템플릿', key: 'approvedTemplates', width: 110, render: (c) => `승인 ${c.approvedTemplates ?? 0}${c.pendingTemplates ? ` · 심사 ${c.pendingTemplates}` : ''}` },
  { title: '발송 방식', key: 'useSharedChannel', width: 120, render: (c) => (c.status === 'CONNECTED' ? '학원 채널' : c.useSharedChannel ? '공용 채널' : '문자 대체') },
  { title: '상태', key: 'status', width: 100, render: (c) => h(StatusBadge, { tone: CHANNEL_STATUS[c.status].tone, label: CHANNEL_STATUS[c.status].label }) },
  {
    title: '',
    key: 'a',
    width: 150,
    render: (c) =>
      h('div', { style: 'display:flex;gap:6px' }, [
        h(NButton, { size: 'small', secondary: true, onClick: () => openChannel(c) }, () => '설정'),
        h(NButton, { size: 'small', secondary: true, onClick: () => openCharge(c) }, () => '포인트'),
      ]),
  },
]

// =====================================================================
// 메일 발송 (Gmail 등 SMTP)
// =====================================================================
const mail = ref<MailSetting | null>(null)
const mailForm = reactive({ enabled: false, host: 'smtp.gmail.com', port: 587, username: '', password: null as string | null, fromName: '' })
const mailKey = ref(0)
const mailTestTo = ref('')

async function loadMail() {
  mail.value = await getMailSetting()
  const m = mail.value
  Object.assign(mailForm, { enabled: m.enabled, host: m.host, port: m.port, username: m.username, password: null, fromName: m.fromName })
  mailKey.value++
}

async function saveMail() {
  busy.value = 'save-mail'
  try {
    await saveMailSetting({ ...mailForm, password: mailForm.password || null })
    message.success('메일 발송 설정을 저장했습니다.')
    await Promise.all([loadMail(), loadAudit()])
  } catch (e) {
    message.error((e as Error).message)
  } finally {
    busy.value = null
  }
}

async function runMailTest() {
  if (!mailTestTo.value) return message.warning('테스트 메일을 받을 주소를 입력하세요.')
  busy.value = 'test-mail'
  try {
    const r = await testMail(mailTestTo.value.trim())
    r.ok ? message.success(r.message) : message.error(r.message)
    await loadMail()
  } catch (e) {
    message.error((e as Error).message)
  } finally {
    busy.value = null
  }
}

// --- 학원별 계정 ---
const tenantMails = ref<TenantMail[]>([])
const mailQuery = ref('')
const shownTenantMails = computed(() =>
  tenantMails.value.filter((m) => !mailQuery.value || m.tenantName.includes(mailQuery.value) || m.username.includes(mailQuery.value)),
)
const tenantMailSummary = computed(() => ({
  own: tenantMails.value.filter((m) => m.status === 'CONNECTED').length,
  shared: tenantMails.value.filter((m) => m.status !== 'CONNECTED' && m.useShared).length,
  none: tenantMails.value.filter((m) => m.status !== 'CONNECTED' && !m.useShared).length,
}))

async function loadTenantMails() {
  tenantMails.value = await listTenantMails()
}

const mailEditing = ref<TenantMail | null>(null)
const tmForm = reactive({ enabled: false, host: 'smtp.gmail.com', port: 587, username: '', password: null as string | null, fromName: '', useShared: true })
const tmKey = ref(0)
const tmTestTo = ref('')

function openTenantMail(m: TenantMail) {
  mailEditing.value = m
  Object.assign(tmForm, { enabled: m.enabled, host: m.host, port: m.port, username: m.username, password: null, fromName: m.fromName || m.tenantName, useShared: m.useShared })
  tmTestTo.value = ''
  tmKey.value++
}

async function saveTenantMailSetting() {
  busy.value = 'save-tm'
  try {
    await saveTenantMail(mailEditing.value!.tenantId, { ...tmForm, password: tmForm.password || null })
    message.success('학원 메일 계정을 저장했습니다.')
    mailEditing.value = null
    await Promise.all([loadTenantMails(), loadAudit()])
  } catch (e) {
    message.error((e as Error).message)
  } finally {
    busy.value = null
  }
}

async function runTenantMailTest() {
  if (!tmTestTo.value) return message.warning('테스트 메일을 받을 주소를 입력하세요.')
  busy.value = 'test-tm'
  try {
    const r = await testTenantMail(mailEditing.value!.tenantId, tmTestTo.value.trim())
    r.ok ? message.success(r.message) : message.error(r.message)
    await loadTenantMails()
  } catch (e) {
    message.error((e as Error).message)
  } finally {
    busy.value = null
  }
}

const tenantMailColumns: DataTableColumns<TenantMail> = [
  { title: '학원', key: 'tenantName', render: (m) => h('div', null, [h('div', { style: 'font-weight:600' }, m.tenantName), h('div', { class: 'muted small' }, m.fromName || '-')]) },
  { title: '보내는 주소', key: 'username', render: (m) => m.username || h('span', { class: 'muted' }, '-') },
  {
    title: '앱 비밀번호',
    key: 'password',
    width: 150,
    render: (m) => (m.password.configured ? h('code', { class: 'mask' }, `••••${m.password.last4}`) : h('span', { class: 'muted' }, '없음')),
  },
  { title: '발송 방식', key: 'useShared', width: 120, render: (m) => (m.status === 'CONNECTED' ? '학원 계정' : m.useShared ? '공용 계정' : '보내지 않음') },
  { title: '상태', key: 'status', width: 110, render: (m) => h(StatusBadge, { tone: STATUS[m.status].tone, label: STATUS[m.status].label }) },
  {
    title: '',
    key: 'a',
    width: 90,
    render: (m) => h(NButton, { size: 'small', secondary: true, onClick: () => openTenantMail(m) }, () => '설정'),
  },
]

// =====================================================================
const audit = ref<Awaited<ReturnType<typeof listIntegrationAudit>>>([])
async function loadAudit() {
  audit.value = await listIntegrationAudit()
}

onMounted(() => Promise.all([loadSocialMaster(), loadSocials(), loadMessaging(), loadChannels(), loadMail(), loadTenantMails(), loadAudit()]))
</script>

<template>
  <div class="page">
    <PageHeader title="연동 설정" description="간편 로그인과 알림톡·문자 발송에 쓰는 외부 서비스 키를 관리합니다. 최고 관리자만 볼 수 있습니다." />

    <NAlert type="info" :bordered="false" class="notice rise">
      <template #icon><ShieldCheck :size="18" /></template>
      비밀 값(Secret, 발신 프로필 키)은 서버에 암호화해 저장하며 <b>저장 후에는 다시 볼 수 없습니다</b>. 끝 4자리만 표시되고, 바꾸려면 [변경]을 눌러 새 값을 입력하세요. 모든 변경은 감사 로그에 남습니다.
    </NAlert>

    <NTabs type="line" animated class="card rise tabs">
      <!-- 간편 로그인 -->
      <NTabPane name="social">
        <template #tab><KeyRound :size="15" class="tab-icon" />간편 로그인</template>
        <div class="social-master" :class="{ off: !socialMaster }">
          <div class="grow">
            <strong>간편 로그인 사용</strong>
            <div class="muted small">{{ socialMaster ? '로그인 화면에 소셜 로그인 버튼을 보여 줍니다.' : '로그인 화면에 소셜 로그인 버튼이 보이지 않습니다. 아이디·비밀번호로만 로그인합니다.' }}</div>
          </div>
          <NSwitch :value="socialMaster" :loading="busy === 'social-master'" @update:value="toggleSocialMaster">
            <template #checked>사용</template>
            <template #unchecked>사용 안 함</template>
          </NSwitch>
        </div>
        <div :key="socialKey" class="social-grid" :class="{ dim: !socialMaster }">
          <section v-for="s in socials" :key="s.provider" class="provider" :class="s.provider">
            <header>
              <span class="p-logo" :class="s.provider"><ProviderLogo :provider="s.provider" :size="22" /></span>
              <div class="grow">
                <strong>{{ SOCIAL_LABEL[s.provider] }} 로그인</strong>
                <div class="muted small">{{ GUIDE[s.provider].console }}</div>
              </div>
              <StatusBadge :tone="STATUS[s.status].tone" :label="STATUS[s.status].label" />
            </header>

            <NForm label-placement="top" size="medium">
              <NFormItem label="로그인 화면에 표시">
                <NSwitch v-model:value="socialForm[s.provider].enabled" />
              </NFormItem>
              <NFormItem :label="GUIDE[s.provider].idLabel">
                <NInput v-model:value="socialForm[s.provider].clientId" placeholder="콘솔에서 복사해 붙여넣기" :input-props="{ spellcheck: false, autocomplete: 'off' }" />
              </NFormItem>
              <NFormItem :label="GUIDE[s.provider].secretLabel">
                <SecretField v-model="socialForm[s.provider].clientSecret" :current="s.clientSecret" />
              </NFormItem>
              <NFormItem label="Redirect URI (콘솔에 등록)">
                <CopyField :value="s.redirectUri" />
              </NFormItem>
            </NForm>

            <details class="guide">
              <summary>{{ GUIDE[s.provider].console }}에서 값 찾는 법</summary>
              <ol>
                <li v-for="step in GUIDE[s.provider].steps" :key="step">{{ step }}</li>
              </ol>
            </details>

            <footer>
              <span class="muted tiny">{{ s.lastTestedAt ? `최근 테스트 ${fromNow(s.lastTestedAt)} · ${s.lastTestMessage}` : '테스트 기록 없음' }}</span>
              <div class="row">
                <NButton secondary :loading="busy === `test-${s.provider}`" @click="testSocial(s.provider)"><PlugZap :size="15" style="margin-right: 4px" />연결 테스트</NButton>
                <NButton type="primary" :loading="busy === `save-${s.provider}`" @click="saveSocial(s)"><Save :size="15" style="margin-right: 4px" />저장</NButton>
              </div>
            </footer>
          </section>
        </div>
      </NTabPane>

      <!-- 메시지 발송 -->
      <NTabPane name="messaging">
        <template #tab><MessageSquareText :size="15" class="tab-icon" />메시지 발송</template>
        <div v-if="messaging" :key="msgKey" class="msg-layout">
          <section class="block">
            <div class="between">
              <h3>알림톡·문자 대행사</h3>
              <StatusBadge :tone="STATUS[messaging.status].tone" :label="STATUS[messaging.status].label" />
            </div>
            <NForm label-placement="top" class="two">
              <NFormItem label="대행사"><NSelect v-model:value="msgForm.vendor" :options="MESSAGING_VENDORS" /></NFormItem>
              <NFormItem label="문자 발신번호 (사전 등록 번호)"><NInput v-model:value="msgForm.smsSenderNumber" placeholder="1588-0000" /></NFormItem>
              <NFormItem :label="msgForm.vendor === 'ALIGO' ? '알리고 아이디 (userid)' : 'API Key / App Key'"><NInput v-model:value="msgForm.apiKey" :input-props="{ spellcheck: false, autocomplete: 'off' }" /></NFormItem>
              <NFormItem :label="msgForm.vendor === 'ALIGO' ? '알리고 API Key (발급키)' : 'API Secret'"><SecretField v-model="msgForm.apiSecret" :current="messaging.apiSecret" /></NFormItem>
              <NFormItem v-if="msgForm.vendor !== 'ALIGO'" label="발송 결과 웹훅 URL (대행사 콘솔에 등록)" class="full"><CopyField :value="messaging.webhookUrl" /></NFormItem>
            </NForm>
            <p v-if="msgForm.vendor === 'ALIGO'" class="muted small">
              알리고 사이트 &gt; 문자보내기 &gt; API 신청에서 발급한 키와 아이디를 넣습니다. 발송 서버 IP(이 서버의 공인 IP)를 알리고에 등록해야 합니다.
              알림톡은 알리고에 등록·승인된 템플릿 코드로 보내며, 본문과 버튼은 발송할 때 알리고 템플릿을 조회해 그대로 맞춥니다. 발신번호는 필수입니다.
            </p>
          </section>

          <section class="block">
            <h3>문자(SMS·LMS) 발송</h3>
            <p class="muted small">
              등하원 알림을 '문자'로 정한 학원과 알림톡 실패 시 대체 발송에 씁니다. 발신번호는 위의 사전 등록 번호를 씁니다.
              <template v-if="msgForm.vendor === 'NHN_CLOUD'"> NHN Cloud는 <b>Notification &gt; SMS</b> 상품의 앱키·Secret Key가 알림톡과 따로 있습니다.</template>
              <template v-else-if="msgForm.vendor === 'ALIGO'"> 알리고는 위의 아이디·API Key로 문자도 보냅니다.</template>
              <template v-else> 솔라피는 위의 API Key·Secret으로 문자도 보냅니다.</template>
            </p>
            <NForm v-if="msgForm.vendor === 'NHN_CLOUD'" label-placement="top" class="two">
              <NFormItem label="SMS 앱키 (App Key)"><NInput v-model:value="msgForm.smsAppKey" :input-props="{ spellcheck: false, autocomplete: 'off' }" /></NFormItem>
              <NFormItem label="SMS Secret Key"><SecretField v-model="msgForm.smsSecret" :current="messaging.smsSecret" /></NFormItem>
            </NForm>
            <div class="test-grid sms-test">
              <NInput v-model:value="smsTest.phone" placeholder="받을 휴대폰 번호 010-0000-0000" />
              <NInput v-model:value="smsTest.text" placeholder="보낼 내용" />
              <NButton secondary :loading="busy === 'test-sms'" @click="runSmsTest"><PlugZap :size="15" style="margin-right: 4px" />문자 테스트</NButton>
            </div>
            <p class="muted tiny">저장한 설정으로 실제 문자 1건을 보냅니다. 키를 바꿨다면 먼저 저장하세요.</p>
          </section>

          <section class="block">
            <h3>공용 카카오톡 채널</h3>
            <p class="muted small">자체 채널이 없는 학원은 이 채널 이름으로 알림톡이 나갑니다. 학원별 채널은 '학원별 카카오톡 채널' 탭에서 설정합니다.</p>
            <NForm label-placement="top" class="two">
              <NFormItem label="채널 ID (검색용 아이디)"><NInput v-model:value="msgForm.sharedChannelId" placeholder="@시그마알림" /></NFormItem>
              <NFormItem :label="msgForm.vendor === 'ALIGO' ? '발신 프로필 키 (알리고 카카오채널 senderkey)' : '발신 프로필 키 (senderKey)'"><SecretField v-model="msgForm.sharedSenderKey" :current="messaging.sharedSenderKey" /></NFormItem>
              <NFormItem label="알림톡 실패 시 문자로 대체 발송" class="full">
                <NSwitch v-model:value="msgForm.smsFallback" />
              </NFormItem>
            </NForm>
          </section>

          <section class="block test">
            <h3>연결 테스트</h3>
            <p class="muted small">공용 채널로 실제 알림톡 1건을 보냅니다. 대행사 콘솔에서 카카오 심사를 통과한 템플릿 코드를 입력하세요 (변수 없는 템플릿 권장).</p>
            <div class="test-grid">
              <NInput v-model:value="testForm.phone" placeholder="받을 휴대폰 번호 010-0000-0000" />
              <NInput v-model:value="testForm.templateCode" placeholder="템플릿 코드 (예: TEST_01)" />
              <NInput v-model:value="testForm.templateContent" placeholder="템플릿 본문 (문자 대체 발송용, 선택)" />
              <NButton secondary :loading="busy === 'test-msg'" @click="runMessagingTest"><PlugZap :size="15" style="margin-right: 4px" />테스트 발송</NButton>
            </div>
            <p class="muted tiny">{{ messaging.lastTestedAt ? `최근 테스트 ${date(messaging.lastTestedAt, 'YYYY.MM.DD HH:mm')} · ${messaging.lastTestMessage}` : '테스트 기록 없음' }}</p>
          </section>

          <div class="actions">
            <NButton type="primary" size="large" :loading="busy === 'save-msg'" @click="saveMessaging"><Save :size="16" style="margin-right: 6px" />메시지 발송 설정 저장</NButton>
          </div>
        </div>
      </NTabPane>

      <!-- 학원별 카카오톡 채널 -->
      <NTabPane name="channels">
        <template #tab><Users :size="15" class="tab-icon" />학원별 카카오톡 채널</template>
        <div class="ch-summary">
          <div><span class="muted">연결됨</span><b>{{ channelSummary.connected }}</b></div>
          <div><span class="muted">심사 중</span><b>{{ channelSummary.pending }}</b></div>
          <div><span class="muted">미등록 (공용 채널·문자)</span><b>{{ channelSummary.none }}</b></div>
        </div>
        <div class="filters">
          <NInput v-model:value="channelQuery" placeholder="학원명·채널 ID" clearable style="max-width: 240px"><template #prefix><Search :size="15" /></template></NInput>
          <NSelect v-model:value="channelStatus" :options="statusOptions" placeholder="상태" clearable style="width: 130px" />
          <span class="muted small count">{{ shownChannels.length }}개 학원</span>
        </div>
        <NDataTable :columns="channelColumns" :data="shownChannels" :pagination="{ pageSize: 10 }" :scroll-x="900" size="small" />
      </NTabPane>

      <!-- 메일 발송 -->
      <NTabPane name="mail">
        <template #tab><Mail :size="15" class="tab-icon" />메일 발송</template>
        <div v-if="mail" :key="mailKey" class="msg-layout">
          <section class="block">
            <div class="between">
              <h3>공용 메일 계정</h3>
              <StatusBadge :tone="STATUS[mail.status].tone" :label="STATUS[mail.status].label" />
            </div>
            <p class="muted small">
              가입 인증번호 메일이 이 계정으로 나갑니다. 학원 계정이 없는 학원의 메일도 이 계정을 씁니다.
              <b>Gmail은 계정의 2단계 인증을 켠 뒤 '앱 비밀번호'(16자)를 발급해 넣어야 합니다.</b> 평소 로그인 비밀번호로는 발송되지 않습니다.
            </p>
            <NForm label-placement="top" class="two">
              <NFormItem label="보내는 메일 주소 (SMTP 로그인 계정)"><NInput v-model:value="mailForm.username" placeholder="no-reply@gmail.com" :input-props="{ spellcheck: false, autocomplete: 'off' }" /></NFormItem>
              <NFormItem label="앱 비밀번호"><SecretField v-model="mailForm.password" :current="mail.password" placeholder="Google 앱 비밀번호 16자" /></NFormItem>
              <NFormItem label="보내는 사람 이름"><NInput v-model:value="mailForm.fromName" placeholder="Sigma 학원관리" /></NFormItem>
              <NFormItem label="SMTP 서버"><NInput v-model:value="mailForm.host" placeholder="smtp.gmail.com" /></NFormItem>
              <NFormItem label="포트 (587=STARTTLS, 465=SSL)"><NInputNumber v-model:value="mailForm.port" :min="1" :max="65535" style="width: 100%" /></NFormItem>
              <NFormItem label="메일 발송 사용"><NSwitch v-model:value="mailForm.enabled" /></NFormItem>
            </NForm>
          </section>

          <section class="block test">
            <h3>연결 테스트</h3>
            <p class="muted small">저장한 계정으로 실제 메일 1건을 보냅니다. 설정을 바꿨다면 먼저 저장하세요.</p>
            <div class="test-grid sms-test">
              <NInput v-model:value="mailTestTo" placeholder="받을 메일 주소" />
              <NButton secondary :loading="busy === 'test-mail'" @click="runMailTest"><PlugZap :size="15" style="margin-right: 4px" />테스트 발송</NButton>
            </div>
            <p class="muted tiny">{{ mail.lastTestedAt ? `최근 테스트 ${date(mail.lastTestedAt, 'YYYY.MM.DD HH:mm')} · ${mail.lastTestMessage}` : '테스트 기록 없음' }}</p>
          </section>

          <section class="block">
            <h3>학원별 메일 계정</h3>
            <p class="muted small">학원 이름으로 메일을 보내려면 학원마다 Gmail 계정과 앱 비밀번호를 등록합니다. 등록하지 않은 학원은 공용 계정으로 나갑니다.</p>
            <div class="ch-summary">
              <div><span class="muted">학원 계정</span><b>{{ tenantMailSummary.own }}</b></div>
              <div><span class="muted">공용 계정</span><b>{{ tenantMailSummary.shared }}</b></div>
              <div><span class="muted">보내지 않음</span><b>{{ tenantMailSummary.none }}</b></div>
            </div>
            <div class="filters">
              <NInput v-model:value="mailQuery" placeholder="학원명·메일 주소" clearable style="max-width: 240px"><template #prefix><Search :size="15" /></template></NInput>
              <span class="muted small count">{{ shownTenantMails.length }}개 학원</span>
            </div>
            <NDataTable :columns="tenantMailColumns" :data="shownTenantMails" :pagination="{ pageSize: 10 }" :scroll-x="900" size="small" />
          </section>

          <div class="actions">
            <NButton type="primary" size="large" :loading="busy === 'save-mail'" @click="saveMail"><Save :size="16" style="margin-right: 6px" />메일 발송 설정 저장</NButton>
          </div>
        </div>
      </NTabPane>
    </NTabs>

    <section v-if="audit.length" class="card rise audit">
      <h3 class="card-title"><History :size="16" /> 최근 변경 이력</h3>
      <div v-for="(a, i) in audit" :key="i" class="list-row">
        <span class="muted tiny when">{{ date(a.at, 'MM.DD HH:mm') }}</span>
        <span>{{ a.text }}</span>
        <span class="muted tiny actor">{{ a.actor }}</span>
      </div>
    </section>

    <NModal :show="!!charging" preset="card" :title="`${charging?.tenantName} · 메시지 포인트`" style="max-width: 420px" @update:show="(v: boolean) => !v && (charging = null)">
      <p class="muted small">현재 잔액 {{ (charging?.pointBalance ?? 0).toLocaleString('ko-KR') }}P · 1건당 차감 포인트는 메시지 포인트 메뉴에서 정합니다 · 음수를 넣으면 차감합니다.</p>
      <div class="charge">
        <NInputNumber v-model:value="chargeForm.amount" :step="1000" :min="-1000000" :max="1000000" style="width: 100%"><template #suffix>P</template></NInputNumber>
        <NInput v-model:value="chargeForm.memo" placeholder="메모 (예: 10월 충전 결제 확인)" />
      </div>
      <template #footer>
        <div class="row" style="justify-content: flex-end">
          <NButton @click="charging = null">취소</NButton>
          <NButton type="primary" :loading="busy === 'charge'" @click="saveCharge">반영</NButton>
        </div>
      </template>
    </NModal>

    <NDrawer :show="!!editing" :width="460" @update:show="(v: boolean) => !v && (editing = null)">
      <NDrawerContent v-if="editing" :title="`${editing.tenantName} · 카카오톡 채널`" closable>
        <NForm :key="chKey" label-placement="top">
          <NFormItem label="카카오톡 채널 ID"><NInput v-model:value="chForm.channelId" placeholder="@학원채널" /></NFormItem>
          <NFormItem label="발신 프로필 키 (senderKey)"><SecretField v-model="chForm.senderKey" :current="editing.senderKey" placeholder="대행사에서 발급받은 키" /></NFormItem>
          <NFormItem label="상태"><NSelect v-model:value="chForm.status" :options="statusOptions" /></NFormItem>
          <NFormItem label="채널이 없을 때 공용 채널로 발송"><NSwitch v-model:value="chForm.useSharedChannel" /></NFormItem>
        </NForm>
        <NAlert type="default" :bordered="false" :show-icon="false">
          학원이 카카오톡 비즈니스 채널을 만든 뒤, 대행사를 통해 발신 프로필을 등록하면 senderKey가 발급됩니다. 알림톡 템플릿은 채널별로 카카오 심사를 받아야 합니다.
        </NAlert>
        <template #footer>
          <NButton @click="editing = null">취소</NButton>
          <NButton type="primary" style="margin-left: 8px" :loading="busy === 'save-ch'" @click="saveChannel">저장</NButton>
        </template>
      </NDrawerContent>
    </NDrawer>

    <NDrawer :show="!!mailEditing" :width="460" @update:show="(v: boolean) => !v && (mailEditing = null)">
      <NDrawerContent v-if="mailEditing" :title="`${mailEditing.tenantName} · 메일 계정`" closable>
        <NForm :key="tmKey" label-placement="top">
          <NFormItem label="이 학원 계정으로 보내기"><NSwitch v-model:value="tmForm.enabled" /></NFormItem>
          <NFormItem label="보내는 메일 주소"><NInput v-model:value="tmForm.username" placeholder="academy@gmail.com" :input-props="{ spellcheck: false, autocomplete: 'off' }" /></NFormItem>
          <NFormItem label="앱 비밀번호"><SecretField v-model="tmForm.password" :current="mailEditing.password" placeholder="Google 앱 비밀번호 16자" /></NFormItem>
          <NFormItem label="보내는 사람 이름"><NInput v-model:value="tmForm.fromName" placeholder="시그마 수학·영어학원" /></NFormItem>
          <NFormItem label="SMTP 서버"><NInput v-model:value="tmForm.host" placeholder="smtp.gmail.com" /></NFormItem>
          <NFormItem label="포트"><NInputNumber v-model:value="tmForm.port" :min="1" :max="65535" style="width: 100%" /></NFormItem>
          <NFormItem label="학원 계정이 없을 때 공용 계정으로 발송"><NSwitch v-model:value="tmForm.useShared" /></NFormItem>
        </NForm>
        <div class="test-grid sms-test" style="margin-bottom: 10px">
          <NInput v-model:value="tmTestTo" placeholder="받을 메일 주소" />
          <NButton secondary :loading="busy === 'test-tm'" @click="runTenantMailTest"><PlugZap :size="15" style="margin-right: 4px" />테스트</NButton>
        </div>
        <NAlert type="default" :bordered="false" :show-icon="false">
          Gmail은 Google 계정 &gt; 보안 &gt; 2단계 인증을 켠 뒤 '앱 비밀번호'를 발급해 넣습니다. 무료 Gmail은 하루 500통 정도로 발송이 제한됩니다.
          {{ mailEditing.lastTestedAt ? `최근 테스트: ${mailEditing.lastTestMessage}` : '' }}
        </NAlert>
        <template #footer>
          <NButton @click="mailEditing = null">취소</NButton>
          <NButton type="primary" style="margin-left: 8px" :loading="busy === 'save-tm'" @click="saveTenantMailSetting">저장</NButton>
        </template>
      </NDrawerContent>
    </NDrawer>
  </div>
</template>

<style scoped>
.notice {
  margin-bottom: 16px;
}
.tabs {
  padding: 8px 20px 20px;
}
.tab-icon {
  margin-right: 6px;
  vertical-align: -2px;
}
.social-master {
  display: flex;
  align-items: center;
  gap: 16px;
  padding: 14px 16px;
  margin-bottom: 16px;
  border-radius: 14px;
  border: 1px solid var(--border);
  background: var(--surface-2);
}
.social-master.off {
  border-color: var(--warning-text, #fab219);
}
.social-master .grow {
  flex: 1;
}
.social-grid.dim {
  opacity: 0.55;
}
.social-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 16px;
  padding-top: 8px;
}
.provider {
  border: 1px solid var(--border);
  border-radius: 16px;
  padding: 18px;
  background: var(--surface-2);
  display: flex;
  flex-direction: column;
}
.provider header {
  display: flex;
  gap: 12px;
  align-items: center;
  margin-bottom: 14px;
}
.p-logo {
  width: 40px;
  height: 40px;
  border-radius: 12px;
  display: grid;
  place-items: center;
  flex: none;
}
.p-logo.kakao {
  background: #fee500;
}
.p-logo.naver {
  background: #03c75a;
}
.p-logo.google {
  background: #fff;
  border: 1px solid #dadce0;
}
.grow {
  flex: 1;
}
.small {
  font-size: 12.5px;
}
.tiny {
  font-size: 11.5px;
}
.guide {
  font-size: 12.5px;
  color: var(--text-2);
  margin: -4px 0 14px;
}
.guide summary {
  cursor: pointer;
  color: var(--brand);
  font-weight: 600;
}
.guide ol {
  margin: 8px 0 0;
  padding-left: 18px;
  line-height: 1.7;
}
.provider footer {
  margin-top: auto;
  display: grid;
  gap: 10px;
  padding-top: 12px;
  border-top: 1px solid var(--border);
}
.provider footer .row {
  justify-content: flex-end;
}
.msg-layout {
  display: grid;
  gap: 16px;
  padding-top: 8px;
}
.block {
  border: 1px solid var(--border);
  border-radius: 16px;
  padding: 18px;
  background: var(--surface-2);
}
.block h3 {
  margin: 0 0 10px;
  font-size: 15px;
}
.two {
  display: grid;
  grid-template-columns: 1fr 1fr;
  column-gap: 16px;
}
.full {
  grid-column: span 2;
}
.test-grid {
  display: grid;
  grid-template-columns: 1fr 1fr 1.6fr auto;
  gap: 8px;
}
.test-grid.sms-test {
  grid-template-columns: 1fr 2fr auto;
  margin-top: 4px;
}
.charge {
  display: grid;
  gap: 10px;
}
.test p {
  margin: 10px 0 0;
}
.actions {
  display: flex;
  justify-content: flex-end;
}
.ch-summary {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 10px;
  margin: 8px 0 14px;
}
.ch-summary div {
  padding: 12px 16px;
  border-radius: 12px;
  background: var(--surface-2);
  display: flex;
  flex-direction: column;
  gap: 2px;
  font-size: 12.5px;
}
.ch-summary b {
  font-size: 20px;
}
.filters {
  display: flex;
  gap: 10px;
  align-items: center;
  margin-bottom: 12px;
  flex-wrap: wrap;
}
.count {
  margin-left: auto;
}
:deep(.mask) {
  font-size: 12.5px;
  color: var(--text-2);
}
:deep(.small) {
  font-size: 12px;
}
.audit {
  margin-top: 18px;
}
.audit h3 {
  display: flex;
  gap: 6px;
  align-items: center;
  margin-bottom: 8px;
}
.when {
  width: 80px;
  flex: none;
}
.actor {
  margin-left: auto;
}
@media (max-width: 1200px) {
  .social-grid {
    grid-template-columns: 1fr;
  }
}
@media (max-width: 760px) {
  .two {
    grid-template-columns: 1fr;
  }
  .full {
    grid-column: auto;
  }
}
</style>
