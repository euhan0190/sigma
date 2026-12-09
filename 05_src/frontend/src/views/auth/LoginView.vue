<script setup lang="ts">
import logo from '@/assets/logo.svg'
import { computed, onMounted, ref, type Component } from 'vue'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import { NButton, NCheckbox, NForm, NFormItem, NInput, useMessage } from 'naive-ui'
import { CalendarCheck, ChartColumn, ChevronRight, Crown, KeyRound, Lock, Receipt, School, ShieldCheck, Smartphone, Sparkles } from '@lucide/vue'
import { useAppStore, type Area } from '@/stores/app'
import { academy } from '@/api/mock/db'
import SocialLoginButtons from '@/components/SocialLoginButtons.vue'
import MfaEnroll from '@/components/MfaEnroll.vue'
import { completeSocialLogin, linkSocialLogin, login, me, realAuth, selectSession, SOCIAL_LABEL, socialLoginProviders, startSocialLogin, verifyMfa, type LoginResult, type SocialProfile, type SocialProvider } from '@/api/auth'

const app = useAppStore()
const router = useRouter()
const route = useRoute()
const message = useMessage()

const step = ref<'login' | 'mfa' | 'mfaSetup' | 'tenant' | 'socialLink'>('login')
const loading = ref(false)
const entering = ref<string | null>(null)
// 운영 빌드에서는 입력값을 미리 채우지 않는다
const DEMO = !realAuth() || import.meta.env.DEV
const form = ref({ loginId: DEMO ? 'owner' : '', password: DEMO ? 'owner123!' : '', remember: true })

// 운영 콘솔 > 연동 설정에서 켠 제공자만 버튼을 보인다 (확인 전에는 숨겨 깜빡임을 막는다)
const socialProviders = ref<SocialProvider[]>([])
onMounted(async () => {
  socialProviders.value = await socialLoginProviders()
})

interface Option {
  key: string
  tenantId?: string
  name: string
  role: string
  status: string
  area: Area
  icon: Component
}
const ROLE_LABEL: Record<string, string> = { OWNER: '원장', MANAGER: '실장', STAFF: '행정', TEACHER: '강사', GUARDIAN: '학부모', STUDENT: '학생', KIOSK: '키오스크' }
const STATUS_LABEL: Record<string, string> = { TRIAL: '체험 중', ACTIVE: '이용 중', PAST_DUE: '결제 확인 필요', SUSPENDED: '정지(조회만 가능)' }

// 예시 모드의 선택지
const demoOptions: Option[] = [
  { key: academy.id, name: academy.name, role: '원장', status: '이용 중', area: 'academy', icon: School },
  { key: 'portal', name: `${academy.name} 학부모 포털`, role: '학부모', status: '모바일', area: 'portal', icon: Smartphone },
  { key: 'platform', name: 'Sigma 플랫폼 운영 콘솔', role: '운영관리자', status: 'MFA', area: 'platform', icon: Crown },
]
const loginResult = ref<LoginResult | null>(null)
const tenants = computed<Option[]>(() => {
  if (!realAuth()) return demoOptions
  const r = loginResult.value
  if (!r) return []
  const list: Option[] = r.tenants.map((t) => ({ key: t.tenantId, tenantId: t.tenantId, name: t.name, role: ROLE_LABEL[t.roleCode] ?? t.roleCode, status: STATUS_LABEL[t.tenantStatus] ?? t.tenantStatus, area: t.roleCode === 'GUARDIAN' || t.roleCode === 'STUDENT' ? 'portal' : 'academy', icon: t.roleCode === 'GUARDIAN' ? Smartphone : School }))
  if (r.isPlatformOperator) list.push({ key: 'platform', name: 'Sigma 플랫폼 운영 콘솔', role: '최고 관리자', status: '운영', area: 'platform', icon: Crown })
  return list
})

if (route.query.expired) message.warning('로그인이 만료되었습니다. 다시 로그인하세요.')

async function submit() {
  if (!form.value.loginId || !form.value.password) {
    message.warning('아이디와 비밀번호를 입력하세요.')
    return
  }
  loading.value = true
  try {
    if (realAuth()) {
      loginResult.value = await login(form.value.loginId.trim(), form.value.password)
      if (loginResult.value.mfaRequired) {
        otp.value = ''
        step.value = 'mfa'
        return
      }
      await afterLogin()
      return
    } else {
      await new Promise((r) => setTimeout(r, 500))
    }
    step.value = 'tenant'
  } catch (e) {
    message.error(e instanceof Error ? e.message : '로그인하지 못했습니다.')
  } finally {
    loading.value = false
  }
}

/** 로그인(및 OTP 확인)을 마친 뒤: 소속이 하나면 바로 들어가고, 여럿이면 고르게 한다 */
async function afterLogin() {
  if (!tenants.value.length) {
    message.warning('소속된 학원이 없습니다. 학원에서 초대를 받거나 새로 개설하세요.')
    step.value = 'login'
    return
  }
  if (tenants.value.length === 1) {
    await enter(tenants.value[0]!)
    return
  }
  step.value = 'tenant'
}

// 2단계 인증 (FR-CM-004)
const otp = ref('')
async function submitOtp() {
  const code = otp.value.replace(/\s/g, '')
  if (!/^\d{6}$/.test(code)) return message.warning('인증 앱에 나온 6자리 숫자를 입력하세요.')
  loading.value = true
  try {
    const token = await verifyMfa(loginResult.value!.loginToken, code)
    loginResult.value = { ...loginResult.value!, loginToken: token, mfaRequired: false }
    await afterLogin()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '인증하지 못했습니다.')
    otp.value = ''
  } finally {
    loading.value = false
  }
}
/** 운영자 첫 로그인: 필수 OTP 등록을 마치면 운영 콘솔로 들어간다 */
async function mfaEnrolled() {
  loginResult.value = { ...loginResult.value!, mfaSetupRequired: false }
  const platform = tenants.value.find((t) => t.area === 'platform')
  if (platform) await enter(platform)
}

// 간편 로그인 (FR-CM-003)
const socialLoading = ref<SocialProvider | null>(null)
const socialProfile = ref<SocialProfile | null>(null)
async function social(provider: SocialProvider) {
  if (realAuth()) {
    // 제공자 동의 화면으로 이동했다가 /login?social=..로 돌아온다
    socialLoading.value = provider
    void startSocialLogin(provider)
    return
  }
  socialLoading.value = provider
  try {
    socialProfile.value = await startSocialLogin(provider)
    message.success(`${SOCIAL_LABEL[provider]} 계정으로 인증했습니다.`)
    step.value = 'tenant'
  } catch {
    message.error(`${SOCIAL_LABEL[provider]} 로그인에 실패했습니다. 잠시 후 다시 시도하세요.`)
  } finally {
    socialLoading.value = null
  }
}
function backToLogin() {
  step.value = 'login'
  socialProfile.value = null
  loginResult.value = null
}

/** 로그인(비밀번호·간편 로그인) 응답을 받은 뒤 공통 처리 */
async function afterLoginResult(result: LoginResult) {
  loginResult.value = result
  if (result.mfaRequired) {
    otp.value = ''
    step.value = 'mfa'
    return
  }
  await afterLogin()
}

// 제공자에서 돌아온 경우 (/login?social=naver[&error=...])
onMounted(async () => {
  const provider = typeof route.query.social === 'string' ? (route.query.social as SocialProvider) : null
  if (!provider || !realAuth()) return
  const error = typeof route.query.error === 'string' ? route.query.error : null
  void router.replace({ path: '/login' })
  if (error) {
    message.error(error)
    return
  }
  loading.value = true
  try {
    const r = await completeSocialLogin()
    socialProfile.value = { provider, name: r.name, email: r.email }
    if (r.linkRequired || !r.login) {
      linkForm.value = { loginId: '', password: '' }
      step.value = 'socialLink'
      return
    }
    await afterLoginResult(r.login)
  } catch (e) {
    message.error(e instanceof Error ? e.message : `${SOCIAL_LABEL[provider]} 로그인에 실패했습니다.`)
    backToLogin()
  } finally {
    loading.value = false
  }
})

// 처음 쓰는 간편 로그인 계정: 기존 아이디·비밀번호로 한 번 확인해 연결한다
const linkForm = ref({ loginId: '', password: '' })
async function submitLink() {
  if (!linkForm.value.loginId || !linkForm.value.password) return message.warning('아이디와 비밀번호를 입력하세요.')
  loading.value = true
  try {
    const result = await linkSocialLogin(linkForm.value.loginId.trim(), linkForm.value.password)
    message.success(`${SOCIAL_LABEL[socialProfile.value!.provider]} 계정을 연결했습니다. 다음부터 바로 로그인됩니다.`)
    await afterLoginResult(result)
  } catch (e) {
    message.error(e instanceof Error ? e.message : '연결하지 못했습니다.')
  } finally {
    loading.value = false
  }
}

async function enter(option: Option) {
  const redirect = typeof route.query.redirect === 'string' ? route.query.redirect : null
  // 실제 운영 모드의 관리자 시작 화면은 실제로 동작하는 '연동 설정'
  const home = { academy: '/dashboard', portal: '/portal', platform: realAuth() ? '/platform/integrations' : '/platform' }[option.area]
  if (realAuth() && option.area === 'platform' && loginResult.value?.mfaSetupRequired) {
    step.value = 'mfaSetup'
    return
  }
  if (realAuth()) {
    entering.value = option.key
    try {
      await selectSession(loginResult.value!.loginToken, option.area === 'platform' ? { platform: true } : { tenantId: option.tenantId })
      app.applyMe(await me())
    } catch (e) {
      message.error(e instanceof Error ? e.message : '들어가지 못했습니다.')
      return
    } finally {
      entering.value = null
    }
  } else {
    app.login(option.area === 'platform' ? '운영관리자' : academy.owner, option.role, option.area)
  }
  // 학원 백오피스로 들어가면 UI 관리의 '시작 화면'을 한 번 적용한다 (AcademyLayout)
  if (option.area === 'academy' && !redirect) {
    try {
      sessionStorage.setItem('sigma.afterLogin', '1')
    } catch {
      /* 무시 */
    }
  }
  router.push(redirect && option.area === 'academy' && !redirect.startsWith('/platform') ? redirect : home)
}

const features = [
  { icon: CalendarCheck, title: '출결·등하원', desc: '터치 한 번으로 출결 체크, 보호자 알림 자동 발송' },
  { icon: Receipt, title: '수납 자동화', desc: '월 일괄 청구와 결제 링크, 미납 자동 독촉' },
  { icon: ChartColumn, title: '운영 대시보드', desc: '재원생·매출·출석률을 한눈에' },
  { icon: ShieldCheck, title: '안전한 데이터', desc: '학원별 데이터 격리, 개인정보 암호화' },
]
</script>

<template>
  <div class="login">
    <section class="brand-panel">
      <div class="orb a" />
      <div class="orb b" />
      <div class="orb c" />
      <div class="brand-inner">
        <div class="logo"><img :src="logo" alt="" width="44" height="44" /> <span>Sigma</span></div>
        <h1>
          학원 운영의 모든 것을<br /><span>하나의 화면에서</span>
        </h1>
        <p>학생·수업·출결·수납·소통까지. 원장님은 교육에만 집중하세요.</p>
        <ul>
          <li v-for="(f, i) in features" :key="f.title" class="rise" :style="{ animationDelay: `${0.1 + i * 0.08}s` }">
            <span class="f-icon"><component :is="f.icon" :size="18" /></span>
            <div>
              <strong>{{ f.title }}</strong>
              <small>{{ f.desc }}</small>
            </div>
          </li>
        </ul>
        <div class="trust"><Sparkles :size="14" /> 14일 무료 체험 · 카드 등록 없이 바로 시작</div>
      </div>
    </section>

    <section class="form-panel">
      <div class="form-box rise">
        <template v-if="step === 'login'">
          <h2>로그인</h2>
          <p class="muted">학원 계정으로 로그인하세요.</p>
          <NForm :show-label="true" label-placement="top" @submit.prevent="submit">
            <NFormItem label="아이디">
              <NInput v-model:value="form.loginId" size="large" placeholder="아이디" :input-props="{ autocomplete: 'username' }" />
            </NFormItem>
            <NFormItem label="비밀번호">
              <NInput v-model:value="form.password" size="large" type="password" show-password-on="click" placeholder="비밀번호" :input-props="{ autocomplete: 'current-password' }" @keyup.enter="submit">
                <template #prefix><Lock :size="16" /></template>
              </NInput>
            </NFormItem>
            <div class="between opts">
              <NCheckbox v-model:checked="form.remember">로그인 상태 유지</NCheckbox>
              <a class="muted small">비밀번호 찾기</a>
            </div>
            <NButton type="primary" size="large" block :loading="loading" attr-type="submit" class="submit">로그인</NButton>
          </NForm>
          <template v-if="socialProviders.length">
            <div class="divider"><span>간편 로그인</span></div>
            <SocialLoginButtons :providers="socialProviders" :loading="socialLoading" @select="social" />
          </template>
          <p class="signup muted">아직 계정이 없으신가요? <RouterLink to="/signup">14일 무료 체험 시작</RouterLink></p>
          <p class="signup muted">학부모이신가요? <RouterLink to="/portal/join">학부모 가입</RouterLink> (학원에서 받은 초대 코드 필요)</p>
          <p v-if="DEMO" class="demo-hint"><KeyRound :size="13" /> {{ realAuth() ? '로컬: 원장 owner / owner123! · 관리자 admin / admin123!' : '데모: 입력값 그대로 로그인하면 됩니다.' }}</p>
        </template>

        <template v-else-if="step === 'mfa'">
          <h2>2단계 인증</h2>
          <p class="muted">휴대폰 인증 앱(Google·Microsoft Authenticator)에 나온 6자리 코드를 입력하세요.</p>
          <NForm @submit.prevent="submitOtp">
            <NFormItem label="인증 코드">
              <NInput v-model:value="otp" size="large" :maxlength="7" placeholder="123456" autofocus :input-props="{ inputmode: 'numeric', autocomplete: 'one-time-code' }" @keyup.enter="submitOtp">
                <template #prefix><ShieldCheck :size="16" /></template>
              </NInput>
            </NFormItem>
            <NButton type="primary" size="large" block :loading="loading" attr-type="submit" class="submit">확인</NButton>
          </NForm>
          <p class="muted small otp-help">휴대폰을 바꾸거나 잃어버렸다면 Sigma 고객센터에 본인 확인 후 해제를 요청하세요.</p>
          <NButton text class="back" @click="backToLogin">← 다른 계정으로 로그인</NButton>
        </template>

        <template v-else-if="step === 'socialLink'">
          <h2>{{ SOCIAL_LABEL[socialProfile!.provider] }} 계정 연결</h2>
          <p class="muted">
            {{ SOCIAL_LABEL[socialProfile!.provider] }} 계정<template v-if="socialProfile!.email || socialProfile!.name"> ({{ socialProfile!.email ?? socialProfile!.name }})</template>을 처음 사용합니다. Sigma 아이디로 한 번 로그인하면 연결되고, 다음부터는 {{ SOCIAL_LABEL[socialProfile!.provider] }}로 바로 로그인합니다.
          </p>
          <NForm label-placement="top" @submit.prevent="submitLink">
            <NFormItem label="Sigma 아이디">
              <NInput v-model:value="linkForm.loginId" size="large" placeholder="아이디" :input-props="{ autocomplete: 'username' }" />
            </NFormItem>
            <NFormItem label="비밀번호">
              <NInput v-model:value="linkForm.password" size="large" type="password" show-password-on="click" placeholder="비밀번호" :input-props="{ autocomplete: 'current-password' }" @keyup.enter="submitLink">
                <template #prefix><Lock :size="16" /></template>
              </NInput>
            </NFormItem>
            <NButton type="primary" size="large" block :loading="loading" attr-type="submit" class="submit">연결하고 로그인</NButton>
          </NForm>
          <p class="muted small otp-help">아직 Sigma 아이디가 없으면 학원에 계정을 요청하거나, 학부모는 초대 코드로 <RouterLink to="/portal/join">학부모 가입</RouterLink>을 먼저 하세요.</p>
          <NButton text class="back" @click="backToLogin">← 아이디로 로그인</NButton>
        </template>

        <template v-else-if="step === 'mfaSetup'">
          <h2>2단계 인증 등록</h2>
          <p class="muted">운영 콘솔은 보안을 위해 2단계 인증(OTP)이 필수입니다. 한 번만 등록하면 됩니다.</p>
          <MfaEnroll :token="loginResult!.loginToken" @done="mfaEnrolled" />
          <NButton text class="back" @click="backToLogin">← 다른 계정으로 로그인</NButton>
        </template>

        <template v-else>
          <h2>어디로 들어갈까요?</h2>
          <p class="muted">
            <template v-if="socialProfile">{{ SOCIAL_LABEL[socialProfile.provider] }} 계정{{ socialProfile.email ? ` ${socialProfile.email}` : '' }}에 연결된 학원·화면입니다.</template>
            <template v-else>{{ form.loginId }} 계정이 소속된 학원·화면입니다.</template>
          </p>
          <div class="tenants">
            <button v-for="t in tenants" :key="t.key" class="tenant" :disabled="!!entering" @click="enter(t)">
              <span class="t-icon"><component :is="t.icon" :size="20" /></span>
              <span class="t-body">
                <strong>{{ t.name }}</strong>
                <small>{{ t.role }} · {{ t.status }}</small>
              </span>
              <ChevronRight :size="18" class="muted" />
            </button>
          </div>
          <NButton text class="back" @click="backToLogin">← 다른 계정으로 로그인</NButton>
        </template>
      </div>
    </section>
  </div>
</template>

<style scoped>
.login {
  min-height: 100vh;
  display: grid;
  grid-template-columns: 1.1fr 1fr;
  background: var(--page);
}
.brand-panel {
  position: relative;
  overflow: hidden;
  color: #fff;
  background: linear-gradient(140deg, #1d1660 0%, #3532b5 45%, #1767c9 75%, #0b8fb0 100%);
  display: flex;
  align-items: center;
  padding: 56px;
}
.orb {
  position: absolute;
  border-radius: 50%;
  filter: blur(60px);
  opacity: 0.55;
  animation: float 16s ease-in-out infinite alternate;
}
.orb.a {
  width: 380px;
  height: 380px;
  background: #a855f7;
  top: -120px;
  right: -60px;
}
.orb.b {
  width: 320px;
  height: 320px;
  background: #22d3ee;
  bottom: -140px;
  left: -60px;
  animation-delay: -5s;
}
.orb.c {
  width: 220px;
  height: 220px;
  background: #f472b6;
  top: 40%;
  left: 45%;
  opacity: 0.3;
  animation-delay: -9s;
}
@keyframes float {
  to {
    transform: translate(-40px, 30px) scale(1.2);
  }
}
.brand-inner {
  position: relative;
  max-width: 520px;
}
.logo {
  display: flex;
  align-items: center;
  gap: 12px;
  font-size: 24px;
  font-weight: 800;
}
.logo img {
  filter: drop-shadow(0 8px 20px rgba(0, 0, 0, 0.35));
}
h1 {
  font-size: 40px;
  line-height: 1.25;
  letter-spacing: -0.03em;
  margin: 40px 0 14px;
}
h1 span {
  background: linear-gradient(90deg, #fff, #a5f3fc);
  -webkit-background-clip: text;
  background-clip: text;
  color: transparent;
}
.brand-inner > p {
  opacity: 0.85;
  font-size: 16px;
  margin: 0 0 32px;
}
ul {
  list-style: none;
  padding: 0;
  margin: 0;
  display: grid;
  gap: 12px;
}
li {
  display: flex;
  gap: 14px;
  align-items: center;
  padding: 14px 16px;
  border-radius: 16px;
  background: rgba(255, 255, 255, 0.1);
  border: 1px solid rgba(255, 255, 255, 0.14);
  backdrop-filter: blur(8px);
}
.f-icon {
  width: 38px;
  height: 38px;
  border-radius: 11px;
  display: grid;
  place-items: center;
  background: rgba(255, 255, 255, 0.18);
}
li strong {
  display: block;
  font-size: 14.5px;
}
li small {
  opacity: 0.8;
  font-size: 12.5px;
}
.trust {
  margin-top: 28px;
  display: inline-flex;
  gap: 6px;
  align-items: center;
  font-size: 12.5px;
  opacity: 0.85;
}
.form-panel {
  display: grid;
  place-items: center;
  padding: 40px 24px;
}
.form-box {
  width: 100%;
  max-width: 400px;
}
h2 {
  font-size: 26px;
  margin: 0 0 6px;
  letter-spacing: -0.02em;
}
.form-box > p {
  margin: 0 0 24px;
}
.opts {
  margin: -6px 0 18px;
}
.small {
  font-size: 13px;
  cursor: pointer;
}
.submit {
  height: 48px;
  font-weight: 700;
  background-image: var(--brand-grad);
  border: none;
}
.divider {
  display: flex;
  align-items: center;
  gap: 12px;
  color: var(--text-3);
  font-size: 12px;
  margin: 20px 0;
}
.divider::before,
.divider::after {
  content: '';
  flex: 1;
  height: 1px;
  background: var(--border);
}
.form-box > p.signup {
  text-align: center;
  margin: 26px 0 10px;
  font-size: 13.5px;
}
.signup a {
  color: var(--brand);
  font-weight: 700;
}
.demo-hint {
  text-align: center;
  font-size: 12px;
  color: var(--text-3);
  display: flex;
  justify-content: center;
  gap: 4px;
  align-items: center;
}
.tenants {
  display: grid;
  gap: 10px;
}
.tenant {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 16px;
  border-radius: 16px;
  border: 1px solid var(--border-strong);
  background: var(--surface);
  color: inherit;
  font: inherit;
  text-align: left;
  cursor: pointer;
  transition:
    transform 0.2s,
    box-shadow 0.2s,
    border-color 0.2s;
}
.tenant:hover {
  transform: translateY(-2px);
  border-color: var(--brand);
  box-shadow: var(--glow);
}
.t-icon {
  width: 44px;
  height: 44px;
  border-radius: 13px;
  display: grid;
  place-items: center;
  background: var(--brand-grad);
  color: #fff;
}
.t-body {
  flex: 1;
  display: flex;
  flex-direction: column;
}
.t-body small {
  color: var(--text-3);
  margin-top: 2px;
}
.back {
  margin-top: 18px;
}
.otp-help {
  margin-top: 16px;
  font-size: 12.5px;
}
@media (max-width: 960px) {
  .login {
    grid-template-columns: 1fr;
  }
  .brand-panel {
    display: none;
  }
}
</style>
