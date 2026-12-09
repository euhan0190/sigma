<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { NAlert, NButton, NDatePicker, NEmpty, NForm, NFormItem, NInput, NModal, NPopconfirm, NRadioButton, NRadioGroup, NSelect, NSwitch, useMessage } from 'naive-ui'
import { Coins, FileText, Pencil, Plus, Send, Settings2, Smartphone, Trash2 } from '@lucide/vue'
import { AUTO_VARIABLES, createTemplate, deleteTemplate, estimate as estimateApi, listTemplates, send, updateTemplate, type AlimtalkTemplate, type Estimate, type Scope, type SendChannel } from '@/api/messagingReal'
import { listStudents, type StudentRow } from '@/api/academy'
import { useAppStore } from '@/stores/app'

/**
 * 문자·카카오 알림톡 실제 발송 (FR-AC-070, 071).
 * 알림톡은 카카오 심사를 통과한 템플릿 본문 그대로만 보낼 수 있고, 광고성 내용은 보낼 수 없다.
 * 문자는 내용을 직접 쓰고(90byte 넘으면 LMS), 학원 휴대폰 문자를 쓰면 휴대폰이 보내고 포인트를 차감하지 않는다.
 */
const router = useRouter()
const message = useMessage()
const app = useAppStore()

const templates = ref<AlimtalkTemplate[]>([])
const students = ref<StudentRow[]>([])
const form = reactive({
  channel: 'SMS' as SendChannel,
  content: '',
  templateId: null as string | null,
  title: '',
  scope: 'ALL_GUARDIANS' as Scope,
  studentIds: [] as string[],
  phonesText: '',
  variables: {} as Record<string, string>,
  reserve: false,
  at: Date.now() + 86_400_000,
})
const est = ref<Estimate | null>(null)
const sending = ref(false)

async function load() {
  templates.value = await listTemplates()
  students.value = (await listStudents({ status: 'ENROLLED' })).filter((s) => s.status === 'ENROLLED')
  if (!form.templateId && templates.value[0]) form.templateId = templates.value[0].id
}
onMounted(load)

const sms = computed(() => form.channel === 'SMS')
const template = computed(() => templates.value.find((t) => t.id === form.templateId) ?? null)
/** 문자 본문의 #{변수} 목록 */
const smsVariables = computed(() => [...new Set([...form.content.matchAll(/#\{([^{}]+)}/g)].map((m) => m[1]!))])
const manualVariables = computed(() => (sms.value ? smsVariables.value : (template.value?.variables ?? [])).filter((v) => !AUTO_VARIABLES.includes(v)))
const bytes = computed(() => [...form.content].reduce((s, ch) => s + (ch.charCodeAt(0) > 127 ? 2 : 1), 0))
const phones = computed(() => form.phonesText.split(/[\s,;]+/).map((p) => p.trim()).filter(Boolean))

const request = computed(() => ({
  channel: form.channel,
  templateId: sms.value ? undefined : (form.templateId ?? undefined),
  content: sms.value ? form.content : undefined,
  title: form.title || undefined,
  variables: Object.fromEntries(manualVariables.value.map((v) => [v, form.variables[v] ?? ''])),
  recipients: { scope: form.scope, studentIds: form.scope === 'STUDENTS' ? form.studentIds : undefined, phones: form.scope === 'PHONES' ? phones.value : undefined },
  scheduledAt: form.reserve ? new Date(form.at).toISOString() : null,
}))

let timer = 0
watch(
  request,
  (r) => {
    clearTimeout(timer)
    if ((r.channel === 'ALIMTALK' ? !r.templateId : !r.content?.trim()) || (r.recipients.scope === 'STUDENTS' && !r.recipients.studentIds?.length) || (r.recipients.scope === 'PHONES' && !r.recipients.phones?.length)) {
      est.value = null
      return
    }
    timer = window.setTimeout(async () => {
      est.value = await estimateApi(r).catch(() => null)
    }, 250)
  },
  { deep: true, immediate: true },
)

const preview = computed(() => {
  const body = sms.value ? form.content : template.value?.content
  if (!body) return ''
  const sample: Record<string, string> = { 학생명: students.value[0]?.name ?? '김민준', 학원명: app.me?.tenant?.name ?? '우리학원', ...request.value.variables }
  return body.replace(/#\{([^{}]+)}/g, (_, name: string) => sample[name] || `#{${name}}`)
})

async function submit() {
  if (sms.value ? !form.content.trim() : !form.templateId) return message.warning(sms.value ? '문자 내용을 입력하세요.' : '템플릿을 선택하세요.')
  if (sms.value && bytes.value > 2000) return message.warning('문자는 2,000byte(한글 약 1,000자)까지 보낼 수 있습니다.')
  const missing = manualVariables.value.filter((v) => !form.variables[v]?.trim())
  if (missing.length) return message.warning(`변수 값을 입력하세요: ${missing.join(', ')}`)
  sending.value = true
  try {
    const r = await send(request.value)
    message.success(form.reserve ? `${r.totalCount}명 예약 발송을 등록했습니다.` : `${r.totalCount}명에게 발송을 시작했습니다. 몇 초 안에 결과가 반영됩니다.`)
    router.push('/messages/history')
  } catch (e) {
    message.error((e as Error).message)
  } finally {
    sending.value = false
  }
}

// 템플릿 등록·수정·삭제 (대행사 콘솔에서 카카오 심사를 통과한 템플릿을 그대로 옮겨 적는다)
const tplOpen = ref(false)
const tplEditing = ref<AlimtalkTemplate | null>(null)
const tplSaving = ref(false)
const tplForm = reactive({ name: '', alimtalkTemplateCode: '', content: '' })
const manageOpen = ref(false)

function openTemplate(t?: AlimtalkTemplate | null) {
  tplEditing.value = t ?? null
  Object.assign(tplForm, t ? { name: t.name, alimtalkTemplateCode: t.alimtalkTemplateCode, content: t.content } : { name: '', alimtalkTemplateCode: '', content: '' })
  tplOpen.value = true
}

async function reloadTemplates(selectId?: string | null) {
  templates.value = await listTemplates()
  form.templateId = selectId && templates.value.some((t) => t.id === selectId) ? selectId : (templates.value[0]?.id ?? null)
}

async function saveTemplate() {
  if (!tplForm.name.trim() || !tplForm.alimtalkTemplateCode.trim() || !tplForm.content.trim()) return message.warning('이름, 템플릿 코드, 본문을 모두 입력하세요.')
  tplSaving.value = true
  try {
    if (tplEditing.value) {
      await updateTemplate(tplEditing.value.id, { ...tplForm })
      await reloadTemplates(tplEditing.value.id)
      message.success('템플릿을 수정했습니다. 대행사 콘솔의 승인 본문도 같은지 확인하세요.')
    } else {
      const t = await createTemplate({ ...tplForm })
      await reloadTemplates(t.id)
      message.success('템플릿을 등록했습니다.')
    }
    tplOpen.value = false
  } catch (e) {
    message.error((e as Error).message)
  } finally {
    tplSaving.value = false
  }
}

/** 템플릿 변수 목록 표시 (#{이름} 형식) */
const varText = (t: AlimtalkTemplate) => t.variables.map((v) => '#' + '{' + v + '}').join(' ')

async function removeTemplate(t: AlimtalkTemplate) {
  try {
    await deleteTemplate(t.id)
    await reloadTemplates(form.templateId === t.id ? null : form.templateId)
    message.success(`${t.name} 템플릿을 삭제했습니다.`)
  } catch (e) {
    // 발송 이력이 있는 템플릿은 서버가 거부한다 (이력의 내용 보존)
    message.error((e as Error).message)
  }
}
</script>

<template>
  <div class="layout">
    <section class="card rise compose">
      <div class="field">
        <label>발송 방식</label>
        <NRadioGroup v-model:value="form.channel">
          <NRadioButton value="SMS">문자</NRadioButton>
          <NRadioButton value="ALIMTALK">카카오 알림톡</NRadioButton>
        </NRadioGroup>
      </div>
      <NAlert v-if="sms" type="info" :bordered="false">
        문자는 내용을 직접 써서 보냅니다. 90byte(한글 45자)를 넘으면 LMS로 나갑니다. 정보성 안내만 보내세요(광고성 문자는 보낼 수 없습니다).
        <template v-if="est?.route === 'DEVICE'"><br /><b>학원 휴대폰</b>으로 보내며 메시지 포인트가 차감되지 않습니다.</template>
        <template v-else-if="est?.route === 'VENDOR'"><br />문자 대행사로 보내며 건당 메시지 포인트(SMS·LMS 단가)가 차감됩니다. 학원 휴대폰으로 보내려면 <a class="link" @click="router.push({ path: '/settings/notifications', query: { tab: 'sms-device' } })">알림 설정 &gt; 휴대폰 문자</a>를 설정하세요.</template>
      </NAlert>
      <NAlert v-else type="info" :bordered="false">
        알림톡은 <b>카카오 심사를 통과한 템플릿</b> 그대로만 보낼 수 있고 광고성 내용은 보낼 수 없습니다. 실패하면 문자로 대체 발송됩니다(운영사 설정).
      </NAlert>
      <div v-if="sms" class="field">
        <div class="between">
          <label>내용</label>
          <span class="muted small" :class="{ over: bytes > 2000 }">{{ bytes }} byte · {{ bytes > 90 ? 'LMS' : 'SMS' }}</span>
        </div>
        <NInput v-model:value="form.content" type="textarea" :rows="7" placeholder="[#{학원명}] 안내드립니다. #{학생명} 학생 보호자님, ..." />
        <span class="muted small">#{학생명}, #{학원명}은 받는 사람마다 자동으로 채워집니다. 다른 #{변수}를 쓰면 아래에서 값을 입력합니다.</span>
      </div>
      <div v-else class="field">
        <div class="between">
          <label>템플릿</label>
          <div class="tpl-actions">
            <NButton text type="primary" size="small" @click="openTemplate()"><Plus :size="14" /> 템플릿 등록</NButton>
            <NButton text size="small" :disabled="!templates.length" @click="manageOpen = true"><Settings2 :size="14" /> 템플릿 관리</NButton>
          </div>
        </div>
        <NEmpty v-if="!templates.length" description="등록된 템플릿이 없습니다. 대행사에서 승인받은 템플릿을 등록하세요." size="small" />
        <div v-else class="tpl-select">
          <NSelect v-model:value="form.templateId" :options="templates.map((t) => ({ label: `${t.name} (${t.alimtalkTemplateCode})`, value: t.id }))" />
          <NButton secondary :disabled="!template" title="선택한 템플릿 수정" @click="openTemplate(template)"><template #icon><Pencil :size="15" /></template>수정</NButton>
          <NPopconfirm v-if="template" @positive-click="removeTemplate(template)">
            <template #trigger><NButton secondary type="error" title="선택한 템플릿 삭제"><template #icon><Trash2 :size="15" /></template>삭제</NButton></template>
            {{ template.name }} 템플릿을 삭제할까요? 발송 이력이 있는 템플릿은 삭제할 수 없습니다.
          </NPopconfirm>
        </div>
      </div>
      <div v-if="manualVariables.length" class="field">
        <label>변수 값 (모든 수신자 공통)</label>
        <div class="vars">
          <NInput v-for="v in manualVariables" :key="v" v-model:value="form.variables[v]" :placeholder="`#{${v}}`" />
        </div>
        <span class="muted small">#{학생명}, #{학원명}은 받는 사람마다 자동으로 채워집니다.</span>
      </div>
      <div class="field">
        <label>받는 사람</label>
        <NRadioGroup v-model:value="form.scope">
          <NRadioButton value="ALL_GUARDIANS">전체 재원생 보호자</NRadioButton>
          <NRadioButton value="STUDENTS">학생 선택</NRadioButton>
          <NRadioButton value="PHONES">번호 직접 입력</NRadioButton>
        </NRadioGroup>
        <NSelect v-if="form.scope === 'STUDENTS'" v-model:value="form.studentIds" multiple filterable :options="students.map((s) => ({ label: `${s.name} (${s.grade || '-'}) · ${s.guardianName ?? '보호자 없음'}`, value: s.id }))" placeholder="학생 이름 검색" />
        <NInput v-if="form.scope === 'PHONES'" v-model:value="form.phonesText" type="textarea" :rows="3" placeholder="010-0000-0000 (줄바꿈·쉼표로 여러 명)" />
      </div>
      <div class="field">
        <label>발송 제목 (관리용, 선택)</label>
        <NInput v-model:value="form.title" :placeholder="sms ? '예: 11월 시간표 변경 안내' : (template?.name ?? '')" />
      </div>
      <div class="row">
        <NSwitch v-model:value="form.reserve" />
        <span>예약 발송</span>
        <NDatePicker v-if="form.reserve" v-model:value="form.at" type="datetime" size="small" />
      </div>
    </section>

    <aside class="side">
      <div class="phone rise">
        <div class="notch" />
        <div class="screen">
          <div class="chat-head"><Smartphone :size="14" /> {{ sms ? (bytes > 90 ? '문자 메시지 (LMS)' : '문자 메시지') : '카카오 알림톡' }}</div>
          <div class="bubble" :class="{ kakao: !sms }">
            <div v-if="!sms" class="kakao-title">{{ app.me?.tenant?.name ?? '학원' }}</div>
            <pre>{{ preview || (sms ? '내용을 입력하면 미리보기가 표시됩니다.' : '템플릿을 선택하면 미리보기가 표시됩니다.') }}</pre>
          </div>
        </div>
      </div>
      <section class="card rise est">
        <div class="between"><span class="muted">받는 사람</span><b>{{ est?.recipients ?? 0 }}명</b></div>
        <div v-if="est?.excluded" class="between"><span class="muted">제외 (연락처 없음·수신 거부)</span><span>{{ est.excluded }}명</span></div>
        <div class="between"><span class="muted"><Coins :size="13" /> 차감 포인트</span><b>{{ est?.points ?? 0 }}P<template v-if="est?.route === 'DEVICE'"> (학원 휴대폰)</template></b></div>
        <div class="between"><span class="muted">잔여 포인트</span><span>{{ (est?.balance ?? 0).toLocaleString('ko-KR') }}P</span></div>
        <NAlert v-if="est?.blockedReason === 'INSUFFICIENT_POINTS'" type="error" :bordered="false">포인트가 부족합니다. 운영사에 충전을 요청하세요.</NAlert>
        <NAlert v-if="est?.blockedReason === 'ALIMTALK_BLOCKED'" type="error" :bordered="false">학원 카카오톡 채널이 연결되지 않았고 공용 알림톡 사용이 허용되지 않았습니다. 운영사에 문의하세요.</NAlert>
        <NButton type="primary" size="large" block :loading="sending" :disabled="!est || !est.recipients || !!est.blockedReason" @click="submit">
          <template #icon><Send :size="16" /></template>{{ form.reserve ? '예약 등록' : '발송하기' }}
        </NButton>
      </section>
    </aside>

    <NModal v-model:show="tplOpen" preset="card" :title="tplEditing ? '알림톡 템플릿 수정' : '알림톡 템플릿 등록'" style="max-width: 560px">
      <NForm label-placement="top">
        <NFormItem label="이름 (학원 내부용)"><NInput v-model:value="tplForm.name" placeholder="예: 결석 안내" /></NFormItem>
        <NFormItem label="템플릿 코드 (대행사 콘솔의 코드)"><NInput v-model:value="tplForm.alimtalkTemplateCode" placeholder="예: ABSENT_01" /></NFormItem>
        <NFormItem label="본문 (승인받은 내용과 글자 하나까지 같아야 합니다)">
          <NInput v-model:value="tplForm.content" type="textarea" :rows="6" placeholder="[#{학원명}] #{학생명} 학생이 오늘 #{수업명} 수업에 출석하지 않았습니다." />
        </NFormItem>
      </NForm>
      <p class="muted small"><FileText :size="12" /> 변수는 #{이름} 형식입니다. #{학생명}, #{학원명}은 자동으로 채워집니다.</p>
      <template #footer>
        <div class="row" style="justify-content: flex-end">
          <NButton @click="tplOpen = false">취소</NButton>
          <NButton type="primary" :loading="tplSaving" @click="saveTemplate">{{ tplEditing ? '저장' : '등록' }}</NButton>
        </div>
      </template>
    </NModal>

    <NModal v-model:show="manageOpen" preset="card" title="알림톡 템플릿 관리" style="max-width: 680px">
      <NEmpty v-if="!templates.length" description="등록된 템플릿이 없습니다" />
      <div v-for="t in templates" :key="t.id" class="tpl-row">
        <div class="grow">
          <div class="tpl-title">
            <strong>{{ t.name }}</strong>
            <code>{{ t.alimtalkTemplateCode }}</code>
            <span v-if="t.id === form.templateId" class="muted small">· 선택됨</span>
          </div>
          <p class="tpl-content">{{ t.content }}</p>
          <div v-if="t.variables.length" class="muted small">변수: {{ varText(t) }}</div>
        </div>
        <div class="tpl-ops">
          <NButton size="small" secondary @click="form.templateId = t.id; manageOpen = false">선택</NButton>
          <NButton size="small" quaternary title="수정" @click="openTemplate(t)"><Pencil :size="15" /></NButton>
          <NPopconfirm @positive-click="removeTemplate(t)">
            <template #trigger><NButton size="small" quaternary type="error" title="삭제"><Trash2 :size="15" /></NButton></template>
            {{ t.name }} 템플릿을 삭제할까요? 발송 이력이 있으면 삭제할 수 없습니다.
          </NPopconfirm>
        </div>
      </div>
      <template #footer>
        <div class="manage-foot">
          <span class="muted small">
            자동으로 나가는 알림 문구는 따로 설정합니다:
            <a @click="router.push({ path: '/settings/notifications', query: { tab: 'checkin' } })">등하원 알림</a> ·
            <a @click="router.push({ path: '/settings/notifications', query: { tab: 'billing-messages' } })">수납 알림</a>
          </span>
          <NButton type="primary" size="small" @click="openTemplate()"><template #icon><Plus :size="14" /></template>새 템플릿</NButton>
        </div>
      </template>
    </NModal>
  </div>
</template>

<style scoped>
.tpl-actions {
  display: flex;
  gap: 14px;
}
.tpl-select {
  display: grid;
  grid-template-columns: 1fr auto auto;
  gap: 8px;
}
.tpl-row {
  display: flex;
  gap: 12px;
  padding: 12px 0;
  border-bottom: 1px solid var(--border);
}
.tpl-row .grow {
  flex: 1;
  min-width: 0;
}
.tpl-title {
  display: flex;
  align-items: center;
  gap: 8px;
}
.tpl-title code {
  font-size: 12px;
  padding: 1px 6px;
  border-radius: 6px;
  background: var(--surface-2);
}
.tpl-content {
  margin: 6px 0 4px;
  font-size: 13px;
  white-space: pre-wrap;
  color: var(--text-2);
}
.tpl-ops {
  display: flex;
  align-items: flex-start;
  gap: 2px;
}
.manage-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.manage-foot a {
  color: var(--brand);
  cursor: pointer;
  font-weight: 600;
}
.layout {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 340px;
  gap: 18px;
  align-items: start;
}
.compose {
  display: grid;
  gap: 16px;
}
.field {
  display: grid;
  gap: 8px;
}
.field label {
  font-size: 13px;
  font-weight: 600;
  color: var(--text-2);
}
.vars {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(180px, 1fr));
  gap: 8px;
}
.small {
  font-size: 12px;
}
.side {
  display: grid;
  gap: 16px;
  position: sticky;
  top: 80px;
}
.phone {
  position: relative;
  margin: 0 auto;
  width: 290px;
  height: 440px;
  border-radius: 40px;
  padding: 12px;
  background: linear-gradient(160deg, #2b2f45, #11131f);
  box-shadow: 0 30px 60px -30px rgba(0, 0, 0, 0.8);
}
.notch {
  position: absolute;
  top: 18px;
  left: 50%;
  transform: translateX(-50%);
  width: 90px;
  height: 22px;
  border-radius: 12px;
  background: #000;
}
.screen {
  height: 100%;
  border-radius: 30px;
  background: #b2c7da;
  padding: 50px 12px 12px;
  overflow: auto;
}
.chat-head {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  font-size: 12px;
  color: #334;
  margin-bottom: 10px;
}
.bubble {
  position: relative;
  background: #fff;
  color: #222;
  border-radius: 14px;
  padding: 12px;
  font-size: 12.5px;
}
.bubble.kakao {
  border-top: 26px solid #fee500;
}
.over {
  color: var(--critical-text, #e66767);
}
.link {
  color: var(--brand);
  cursor: pointer;
  font-weight: 600;
}
.kakao-title {
  position: absolute;
  top: -20px;
  left: 12px;
  font-weight: 800;
  font-size: 12px;
}
pre {
  margin: 0;
  white-space: pre-wrap;
  font-family: inherit;
  line-height: 1.55;
}
.est {
  display: grid;
  gap: 10px;
  font-size: 13.5px;
}
.est span {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}
@media (max-width: 1100px) {
  .layout {
    grid-template-columns: 1fr;
  }
  .side {
    position: static;
  }
}
</style>
