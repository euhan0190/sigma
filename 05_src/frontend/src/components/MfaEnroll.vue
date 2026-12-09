<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { NButton, NInput, NSpin, useMessage } from 'naive-ui'
import QRCode from 'qrcode'
import { enableMfa, startMfaSetup } from '@/api/auth'

/**
 * 인증 앱(Google·Microsoft Authenticator 등) 등록: QR 코드 또는 키 직접 입력 → 6자리 코드로 확인.
 * token을 넘기면 로그인 토큰으로 등록한다(운영자 첫 로그인).
 */
const props = defineProps<{ token?: string }>()
const emit = defineEmits<{ done: [] }>()
const message = useMessage()

const loading = ref(true)
const qr = ref('')
const secret = ref('')
const code = ref('')
const saving = ref(false)

onMounted(async () => {
  try {
    const s = await startMfaSetup(props.token)
    secret.value = s.secret
    qr.value = await QRCode.toDataURL(s.otpauthUri, { width: 184, margin: 1 })
  } catch (e) {
    message.error(e instanceof Error ? e.message : '등록을 시작하지 못했습니다.')
  } finally {
    loading.value = false
  }
})

const grouped = () => secret.value.replace(/(.{4})/g, '$1 ').trim()

async function confirm() {
  const c = code.value.replace(/\s/g, '')
  if (!/^\d{6}$/.test(c)) return message.warning('인증 앱에 나온 6자리 숫자를 입력하세요.')
  saving.value = true
  try {
    await enableMfa(c, props.token)
    message.success('2단계 인증을 켰습니다. 다음 로그인부터 인증 코드를 입력합니다.')
    emit('done')
  } catch (e) {
    message.error(e instanceof Error ? e.message : '확인하지 못했습니다.')
    code.value = ''
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <NSpin :show="loading">
    <ol class="steps">
      <li>휴대폰에 <strong>Google Authenticator</strong> 또는 <strong>Microsoft Authenticator</strong> 앱을 설치하세요.</li>
      <li>
        앱에서 QR 코드를 스캔하세요.
        <div class="qr">
          <img v-if="qr" :src="qr" alt="인증 앱 등록 QR 코드" width="184" height="184" />
        </div>
        <small class="muted">스캔이 안 되면 키를 직접 입력: <code class="secret">{{ grouped() }}</code></small>
      </li>
      <li>
        앱에 나온 6자리 코드를 입력하세요.
        <div class="row confirm">
          <NInput v-model:value="code" :maxlength="7" placeholder="123456" :input-props="{ inputmode: 'numeric', autocomplete: 'one-time-code' }" @keyup.enter="confirm" />
          <NButton type="primary" :loading="saving" :disabled="!secret" @click="confirm">확인</NButton>
        </div>
      </li>
    </ol>
  </NSpin>
</template>

<style scoped>
.steps {
  margin: 0;
  padding-left: 20px;
  display: grid;
  gap: 14px;
  font-size: 14px;
}
.qr {
  margin: 10px 0 6px;
  width: 184px;
  height: 184px;
  border: 1px solid var(--border);
  border-radius: 12px;
  overflow: hidden;
  background: #fff;
}
.secret {
  font-family: ui-monospace, monospace;
  letter-spacing: 0.04em;
  user-select: all;
}
.confirm {
  margin-top: 8px;
  gap: 8px;
  display: flex;
}
</style>
