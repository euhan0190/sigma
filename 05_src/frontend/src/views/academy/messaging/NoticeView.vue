<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { NButton, NCheckbox, NInput, NModal, NRadioButton, NRadioGroup, NSelect, useDialog, useMessage } from 'naive-ui'
import { Eye, Megaphone, Pencil, Pin, Plus, Trash2 } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import { deleteNotice, listNotices, saveNotice } from '@/api/messaging'
import { listClassGroups } from '@/api/academy'
import { date, fromNow } from '@/utils/format'

/** 포털 공지사항 (FR-AC-073) */
const message = useMessage()
const dialog = useDialog()
type Row = Awaited<ReturnType<typeof listNotices>>[number]
const rows = ref<Row[]>([])
async function load() {
  rows.value = await listNotices()
}
const classOptions = ref<{ label: string; value: string }[]>([])
onMounted(async () => {
  void load()
  classOptions.value = (await listClassGroups()).filter((c) => c.status === 'ACTIVE').map((c) => ({ label: c.name, value: c.id }))
})

/** 내용을 누르면 읽기 모드로 연다. 수정은 연필 버튼(또는 읽기 창의 수정 버튼)으로 */
const viewing = ref<Row | null>(null)
function edit(n: Row) {
  viewing.value = null
  open(n)
}

const modal = ref(false)
const form = ref({ id: undefined as string | undefined, title: '', content: '', target: 'ALL' as 'ALL' | 'CLASS', classGroupIds: [] as string[], pinned: false })
function open(n?: Row) {
  form.value = n ? { id: n.id, title: n.title, content: n.content, target: n.target, classGroupIds: [...n.classGroupIds], pinned: n.pinned } : { id: undefined, title: '', content: '', target: 'ALL', classGroupIds: [], pinned: false }
  modal.value = true
}
async function save() {
  if (!form.value.title) return message.warning('제목을 입력하세요.')
  if (!form.value.content) return message.warning('내용을 입력하세요.')
  if (form.value.target === 'CLASS' && !form.value.classGroupIds.length) return message.warning('공지할 반을 고르세요.')
  try {
    await saveNotice(form.value)
  } catch (e) {
    return message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  }
  modal.value = false
  message.success(form.value.id ? '공지를 수정했습니다.' : '공지를 게시했습니다. 학부모·학생 포털에 표시됩니다.')
  load()
}
function remove(n: Row) {
  dialog.warning({
    title: '공지 삭제',
    content: `'${n.title}' 공지를 삭제할까요?`,
    positiveText: '삭제',
    negativeText: '취소',
    onPositiveClick: async () => {
      await deleteNotice(n.id)
      load()
    },
  })
}
</script>

<template>
  <div class="page">
    <PageHeader title="공지사항" description="학부모·학생 포털에 보이는 공지입니다.">
      <NButton type="primary" @click="open()"><template #icon><Plus :size="16" /></template>공지 작성</NButton>
    </PageHeader>
    <div class="list">
      <article v-for="(n, i) in rows" :key="n.id" class="card rise notice" :class="{ pinned: n.pinned }" :style="{ animationDelay: `${i * 0.04}s` }">
        <div class="n-icon"><component :is="n.pinned ? Pin : Megaphone" :size="18" /></div>
        <div class="grow" @click="viewing = n">
          <div class="row">
            <strong>{{ n.title }}</strong>
            <span v-if="n.target === 'CLASS'" class="tag">{{ n.classNames.join(', ') }}</span>
            <span v-else class="tag all">전체</span>
          </div>
          <p class="text-2">{{ n.content }}</p>
          <div class="muted small">{{ n.author }} · {{ date(n.publishedAt, 'YYYY.MM.DD') }} ({{ fromNow(n.publishedAt) }}) · <Eye :size="12" /> {{ n.views }}</div>
        </div>
        <div class="actions">
          <NButton quaternary circle aria-label="수정" title="수정" @click="edit(n)"><Pencil :size="16" /></NButton>
          <NButton quaternary circle aria-label="삭제" title="삭제" @click="remove(n)"><Trash2 :size="16" /></NButton>
        </div>
      </article>
    </div>

    <NModal :show="!!viewing" preset="card" :title="viewing?.title" style="max-width: 640px" @update:show="(v: boolean) => !v && (viewing = null)">
      <template v-if="viewing">
        <div class="view-meta muted small">
          <span v-if="viewing.pinned" class="tag"><Pin :size="11" /> 상단 고정</span>
          <span v-if="viewing.target === 'CLASS'" class="tag">{{ viewing.classNames.join(', ') }}</span>
          <span v-else class="tag all">전체</span>
          {{ viewing.author }} · {{ date(viewing.publishedAt, 'YYYY.MM.DD') }} ({{ fromNow(viewing.publishedAt) }}) · <Eye :size="12" /> {{ viewing.views }}
        </div>
        <div class="view-body">{{ viewing.content }}</div>
      </template>
      <template #footer>
        <div class="row" style="justify-content: flex-end">
          <NButton @click="viewing = null">닫기</NButton>
          <NButton type="primary" @click="edit(viewing!)"><template #icon><Pencil :size="16" /></template>수정</NButton>
        </div>
      </template>
    </NModal>

    <NModal v-model:show="modal" preset="card" :title="form.id ? '공지 수정' : '공지 작성'" style="max-width: 560px">
      <div class="form">
        <NInput v-model:value="form.title" placeholder="제목" />
        <NInput v-model:value="form.content" type="textarea" :rows="6" placeholder="내용" />
        <NRadioGroup v-model:value="form.target">
          <NRadioButton value="ALL">전체</NRadioButton>
          <NRadioButton value="CLASS">반 지정</NRadioButton>
        </NRadioGroup>
        <NSelect v-if="form.target === 'CLASS'" v-model:value="form.classGroupIds" multiple :options="classOptions" />
        <NCheckbox v-model:checked="form.pinned">상단 고정</NCheckbox>
      </div>
      <template #footer>
        <div class="row" style="justify-content: flex-end">
          <NButton @click="modal = false">취소</NButton>
          <NButton type="primary" @click="save">{{ form.id ? '저장' : '게시' }}</NButton>
        </div>
      </template>
    </NModal>
  </div>
</template>

<style scoped>
.list {
  display: grid;
  gap: 12px;
}
.notice {
  display: flex;
  gap: 14px;
  align-items: flex-start;
  cursor: pointer;
}
.notice.pinned {
  border-color: color-mix(in srgb, var(--brand) 45%, transparent);
}
.n-icon {
  width: 40px;
  height: 40px;
  border-radius: 12px;
  display: grid;
  place-items: center;
  background: color-mix(in srgb, var(--brand) 16%, transparent);
  color: var(--brand);
  flex: none;
}
.grow {
  flex: 1;
}
p {
  margin: 6px 0;
  font-size: 13.5px;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}
.actions {
  display: flex;
  gap: 2px;
  flex: none;
}
.view-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  align-items: center;
  margin-bottom: 14px;
}
.view-body {
  white-space: pre-wrap;
  word-break: break-word;
  line-height: 1.7;
  font-size: 14px;
  max-height: 60vh;
  overflow-y: auto;
}
.small {
  font-size: 12px;
  display: inline-flex;
  gap: 3px;
  align-items: center;
}
.tag {
  font-size: 11px;
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--surface-2);
}
.tag.all {
  background: color-mix(in srgb, var(--brand) 16%, transparent);
}
.form {
  display: grid;
  gap: 12px;
}
</style>
