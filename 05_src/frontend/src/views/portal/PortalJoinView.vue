<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import { NButton, NCheckbox, NForm, NFormItem, NInput, NResult, NSpin, type FormInst, type FormRules } from 'naive-ui'
import { Smartphone } from '@lucide/vue'
import { acceptPortalInvitation, getPortalInvitation, type PortalInvitation } from '@/api/portal'
import { dayjs } from '@/utils/format'

/**
 * 학부모 포털 가입 (FR-CM-006). 학원이 보낸 초대 문자의 링크로 연다.
 * 휴대폰 뒤 4자리로 본인을 확인하고 새 아이디를 만든다. 다른 학원 포털 등으로 이미 계정이 있으면 그 아이디·비밀번호로 연결한다.
 */
const route = useRoute()
const router = useRouter()
/** 링크의 토큰 또는 보호자가 입력한 초대 코드 */
const token = ref(String(route.query.token ?? ''))
const codeInput = ref('')
const loading = ref(true)
const error = ref<string | null>(null)
const invitation = ref<PortalInvitation | null>(null)
const done = ref<{ loginId: string; existingAccount: boolean } | null>(null)
const saving = ref(false)
const formRef = ref<FormInst | null>(null)
const form = ref({ phoneLast4: '', loginId: '', password: '', confirm: '', existing: false })

async function lookup() {
  loading.value = true
  error.value = null
  try {
    invitation.value = await getPortalInvitation(token.value)
  } catch (e) {
    invitation.value = null
    error.value = e instanceof Error ? e.message : '초대 정보를 불러오지 못했습니다.'
  } finally {
    loading.value = false
  }
}
onMounted(() => (token.value ? lookup() : (loading.value = false)))

// 링크 없이 '학부모 가입'으로 들어오면 학원에서 받은 초대 코드(8자)를 입력한다
const codeValid = computed(() => codeInput.value.toUpperCase().replace(/[^A-Z0-9]/g, '').length === 8)
async function submitCode() {
  if (!codeValid.value) return
  token.value = codeInput.value.toUpperCase().replace(/[^A-Z0-9]/g, '')
  await lookup()
}

const rules = computed<FormRules>(() => ({
  phoneLast4: { required: true, pattern: /^\d{4}$/, message: '휴대폰 뒤 4자리 숫자를 입력하세요', trigger: 'blur' },
  loginId: { required: true, pattern: /^[A-Za-z0-9._-]{4,30}$/, message: '아이디는 영문·숫자 4~30자입니다', trigger: 'blur' },
  password: { required: true, min: form.value.existing ? 1 : 8, max: 64, message: form.value.existing ? '비밀번호를 입력하세요' : '비밀번호는 8~64자입니다', trigger: 'blur' },
  confirm: form.value.existing
    ? []
    : { required: true, validator: (_r, v: string) => v === form.value.password, message: '비밀번호가 서로 다릅니다', trigger: 'blur' },
}))

async function submit() {
  try {
    await formRef.value?.validate()
  } catch {
    return
  }
  saving.value = true
  error.value = null
  try {
    const f = form.value
    done.value = await acceptPortalInvitation(token.value, { phoneLast4: f.phoneLast4, loginId: f.loginId.trim(), password: f.password })
  } catch (e) {
    error.value = e instanceof Error ? e.message : '가입하지 못했습니다.'
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <div class="join-bg">
    <div class="card join">
      <div class="brand"><Smartphone :size="20" /> 학부모 포털</div>
      <NSpin :show="loading">
        <NResult v-if="done" status="success" title="가입이 끝났어요" :description="`${done.existingAccount ? '기존 계정에 연결했습니다' : '새 계정을 만들었습니다'}. 아이디 ${done.loginId}로 로그인하세요.`">
          <template #footer>
            <NButton type="primary" round block @click="router.push({ path: '/login', query: { redirect: '/portal' } })">로그인하러 가기</NButton>
          </template>
        </NResult>

        <template v-else-if="!invitation && !token">
          <h1>학부모 가입</h1>
          <p class="muted">학원에서 받은 <b>초대 코드</b>(8자리, 예: K7QM-3XPA)를 입력하세요. 문자로 받은 초대 링크를 열어도 됩니다.</p>
          <NInput v-model:value="codeInput" size="large" placeholder="XXXX-XXXX" :maxlength="9" class="code" @keyup.enter="submitCode" />
          <NButton type="primary" round block size="large" :disabled="!codeValid" :loading="loading" @click="submitCode">다음</NButton>
          <p class="muted small help">초대 코드가 없으면 학원에 학부모 포털 초대를 요청하세요. 이미 가입했다면 <RouterLink to="/login">로그인</RouterLink>하세요.</p>
        </template>

        <template v-else-if="!invitation && error">
          <NResult status="warning" title="초대 코드·링크를 쓸 수 없어요" :description="error" />
          <NButton block round class="retry" @click="(token = ''), (error = null), (codeInput = '')">초대 코드 다시 입력</NButton>
        </template>

        <template v-else-if="invitation">
          <h1>{{ invitation.academyName }}</h1>
          <p class="muted">
            <b>{{ invitation.guardianName }}</b> 보호자님<template v-if="invitation.children.length">, {{ invitation.children.join(', ') }} 학생</template>의 시간표·출결·수강료·공지를 휴대폰으로 확인할 수 있어요.
          </p>
          <p class="muted small">초대 유효기간: {{ dayjs(invitation.expiresAt).format('M월 D일 HH:mm') }}까지</p>

          <NForm ref="formRef" :model="form" :rules="rules" label-placement="top" class="form">
            <NFormItem :label="`본인 확인 · 휴대폰 뒤 4자리${invitation.phoneMasked ? ` (${invitation.phoneMasked})` : ''}`" path="phoneLast4">
              <NInput v-model:value="form.phoneLast4" :maxlength="4" inputmode="numeric" placeholder="1234" />
            </NFormItem>
            <NCheckbox v-model:checked="form.existing" class="existing">이미 Sigma 계정이 있어요 (기존 아이디로 연결)</NCheckbox>
            <NFormItem label="아이디" path="loginId">
              <NInput v-model:value="form.loginId" :placeholder="form.existing ? '기존 아이디' : '영문·숫자 4~30자'" autocomplete="username" />
            </NFormItem>
            <NFormItem label="비밀번호" path="password">
              <NInput v-model:value="form.password" type="password" show-password-on="click" :placeholder="form.existing ? '기존 비밀번호' : '8자 이상'" :autocomplete="form.existing ? 'current-password' : 'new-password'" />
            </NFormItem>
            <NFormItem v-if="!form.existing" label="비밀번호 확인" path="confirm">
              <NInput v-model:value="form.confirm" type="password" show-password-on="click" autocomplete="new-password" />
            </NFormItem>
          </NForm>
          <p v-if="error" class="error">{{ error }}</p>
          <NButton type="primary" round block size="large" :loading="saving" @click="submit">{{ form.existing ? '계정 연결' : '가입하기' }}</NButton>
        </template>
      </NSpin>
    </div>
  </div>
</template>

<style scoped>
.join-bg {
  min-height: 100vh;
  display: grid;
  place-items: center;
  padding: 24px 16px;
  background: var(--page);
}
.join {
  width: 100%;
  max-width: 420px;
  padding: 28px 24px;
}
.brand {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-weight: 700;
  color: var(--brand);
  margin-bottom: 12px;
}
h1 {
  margin: 0 0 6px;
  font-size: 22px;
}
.small {
  font-size: 12.5px;
}
.form {
  margin-top: 18px;
}
.code {
  margin: 14px 0 12px;
  text-align: center;
  letter-spacing: 0.15em;
  font-weight: 700;
}
.help {
  margin-top: 12px;
}
.retry {
  margin-top: 8px;
}
.existing {
  margin: -6px 0 14px;
}
.error {
  color: var(--critical-text);
  font-size: 13px;
  margin: 0 0 12px;
}
</style>
