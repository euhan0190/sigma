<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { NButton, NDataTable, NEmpty, NInput, NInputNumber, NModal, NPopconfirm, NProgress, NTabPane, NTabs, useMessage } from 'naive-ui'
import { Pencil, Plus, Trash2 } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import { listSubjectsAndRooms } from '@/api/academy'
import { isReal } from '@/api/client'
import { createClassroom, createSubject, deleteClassroom, deleteSubject, renameSubject, updateClassroom } from '@/api/lessonReal'

/** 과목·과정·강의실 (FR-AC-030). 실제 연결 시 과목·강의실을 등록·수정·삭제한다(쓰는 반이 있으면 삭제 불가) */
defineProps<{ embedded?: boolean }>()
const message = useMessage()
const REAL = isReal('classes')
const data = ref<Awaited<ReturnType<typeof listSubjectsAndRooms>> | null>(null)
async function load() {
  data.value = await listSubjectsAndRooms()
}
onMounted(load)
const WEEK_CAPACITY_HOURS = 6 * 9 // 월~토, 하루 9시간 운영 기준

// 과목·강의실 편집 (하나의 모달)
const editor = ref<{ kind: 'subject' | 'room'; id: string | null; name: string; capacity: number } | null>(null)
const saving = ref(false)
function openSubject(s?: { id: string; name: string }) {
  editor.value = { kind: 'subject', id: s?.id ?? null, name: s?.name ?? '', capacity: 0 }
}
function openRoom(r?: { id: string; name: string; capacity: number }) {
  editor.value = { kind: 'room', id: r?.id ?? null, name: r?.name ?? '', capacity: r?.capacity ?? 12 }
}
async function save() {
  const e = editor.value!
  if (!e.name.trim()) return message.warning('이름을 입력하세요.')
  saving.value = true
  try {
    if (e.kind === 'subject') await (e.id ? renameSubject(e.id, e.name.trim()) : createSubject(e.name.trim()))
    else await (e.id ? updateClassroom(e.id, e.name.trim(), e.capacity) : createClassroom(e.name.trim(), e.capacity))
    message.success('저장했습니다.')
    editor.value = null
    await load()
  } catch (err) {
    message.error(err instanceof Error ? err.message : '저장하지 못했습니다.')
  } finally {
    saving.value = false
  }
}
async function remove(kind: 'subject' | 'room', id: string) {
  try {
    await (kind === 'subject' ? deleteSubject(id) : deleteClassroom(id))
    message.success('삭제했습니다.')
    await load()
  } catch (err) {
    message.error(err instanceof Error ? err.message : '삭제하지 못했습니다.')
  }
}
</script>

<template>
  <div :class="{ page: !embedded }">
    <PageHeader v-if="!embedded" title="과목·강의실" description="과목, 과정·교재, 강의실을 관리합니다. 과정은 반을 만들 때 함께 만들어집니다." />
    <section v-if="data" class="card rise">
      <NTabs type="line" animated>
        <NTabPane name="subject" tab="과목">
          <div class="subjects">
            <div v-for="s in data.subjects" :key="s.id" class="subject">
              <div class="between">
                <strong>{{ s.name }}</strong>
                <span v-if="REAL" class="tools">
                  <NButton quaternary circle size="tiny" aria-label="이름 바꾸기" @click="openSubject(s)"><Pencil :size="13" /></NButton>
                  <NPopconfirm @positive-click="remove('subject', s.id)">
                    <template #trigger><NButton quaternary circle size="tiny" aria-label="삭제"><Trash2 :size="13" /></NButton></template>
                    {{ s.name }} 과목을 삭제할까요?
                  </NPopconfirm>
                </span>
              </div>
              <span class="muted">{{ s.classCount }}개 반</span>
            </div>
            <button v-if="REAL" class="add" @click="openSubject()"><Plus :size="16" /> 과목 추가</button>
          </div>
          <NEmpty v-if="!data.subjects.length && !REAL" description="과목이 없습니다" />
        </NTabPane>
        <NTabPane name="course" tab="과정·교재">
          <NDataTable
            :bordered="false"
            :data="data.courses"
            :columns="[
              { title: '과정', key: 'name' },
              { title: '과목', key: 'subject', width: 90 },
              { title: '교재', key: 'textbook' },
              { title: '개설 반', key: 'classCount', width: 90 },
            ]"
          />
        </NTabPane>
        <NTabPane name="room" tab="강의실">
          <div class="rooms">
            <div v-for="r in data.classrooms" :key="r.id" class="room">
              <div class="between">
                <strong>{{ r.name }}</strong>
                <span class="muted">
                  {{ r.capacity }}석
                  <template v-if="REAL">
                    <NButton quaternary circle size="tiny" aria-label="수정" @click="openRoom(r)"><Pencil :size="13" /></NButton>
                    <NPopconfirm @positive-click="remove('room', r.id)">
                      <template #trigger><NButton quaternary circle size="tiny" aria-label="삭제"><Trash2 :size="13" /></NButton></template>
                      {{ r.name }}을(를) 삭제할까요?
                    </NPopconfirm>
                  </template>
                </span>
              </div>
              <div class="muted small">주간 사용 {{ r.weeklyHours.toFixed(1) }}시간</div>
              <NProgress type="line" :percentage="Math.round((r.weeklyHours / WEEK_CAPACITY_HOURS) * 100)" :height="8" border-radius="8px" />
            </div>
            <button v-if="REAL" class="add" @click="openRoom()"><Plus :size="16" /> 강의실 추가</button>
          </div>
        </NTabPane>
      </NTabs>
    </section>

    <NModal :show="!!editor" preset="card" :title="editor?.kind === 'subject' ? (editor.id ? '과목 이름 바꾸기' : '과목 추가') : editor?.id ? '강의실 수정' : '강의실 추가'" style="max-width: 420px" @update:show="(v: boolean) => !v && (editor = null)">
      <div v-if="editor" class="form">
        <NInput v-model:value="editor.name" :placeholder="editor.kind === 'subject' ? '예: 수학' : '예: 101호'" :maxlength="30" @keyup.enter="save" />
        <label v-if="editor.kind === 'room'" class="cap">정원 <NInputNumber v-model:value="editor.capacity" :min="1" :max="500" style="width: 120px" /> 석</label>
      </div>
      <template #footer>
        <div class="actions">
          <NButton @click="editor = null">취소</NButton>
          <NButton type="primary" :loading="saving" @click="save">저장</NButton>
        </div>
      </template>
    </NModal>
  </div>
</template>

<style scoped>
.subjects,
.rooms {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(220px, 1fr));
  gap: 12px;
  padding-top: 8px;
}
.subject,
.room {
  border: 1px solid var(--border);
  border-radius: 14px;
  padding: 16px;
  display: grid;
  gap: 6px;
  background: var(--surface-2);
}
.subject strong {
  font-size: 18px;
}
.small {
  font-size: 12px;
}
.add {
  border: 1px dashed var(--border-strong);
  border-radius: 14px;
  background: transparent;
  color: var(--text-2);
  font: inherit;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  min-height: 84px;
  cursor: pointer;
}
.add:hover {
  border-color: var(--brand);
  color: var(--brand);
}
.form {
  display: grid;
  gap: 12px;
}
.cap {
  display: flex;
  align-items: center;
  gap: 8px;
}
.actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}
</style>
