<script setup lang="ts">
import logo from '@/assets/logo.svg'
import { computed, onMounted, ref } from 'vue'
import { RouterLink, useRouter } from 'vue-router'
import { NButton, NCheckbox, NForm, NFormItem, NInput, NInputGroup, NModal, NResult, NSteps, NStep, useMessage } from 'naive-ui'
import { useAppStore } from '@/stores/app'
import { academy } from '@/api/mock/db'
import { today } from '@/api/mock/db'
import { me, realAuth, sendSignupCode, signup, terms as termsApi, type Terms } from '@/api/auth'

/**
 * 원장 가입 + 학원 개설 + 14일 체험 시작 (FR-CM-001, FR-CM-008).
 * 실제 모드: 이메일 인증번호 → 학원 정보 → 약관(서버의 현재 약관) → 가입 즉시 로그인.
 */
const router = useRouter()
const app = useAppStore()
const message = useMessage()
const REAL = realAuth()
const TEST_CODE = '000000'
const step = ref(1)
const sent = ref(false)
const busy = ref(false)
const verificationId = ref('')
const form = ref({ email: '', phone: '', code: '', loginId: '', password: '', name: '', academyName: '', businessNo: '', address: '' })
const terms = ref({ service: false, privacy: false, marketing: false })
const allTerms = computed({
  get: () => terms.value.service && terms.value.privacy && terms.value.marketing,
  set: (v: boolean) => (terms.value = { service: v, privacy: v, marketing: v }),
})
const serverTerms = ref<Terms[]>([])
const openTerms = ref<Terms | null>(null)
onMounted(async () => {
  if (REAL) serverTerms.value = await termsApi().catch(() => [])
})
const termOf = (type: Terms['type']) => serverTerms.value.find((t) => t.type === type) ?? null

async function sendCode() {
  if (REAL) {
    if (!/^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(form.value.email)) return message.warning('이메일 주소를 확인하세요.')
    busy.value = true
    try {
      verificationId.value = (await sendSignupCode(form.value.email.trim())).verificationId
      sent.value = true
      message.success('인증번호를 메일로 보냈습니다. 5분 안에 입력하세요.')
    } catch (e) {
      message.error((e as Error).message)
    } finally {
      busy.value = false
    }
    return
  }
  if (!/^01\d-?\d{3,4}-?\d{4}$/.test(form.value.phone)) {
    message.warning('휴대폰 번호를 확인하세요.')
    return
  }
  sent.value = true
  message.success('인증번호를 보냈습니다. (테스트: 000000)')
}

async function next() {
  if (step.value === 1 && !(sent.value && /^\d{6}$/.test(form.value.code))) return message.warning('인증번호 6자리를 입력하세요.')
  // 예시 데이터 모드는 테스트용 통과 인증번호만 받는다 (실제 모드는 서버가 확인)
  if (step.value === 1 && !REAL && form.value.code !== TEST_CODE) return message.error('인증번호가 일치하지 않습니다. (테스트: 000000)')
  if (step.value === 2) {
    if (!/^[a-zA-Z0-9._-]{4,30}$/.test(form.value.loginId)) return message.warning('아이디는 영문·숫자 4~30자입니다.')
    if (form.value.password.length < 8 || !/[A-Za-z]/.test(form.value.password) || !/\d/.test(form.value.password)) return message.warning('비밀번호는 영문과 숫자를 포함해 8자 이상입니다.')
    if (!form.value.name || !form.value.academyName) return message.warning('원장 이름과 학원 이름을 입력하세요.')
  }
  if (step.value === 3) {
    if (!(terms.value.service && terms.value.privacy)) return message.warning('필수 약관에 동의해야 합니다.')
    if (REAL) {
      busy.value = true
      try {
        const agreements = serverTerms.value.map((t) => ({
          termsId: t.id,
          agreed: t.type === 'SERVICE' ? terms.value.service : t.type === 'PRIVACY' ? terms.value.privacy : t.type === 'MARKETING' ? terms.value.marketing : false,
        }))
        const f = form.value
        await signup({
          verificationId: verificationId.value,
          verificationCode: f.code,
          loginId: f.loginId.trim(),
          password: f.password,
          name: f.name.trim(),
          email: f.email.trim(),
          phone: f.phone.trim(),
          academy: { name: f.academyName.trim(), businessNo: f.businessNo.trim(), academyRegNo: '', address: f.address.trim() },
          agreements,
        })
        app.applyMe(await me())
      } catch (e) {
        const msg = (e as Error).message
        message.error(msg)
        if (msg.includes('인증')) step.value = 1
        else if (msg.includes('아이디') || msg.includes('비밀번호')) step.value = 2
        return
      } finally {
        busy.value = false
      }
    }
  }
  step.value++
}

function start() {
  if (!REAL) {
    academy.name = form.value.academyName || academy.name
    app.login(form.value.name || academy.owner, '원장', 'academy')
  }
  router.push('/dashboard')
}
</script>

<template>
  <div class="signup">
    <div class="app-aurora" aria-hidden="true" />
    <div class="box card rise">
      <RouterLink to="/login" class="logo"><img :src="logo" alt="" width="32" height="32" /> Sigma</RouterLink>
      <h1>학원 개설하고 <span class="grad-text">14일 무료 체험</span></h1>
      <p class="muted">카드 등록 없이 바로 시작할 수 있어요.</p>
      <NSteps :current="step" size="small" class="steps">
        <NStep title="본인 인증" />
        <NStep title="학원 정보" />
        <NStep title="약관 동의" />
        <NStep title="완료" />
      </NSteps>

      <NForm v-if="step === 1" label-placement="top">
        <NFormItem v-if="REAL" label="이메일 (원장 계정·로그인 알림용)">
          <NInputGroup>
            <NInput v-model:value="form.email" placeholder="owner@academy.co.kr" :input-props="{ type: 'email', autocomplete: 'email' }" />
            <NButton type="primary" ghost :loading="busy && !sent" @click="sendCode">{{ sent ? '재전송' : '인증번호 받기' }}</NButton>
          </NInputGroup>
        </NFormItem>
        <NFormItem v-else label="휴대폰 번호">
          <NInputGroup>
            <NInput v-model:value="form.phone" placeholder="010-0000-0000" />
            <NButton type="primary" ghost @click="sendCode">{{ sent ? '재전송' : '인증번호 받기' }}</NButton>
          </NInputGroup>
        </NFormItem>
        <NFormItem v-if="sent" label="인증번호 (5분 이내)">
          <NInput v-model:value="form.code" placeholder="6자리" maxlength="6" />
        </NFormItem>
      </NForm>

      <NForm v-else-if="step === 2" label-placement="top" class="two-col">
        <NFormItem label="아이디" required><NInput v-model:value="form.loginId" placeholder="4~30자" /></NFormItem>
        <NFormItem label="비밀번호" required><NInput v-model:value="form.password" type="password" show-password-on="click" placeholder="8자 이상" /></NFormItem>
        <NFormItem label="원장 이름" required><NInput v-model:value="form.name" /></NFormItem>
        <NFormItem label="학원 이름" required><NInput v-model:value="form.academyName" placeholder="예: 시그마 수학학원" /></NFormItem>
        <NFormItem label="사업자등록번호"><NInput v-model:value="form.businessNo" placeholder="000-00-00000" /></NFormItem>
        <NFormItem label="학원 주소"><NInput v-model:value="form.address" /></NFormItem>
        <NFormItem v-if="REAL" label="휴대폰 번호 (선택)"><NInput v-model:value="form.phone" placeholder="010-0000-0000" /></NFormItem>
      </NForm>

      <div v-else-if="step === 3" class="terms">
        <NCheckbox v-model:checked="allTerms" class="all"><b>전체 동의</b></NCheckbox>
        <div class="term"><NCheckbox v-model:checked="terms.service">[필수] 서비스 이용약관</NCheckbox><a v-if="termOf('SERVICE')" @click="openTerms = termOf('SERVICE')">보기</a></div>
        <div class="term"><NCheckbox v-model:checked="terms.privacy">[필수] 개인정보 수집·이용 동의</NCheckbox><a v-if="termOf('PRIVACY')" @click="openTerms = termOf('PRIVACY')">보기</a></div>
        <div class="term"><NCheckbox v-model:checked="terms.marketing">[선택] 혜택·이벤트 정보 수신</NCheckbox><a v-if="termOf('MARKETING')" @click="openTerms = termOf('MARKETING')">보기</a></div>
        <NModal :show="!!openTerms" preset="card" :title="`약관 (버전 ${openTerms?.version})`" style="max-width: 560px" @update:show="(v: boolean) => !v && (openTerms = null)">
          <p style="white-space: pre-wrap; line-height: 1.7">{{ openTerms?.content }}</p>
        </NModal>
      </div>

      <NResult v-else status="success" title="학원이 개설되었어요!" :description="`${form.academyName || academy.name} · 체험 종료일 ${today.add(14, 'day').format('YYYY년 M월 D일')}`">
        <template #footer>
          <NButton type="primary" size="large" @click="start">대시보드로 시작하기</NButton>
        </template>
      </NResult>

      <div v-if="step < 4" class="actions">
        <NButton v-if="step > 1" @click="step--">이전</NButton>
        <NButton type="primary" :loading="busy && step === 3" @click="next">{{ step === 3 ? '학원 개설' : '다음' }}</NButton>
      </div>
    </div>
  </div>
</template>

<style scoped>
.signup {
  min-height: 100vh;
  display: grid;
  place-items: center;
  padding: 24px 16px;
}
.box {
  width: 100%;
  max-width: 620px;
  padding: 36px;
  z-index: 1;
}
.logo {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-weight: 800;
  font-size: 18px;
}
h1 {
  font-size: 26px;
  margin: 22px 0 6px;
  letter-spacing: -0.02em;
}
.steps {
  margin: 26px 0 28px;
}
.two-col {
  display: grid;
  grid-template-columns: 1fr 1fr;
  column-gap: 16px;
}
.terms {
  display: grid;
  gap: 12px;
}
.term {
  display: flex;
  justify-content: space-between;
  align-items: center;
}
.term a {
  font-size: 12.5px;
  color: var(--brand);
  cursor: pointer;
}
.all {
  padding-bottom: 12px;
  border-bottom: 1px solid var(--border);
}
.actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  margin-top: 20px;
}
@media (max-width: 600px) {
  .two-col {
    grid-template-columns: 1fr;
  }
  .box {
    padding: 24px;
  }
}
</style>
