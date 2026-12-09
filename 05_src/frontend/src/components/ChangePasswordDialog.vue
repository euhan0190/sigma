<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { NButton, NForm, NFormItem, NInput, NModal, useMessage } from 'naive-ui'
import { changePassword, mySocialAccounts, realAuth, SOCIAL_LABEL, unlinkSocialAccount, type SocialAccount, type SocialProvider } from '@/api/auth'

/** 로그인한 본인의 비밀번호 변경. 다른 기기의 로그인은 끊기고 지금 로그인은 유지된다 */
const show = defineModel<boolean>('show', { required: true })
const message = useMessage()
const form = ref({ current: '', next: '', confirm: '' })
const saving = ref(false)

watch(show, (v) => {
  if (v) {
    form.value = { current: '', next: '', confirm: '' }
    void loadSocial()
  }
})

// 간편 로그인 연결 (네이버 등). 연결은 로그인 화면에서 간편 로그인 → 아이디 확인으로 한다
const social = ref<SocialAccount[]>([])
async function loadSocial() {
  if (!realAuth()) return
  try {
    social.value = await mySocialAccounts()
  } catch {
    social.value = []
  }
}
const socialLabel = (p: string) => SOCIAL_LABEL[p.toLowerCase() as SocialProvider] ?? p
async function unlink(p: string) {
  try {
    await unlinkSocialAccount(p)
    message.success(`${socialLabel(p)} 연결을 해제했습니다.`)
    await loadSocial()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '연결을 해제하지 못했습니다.')
  }
}

// 가입과 같은 규칙: 8~64자, 영문·숫자 모두 포함
const ruleError = computed(() => {
  const p = form.value.next
  if (!p) return ''
  if (p.length < 8 || p.length > 64) return '8~64자로 입력하세요.'
  if (!/[A-Za-z]/.test(p) || !/\d/.test(p)) return '영문과 숫자를 모두 포함하세요.'
  if (p === form.value.current) return '현재 비밀번호와 다르게 입력하세요.'
  return ''
})
const confirmError = computed(() => (form.value.confirm && form.value.confirm !== form.value.next ? '새 비밀번호와 다릅니다.' : ''))

async function save() {
  const f = form.value
  if (!f.current) return message.warning('현재 비밀번호를 입력하세요.')
  if (!f.next || ruleError.value) return message.warning(ruleError.value || '새 비밀번호를 입력하세요.')
  if (f.next !== f.confirm) return message.warning('새 비밀번호 확인이 일치하지 않습니다.')
  saving.value = true
  try {
    await changePassword(f.current, f.next)
    show.value = false
    message.success('비밀번호를 변경했습니다. 다른 기기의 로그인은 해제되었습니다.')
  } catch (e) {
    message.error(e instanceof Error ? e.message : '비밀번호를 변경하지 못했습니다.')
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <NModal v-model:show="show" preset="card" title="비밀번호 변경" style="max-width: 420px" :mask-closable="!saving">
    <NForm label-placement="top" :show-require-mark="false" @submit.prevent="save">
      <NFormItem label="현재 비밀번호">
        <NInput v-model:value="form.current" type="password" show-password-on="click" :input-props="{ autocomplete: 'current-password' }" placeholder="현재 비밀번호" />
      </NFormItem>
      <NFormItem label="새 비밀번호" :validation-status="ruleError ? 'error' : undefined" :feedback="ruleError || '8~64자, 영문과 숫자를 모두 포함'">
        <NInput v-model:value="form.next" type="password" show-password-on="click" :maxlength="64" :input-props="{ autocomplete: 'new-password' }" placeholder="새 비밀번호" />
      </NFormItem>
      <NFormItem label="새 비밀번호 확인" :validation-status="confirmError ? 'error' : undefined" :feedback="confirmError">
        <NInput v-model:value="form.confirm" type="password" show-password-on="click" :maxlength="64" :input-props="{ autocomplete: 'new-password' }" placeholder="한 번 더 입력" @keyup.enter="save" />
      </NFormItem>
    </NForm>
    <p class="muted small">변경하면 다른 기기·브라우저의 로그인은 해제됩니다. 지금 화면은 그대로 쓸 수 있습니다.</p>
    <div v-if="social.length" class="social">
      <div class="muted small">연결된 간편 로그인</div>
      <div v-for="s in social" :key="s.provider" class="row between">
        <span>{{ socialLabel(s.provider) }}<span v-if="s.email" class="muted small"> · {{ s.email }}</span></span>
        <NButton size="tiny" secondary @click="unlink(s.provider)">연결 해제</NButton>
      </div>
    </div>
    <template #footer>
      <div class="row" style="justify-content: flex-end">
        <NButton :disabled="saving" @click="show = false">취소</NButton>
        <NButton type="primary" :loading="saving" @click="save">변경</NButton>
      </div>
    </template>
  </NModal>
</template>

<style scoped>
.social {
  margin-top: 14px;
  padding-top: 12px;
  border-top: 1px solid var(--border);
  display: grid;
  gap: 8px;
}
</style>
