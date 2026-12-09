<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { NButton, NModal, NSelect } from 'naive-ui'
import { Eye, Smartphone, UserPlus } from '@lucide/vue'
import CopyField from '@/components/CopyField.vue'
import { listStudents, type StudentRow } from '@/api/academy'
import { getPortalPreview, setPortalPreview } from '@/api/portal'
import { usePortalChild } from '@/views/portal/usePortalChild'

/**
 * 학부모 포털 (모바일) 안내: 보호자에게 알려 줄 접속 주소와, 학생을 골라 그 보호자가 보는 화면을 미리 보는 기능.
 * 보호자는 학생 상세 > 보호자 > '포털 초대' 문자로 가입한 뒤 이 주소에서 로그인한다.
 */
const show = defineModel<boolean>('show', { required: true })
const router = useRouter()
const students = ref<StudentRow[]>([])
const studentId = ref<string | null>(getPortalPreview()?.studentId ?? null)
const loginUrl = computed(() => `${location.origin}${location.pathname}#/login`)

watch(show, async (v) => {
  if (v && !students.value.length) students.value = await listStudents({ status: 'ENROLLED' }).catch(() => [])
})
const options = computed(() => students.value.map((s) => ({ label: `${s.name} (${s.grade || '-'}) · ${s.guardianName}`, value: s.id })))

function openPreview() {
  const s = students.value.find((x) => x.id === studentId.value)
  if (!s) return
  setPortalPreview({ studentId: s.id, studentName: s.name })
  // 이전에 본 자녀 정보는 비운다
  const { childId, children } = usePortalChild()
  childId.value = null
  children.value = []
  show.value = false
  router.push('/portal')
}
</script>

<template>
  <NModal v-model:show="show" preset="card" title="학부모 포털 (모바일)" style="max-width: 520px">
    <section class="block">
      <h4><Smartphone :size="16" /> 학부모 접속 주소</h4>
      <p class="muted small">보호자는 휴대폰에서 이 주소로 로그인합니다. 홈 화면에 추가하면 앱처럼 쓸 수 있습니다.</p>
      <CopyField :value="loginUrl" />
      <p class="muted small hint">
        <UserPlus :size="13" /> 처음에는 <b>학생 상세 > 보호자 > 포털 초대</b>로 가입 링크(문자)를 보내야 합니다. 보호자가 가입하면 이 주소에서 로그인할 수 있습니다.
      </p>
    </section>
    <section class="block">
      <h4><Eye :size="16" /> 학부모 화면 미리보기</h4>
      <p class="muted small">학생을 고르면 그 학생 보호자가 보는 포털 화면(시간표·출결·수강료·공지)을 읽기 전용으로 엽니다.</p>
      <div class="pick">
        <NSelect v-model:value="studentId" :options="options" filterable placeholder="학생 이름으로 검색" />
        <NButton type="primary" :disabled="!studentId" @click="openPreview">미리보기 열기</NButton>
      </div>
    </section>
  </NModal>
</template>

<style scoped>
.block + .block {
  margin-top: 18px;
  padding-top: 16px;
  border-top: 1px solid var(--border);
}
h4 {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 0 0 6px;
  font-size: 14px;
}
.small {
  font-size: 12.5px;
}
.hint {
  margin-top: 8px;
}
.pick {
  display: grid;
  grid-template-columns: 1fr auto;
  gap: 8px;
}
</style>
