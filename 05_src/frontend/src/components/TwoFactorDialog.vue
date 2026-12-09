<script setup lang="ts">
import { ref, watch } from 'vue'
import { NButton, NInput, NModal, NSpin, NTag, useMessage } from 'naive-ui'
import { ShieldCheck } from '@lucide/vue'
import dayjs from 'dayjs'
import MfaEnroll from './MfaEnroll.vue'
import { disableMfa, mfaStatus, type MfaStatus } from '@/api/auth'

/** 내 계정의 2단계 인증(OTP) 켜기·끄기 (FR-CM-004) */
const show = defineModel<boolean>('show', { required: true })
const message = useMessage()

const status = ref<MfaStatus | null>(null)
const mode = ref<'view' | 'enroll' | 'disable'>('view')
const code = ref('')
const saving = ref(false)

async function load() {
  status.value = null
  mode.value = 'view'
  code.value = ''
  try {
    status.value = await mfaStatus()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '상태를 불러오지 못했습니다.')
  }
}
watch(show, (v) => v && load())

async function turnOff() {
  const c = code.value.replace(/\s/g, '')
  if (!/^\d{6}$/.test(c)) return message.warning('인증 앱에 나온 6자리 숫자를 입력하세요.')
  saving.value = true
  try {
    await disableMfa(c)
    message.success('2단계 인증을 껐습니다.')
    await load()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '끄지 못했습니다.')
    code.value = ''
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <NModal v-model:show="show" preset="card" title="2단계 인증 (OTP)" style="max-width: 460px" :mask-closable="!saving">
    <NSpin :show="!status">
      <template v-if="mode === 'enroll'">
        <MfaEnroll @done="load" />
      </template>
      <template v-else-if="status">
        <div class="state">
          <ShieldCheck :size="22" :class="status.enabled ? 'on' : 'off'" />
          <div>
            <NTag :type="status.enabled ? 'success' : 'default'" size="small" round>{{ status.enabled ? '사용 중' : '사용 안 함' }}</NTag>
            <small v-if="status.enabledAt" class="muted"> · {{ dayjs(status.enabledAt).format('YYYY-MM-DD') }}부터</small>
            <p class="muted small">로그인할 때 비밀번호와 함께 휴대폰 인증 앱의 6자리 코드를 입력합니다. 비밀번호가 유출되어도 계정을 지킬 수 있습니다.</p>
          </div>
        </div>
        <template v-if="status.enabled && mode === 'disable'">
          <p class="small">끄려면 인증 앱의 현재 코드를 입력하세요.</p>
          <div class="row" style="display: flex; gap: 8px">
            <NInput v-model:value="code" :maxlength="7" placeholder="123456" :input-props="{ inputmode: 'numeric', autocomplete: 'one-time-code' }" @keyup.enter="turnOff" />
            <NButton type="error" :loading="saving" @click="turnOff">끄기</NButton>
          </div>
        </template>
        <p v-if="status.required" class="muted small">운영자 계정은 2단계 인증이 필수라 끌 수 없습니다.</p>
      </template>
    </NSpin>
    <template #footer>
      <div class="row" style="display: flex; justify-content: flex-end; gap: 8px">
        <NButton @click="show = false">닫기</NButton>
        <NButton v-if="status && !status.enabled && mode === 'view'" type="primary" @click="mode = 'enroll'">켜기</NButton>
        <NButton v-if="status?.enabled && !status.required && mode === 'view'" @click="mode = 'disable'">끄기</NButton>
      </div>
    </template>
  </NModal>
</template>

<style scoped>
.state {
  display: flex;
  gap: 12px;
  align-items: flex-start;
}
.on {
  color: var(--success, #16a34a);
}
.off {
  color: var(--text-3);
}
.small {
  font-size: 13px;
}
</style>
