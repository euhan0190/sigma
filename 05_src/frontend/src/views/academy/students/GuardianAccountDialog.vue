<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { NButton, NInput, NModal, NRadio, NRadioGroup, NSpin, useMessage } from 'naive-ui'
import { getGuardianPortalAccount, resetGuardianPassword, type GuardianPortalAccount } from '@/api/academy'
import CopyField from '@/components/CopyField.vue'
import { date } from '@/utils/format'

/** 학생 상세 > 보호자의 학부모 포털 계정: 아이디 확인, 비밀번호 변경 (분실 대응) */
const props = defineProps<{ studentId: string; guardian: { id: string; name: string } | null }>()
const emit = defineEmits<{ close: [] }>()
const message = useMessage()

const account = ref<GuardianPortalAccount | null>(null)
const loading = ref(false)
const mode = ref<'generate' | 'manual'>('generate')
const newPassword = ref('')
const saving = ref(false)
const temporary = ref<string | null>(null)
const done = ref(false)

watch(
  () => props.guardian,
  async (g) => {
    account.value = null
    temporary.value = null
    done.value = false
    newPassword.value = ''
    mode.value = 'generate'
    if (!g) return
    loading.value = true
    try {
      account.value = await getGuardianPortalAccount(props.studentId, g.id)
    } catch (e) {
      message.error(e instanceof Error ? e.message : '계정 정보를 불러오지 못했습니다.')
      emit('close')
    } finally {
      loading.value = false
    }
  },
  { immediate: true },
)

// 가입·변경과 같은 규칙: 8~64자, 영문·숫자 포함
const ruleError = computed(() => {
  const p = newPassword.value
  if (mode.value !== 'manual' || !p) return ''
  if (p.length < 8 || p.length > 64) return '8~64자로 입력하세요.'
  if (!/[A-Za-z]/.test(p) || !/\d/.test(p)) return '영문과 숫자를 모두 포함하세요.'
  return ''
})

async function save() {
  if (!props.guardian) return
  if (mode.value === 'manual' && (!newPassword.value || ruleError.value)) return message.warning(ruleError.value || '새 비밀번호를 입력하세요.')
  saving.value = true
  try {
    const r = await resetGuardianPassword(props.studentId, props.guardian.id, mode.value === 'manual' ? newPassword.value : undefined)
    temporary.value = r.temporaryPassword
    done.value = true
    message.success('비밀번호를 변경했습니다. 보호자의 기존 로그인은 모두 해제되었습니다.')
  } catch (e) {
    message.error(e instanceof Error ? e.message : '비밀번호를 변경하지 못했습니다.')
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <NModal :show="!!guardian" preset="card" :title="guardian ? `${guardian.name} 보호자 포털 계정` : ''" style="max-width: 440px" :mask-closable="!saving" @update:show="(v: boolean) => !v && emit('close')">
    <NSpin :show="loading">
      <div v-if="account" class="form">
        <template v-if="account.linked">
          <dl class="info">
            <dt>아이디</dt>
            <dd><b>{{ account.loginId ?? account.email ?? '-' }}</b></dd>
            <template v-if="account.email && account.loginId">
              <dt>이메일</dt>
              <dd>{{ account.email }}</dd>
            </template>
            <dt>가입</dt>
            <dd>{{ account.joinedAt ? date(account.joinedAt, 'YYYY.MM.DD') : '-' }}</dd>
            <dt>최근 로그인</dt>
            <dd>{{ account.lastLoginAt ? date(account.lastLoginAt, 'YYYY.MM.DD HH:mm') : '없음' }}</dd>
            <template v-if="account.locked">
              <dt>상태</dt>
              <dd class="bad">로그인 실패로 잠김 (비밀번호를 바꾸면 풀립니다)</dd>
            </template>
          </dl>

          <template v-if="!account.resettable">
            <p class="muted small warn">{{ account.reason }}</p>
          </template>
          <template v-else-if="done">
            <template v-if="temporary">
              <span class="muted small">임시 비밀번호 (이 창을 닫으면 다시 볼 수 없습니다)</span>
              <CopyField :value="temporary" />
              <p class="muted small">보호자에게 전달하고, 로그인 후 오른쪽 위 메뉴의 비밀번호 변경으로 바꾸도록 안내하세요.</p>
            </template>
            <p v-else class="muted small">입력한 새 비밀번호로 변경했습니다. 보호자에게 전달하세요.</p>
          </template>
          <template v-else>
            <h4 class="sub">비밀번호 변경</h4>
            <NRadioGroup v-model:value="mode">
              <NRadio value="generate">임시 비밀번호 만들기</NRadio>
              <NRadio value="manual">직접 입력</NRadio>
            </NRadioGroup>
            <template v-if="mode === 'manual'">
              <NInput v-model:value="newPassword" type="password" show-password-on="click" :maxlength="64" placeholder="새 비밀번호 (8~64자, 영문·숫자 포함)" :status="ruleError ? 'error' : undefined" :input-props="{ autocomplete: 'new-password' }" />
              <span v-if="ruleError" class="small bad">{{ ruleError }}</span>
            </template>
            <p class="muted small">변경하면 보호자의 기존 로그인이 모두 해제되고 잠금도 풀립니다. 변경 기록은 감사 로그에 남습니다.</p>
          </template>
        </template>
        <p v-else class="muted">{{ account.reason }}</p>
      </div>
    </NSpin>
    <template #footer>
      <div class="row" style="justify-content: flex-end">
        <NButton :disabled="saving" @click="emit('close')">{{ done ? '닫기' : '취소' }}</NButton>
        <NButton v-if="account?.linked && account.resettable && !done" type="primary" :loading="saving" @click="save">비밀번호 변경</NButton>
      </div>
    </template>
  </NModal>
</template>

<style scoped>
.form {
  display: flex;
  flex-direction: column;
  gap: 10px;
  min-height: 60px;
}
.info {
  display: grid;
  grid-template-columns: 88px 1fr;
  gap: 6px 10px;
  margin: 0;
  font-size: 14px;
}
.info dt {
  color: var(--text-2);
}
.info dd {
  margin: 0;
  word-break: break-all;
}
.sub {
  margin: 8px 0 0;
  font-size: 13px;
  color: var(--text-2);
}
.bad {
  color: var(--critical-text);
}
.warn {
  padding: 10px 12px;
  border-radius: 10px;
  background: var(--surface-2);
}
</style>
