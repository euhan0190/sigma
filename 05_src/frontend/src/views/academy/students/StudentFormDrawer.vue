<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { NAlert, NButton, NDatePicker, NDivider, NDrawer, NDrawerContent, NEmpty, NForm, NFormItem, NInput, NInputNumber, NRadioButton, NRadioGroup, NSelect, NSpin, useDialog, useMessage, type FormInst, type FormRules } from 'naive-ui'
import { ImagePlus, Plus, Trash2, X } from '@lucide/vue'
import PhotoCropModal from '@/components/PhotoCropModal.vue'
import StudentEnrollmentPanel from './StudentEnrollmentPanel.vue'
import StudentTuitionPanel from '@/views/academy/billing/StudentTuitionPanel.vue'
import { changeStudentStatus, checkStudentNo, createStudent, deleteStudentPhoto, getStudentEdit, getStudentPhoto, getStudentPii, listStudentClassOptions, saveStudentPhoto, STUDENT_LIMIT, updateStudent, type ClassOption, type StudentEdit, type StudentInput, type StudentPrefill, type TuitionDraft } from '@/api/academy'
import { db } from '@/api/mock/db'
import { GENDER, GRADES, GUARDIAN_RELATION, mapOptions, STUDENT_STATUS } from '@/utils/labels'
import type { StudentStatus } from '@/api/types'
import { isReal } from '@/api/client'
import { dayjs, won } from '@/utils/format'

/**
 * 학생 등록·수정 (FR-AC-010, 011, 060).
 * 등록할 때 수강료를 함께 넣는다: 반을 고르면 그 반에 배정되고 반 기본 수강료로 시작하며, 학생별로 금액·개별 할인을 바꿀 수 있다.
 * 수정할 때는 기본 정보·보호자를 고치고, 수강료는 아래 수강료 패널에서 바로 관리한다.
 */
const REAL = isReal('students')
const show = defineModel<boolean>('show', { required: true })
/** 값이 있으면 수정 모드 */
const props = defineProps<{ studentId?: string | null; prefill?: StudentPrefill | null }>()
const emit = defineEmits<{ created: [id: string]; saved: [] }>()
const message = useMessage()
const dialog = useDialog()
const formRef = ref<FormInst | null>(null)
const saving = ref(false)
const loading = ref(false)
const editing = computed(() => !!props.studentId)
const original = ref<StudentEdit | null>(null)
/** 수정할 때 불러온 연락처 원문 (권한이 없으면 null — 그때는 바꿀 때만 입력) */
const originalPhones = ref<{ phone: string; guardianPhone: string } | null>(null)

type Form = Omit<StudentInput, 'gender' | 'status' | 'enrolledOn'> & { gender: 'M' | 'F' | null; birth: number | null; status: StudentStatus; enrolled: number | null }
/** 등록상태 (공통코드 STUDENT_STATUS: 재원·휴원·퇴원) */
const statusOptions = computed(() => (Object.keys(STUDENT_STATUS) as StudentStatus[]).map((value) => ({ value, label: STUDENT_STATUS[value].label })))
const empty = (): Form => ({
  name: '',
  gender: 'M',
  birthDate: '',
  birth: null,
  schoolName: '',
  grade: '중1',
  phone: '',
  email: '',
  address: '',
  memo: '',
  guardianName: '',
  guardianPhone: '',
  guardianRelation: 'MOTHER',
  tuitions: [],
  studentNo: '',
  status: 'ENROLLED',
  enrolled: dayjs().startOf('day').valueOf(),
})
const form = ref<Form>(empty())
const classes = ref<ClassOption[]>([])

// ---------------------------------------------------------------------
// 사진: 고르면 2:3 영역을 조정하고 가로 최대 500px JPEG로 줄인다. 저장할 때 함께 올린다
// ---------------------------------------------------------------------
const photo = ref<string | null>(null)
const photoChanged = ref(false)
const photoInput = ref<HTMLInputElement | null>(null)
const cropFile = ref<File | null>(null)
const cropShow = ref(false)
function pickPhoto(e: Event) {
  const input = e.target as HTMLInputElement
  const file = input.files?.[0] ?? null
  input.value = ''
  if (!file) return
  cropFile.value = file
  cropShow.value = true
}
function onCropped(dataUrl: string) {
  photo.value = dataUrl
  photoChanged.value = true
}
function removePhotoImage() {
  photo.value = null
  photoChanged.value = true
}
async function uploadPhoto(id: string) {
  if (!photoChanged.value) return
  try {
    if (photo.value) await saveStudentPhoto(id, photo.value)
    else await deleteStudentPhoto(id)
  } catch (e) {
    message.warning(`사진을 저장하지 못했습니다: ${e instanceof Error ? e.message : ''}`)
  }
}

watch(show, async (v) => {
  if (!v) return
  form.value = empty()
  original.value = null
  photo.value = null
  photoChanged.value = false
  const p = props.studentId ? null : props.prefill
  if (p) Object.assign(form.value, { name: p.name, grade: p.grade || form.value.grade, schoolName: p.schoolName, guardianName: p.guardianName, memo: p.memo })
  classes.value = await listStudentClassOptions().catch(() => [])
  noState.value = null
  if (!props.studentId) {
    nextNo.value = (await checkStudentNo('').catch(() => null))?.next ?? ''
    return
  }
  loading.value = true
  try {
    const [s, pii] = await Promise.all([getStudentEdit(props.studentId), getStudentPii(props.studentId).catch(() => null)])
    original.value = s
    photo.value = s.hasPhoto ? await getStudentPhoto(props.studentId).catch(() => null) : null
    originalPhones.value = pii ? { phone: pii.phone ?? '', guardianPhone: pii.guardians[0]?.phone ?? '' } : null
    form.value = {
      ...empty(),
      name: s.name,
      gender: s.gender,
      grade: s.grade ?? '',
      schoolName: s.schoolName ?? '',
      memo: s.memo ?? '',
      // 연락처는 원문을 채운다. 원문 조회 권한이 없으면 비워 두고 새로 입력할 때만 바꾼다
      phone: originalPhones.value?.phone ?? '',
      email: s.email ?? '',
      address: s.address ?? '',
      status: s.status,
      enrolled: s.enrolledOn ? dayjs(s.enrolledOn).valueOf() : null,
      guardianName: s.guardian?.name ?? '',
      guardianRelation: s.guardian?.relation ?? 'MOTHER',
      guardianPhone: originalPhones.value?.guardianPhone ?? '',
    }
  } catch (e) {
    message.error(e instanceof Error ? e.message : '학생 정보를 불러오지 못했습니다.')
    show.value = false
  } finally {
    loading.value = false
  }
})

// ---------------------------------------------------------------------
// 학생 번호: 등록할 때만 직접 입력 (중복 확인). 비우면 자동으로 매긴다
// ---------------------------------------------------------------------
const nextNo = ref('')
const noState = ref<{ no: string; ok: boolean; text: string } | null>(null)
let noTimer: ReturnType<typeof setTimeout> | undefined
watch(
  () => form.value.studentNo,
  (v) => {
    clearTimeout(noTimer)
    const no = (v ?? '').trim()
    if (editing.value || !no) return (noState.value = null)
    if (!/^[0-9]{1,9}$/.test(no)) return (noState.value = { no, ok: false, text: '숫자 1~9자리로 입력하세요' })
    noTimer = setTimeout(async () => {
      const r = await checkStudentNo(no).catch(() => null)
      if (r && (form.value.studentNo ?? '').trim() === no) noState.value = { no, ok: r.available, text: r.available ? '사용할 수 있는 번호입니다' : '이미 사용 중인 번호입니다' }
    }, 300)
  },
)

const enrolled = computed(() => db.students.filter((s) => s.status === 'ENROLLED').length)

// ---------------------------------------------------------------------
// 수강료 (등록 시)
// ---------------------------------------------------------------------
const classOf = (id: string | null) => classes.value.find((c) => c.id === id)
const isFull = (c: ClassOption) => c.capacity !== null && c.enrolled >= c.capacity
const classOptions = computed(() =>
  classes.value
    // 예시 데이터는 반에 학년이 있어 같은 학년 반을 먼저 보여 준다
    .filter((c) => !c.grade || c.grade === form.value.grade)
    .map((c) => ({
      label: `${c.name} · 기본 ${won(c.tuition)}${c.capacity ? ` (${c.enrolled}/${c.capacity})` : ''}`,
      value: c.id,
      disabled: isFull(c) || form.value.tuitions.some((t) => t.classGroupId === c.id),
    })),
)
const pick = ref<string | null>(null)
function addClass(id: string | null) {
  const c = classOf(id)
  if (c) form.value.tuitions.push({ classGroupId: c.id, name: '', amount: c.tuition, discount: 0, discountReason: null })
  pick.value = null
}
function addOther() {
  form.value.tuitions.push({ classGroupId: null, name: form.value.tuitions.some((t) => !t.classGroupId) ? '' : '월 수강료', amount: 0, discount: 0, discountReason: null })
}
function removeLine(t: TuitionDraft) {
  form.value.tuitions.splice(form.value.tuitions.indexOf(t), 1)
}
const lineAmount = (t: TuitionDraft) => t.amount ?? classOf(t.classGroupId)?.tuition ?? 0
const tuitionTotal = computed(() => form.value.tuitions.reduce((s, t) => s + lineAmount(t) - t.discount, 0))

// 학년을 바꾸면 다른 학년 반은 뺀다 (예시 데이터만 학년 정보가 있음)
watch(
  () => form.value.grade,
  (grade) => {
    if (editing.value) return
    form.value.tuitions = form.value.tuitions.filter((t) => !t.classGroupId || !classOf(t.classGroupId)?.grade || classOf(t.classGroupId)?.grade === grade)
  },
)

function tuitionError(): string | null {
  for (const t of form.value.tuitions) {
    if (!t.classGroupId && !t.name.trim()) return '반 없이 추가한 수강료의 항목명을 입력하세요.'
    if (t.discount > lineAmount(t)) return '개별 할인은 수강료보다 클 수 없습니다.'
    if (t.discount > 0 && !t.discountReason?.trim()) return '개별 할인 사유를 입력하세요.'
  }
  return null
}

// ---------------------------------------------------------------------
// 저장
// ---------------------------------------------------------------------
const phoneRule = { pattern: /^01\d-?\d{3,4}-?\d{4}$/, message: '휴대폰 번호 형식이 아닙니다', trigger: 'blur' }
const rules = computed<FormRules>(() => ({
  name: { required: true, message: '이름을 입력하세요', trigger: 'blur' },
  guardianName: { required: true, message: '보호자 이름을 입력하세요', trigger: 'blur' },
  guardianPhone: editing.value || props.prefill ? { ...phoneRule, required: false } : [{ required: true, message: '보호자 연락처를 입력하세요', trigger: 'blur' }, phoneRule],
  phone: { ...phoneRule, required: false },
  email: { type: 'email', message: '메일 주소 형식이 아닙니다', trigger: 'blur' },
}))

async function submit() {
  try {
    await formRef.value?.validate()
  } catch {
    return
  }
  const f = form.value
  if (!editing.value && f.studentNo?.trim()) {
    const r = await checkStudentNo(f.studentNo.trim()).catch(() => null)
    if (!r?.available) return message.warning(`학생 번호 ${f.studentNo.trim()}은(는) 이미 사용 중이거나 올바르지 않습니다.`)
  }
  // 등록상태를 휴원·퇴원으로 바꾸면 수강 반·수강료가 오늘 자로 끝난다 → 한 번 더 확인
  const statusChanged = editing.value && original.value && f.status !== original.value.status
  if (statusChanged && f.status !== 'ENROLLED') {
    const ok = await new Promise<boolean>((resolve) =>
      dialog.warning({
        title: `${STUDENT_STATUS[f.status].label} 처리`,
        content: `등록상태를 '${STUDENT_STATUS[f.status].label}'(으)로 바꾸면 오늘 자로 수강 반 배정과 수강료가 끝나고 수업 일정에서 빠집니다. 계속할까요?`,
        positiveText: '바꾸기',
        negativeText: '취소',
        onPositiveClick: () => resolve(true),
        onNegativeClick: () => resolve(false),
        onClose: () => resolve(false),
      }),
    )
    if (!ok) return
  }
  saving.value = true
  try {
    if (editing.value) {
      await updateStudent(props.studentId!, {
        name: f.name,
        gender: f.gender,
        grade: f.grade,
        schoolName: f.schoolName,
        memo: f.memo,
        // 바뀐 연락처만 보낸다 (원문을 채운 경우 칸을 비우면 삭제)
        phone: removePhone.value ? '' : f.phone === (originalPhones.value?.phone ?? '') ? undefined : f.phone || (originalPhones.value ? '' : undefined),
        email: f.email,
        address: (f.address ?? '').trim(),
        enrolledOn: f.enrolled ? dayjs(f.enrolled).format('YYYY-MM-DD') : undefined,
        guardian: { name: f.guardianName, relation: f.guardianRelation, phone: f.guardianPhone && f.guardianPhone !== originalPhones.value?.guardianPhone ? f.guardianPhone : undefined },
      })
      await uploadPhoto(props.studentId!)
      if (statusChanged) await changeStudentStatus(props.studentId!, f.status, dayjs().format('YYYY-MM-DD'), '학생 정보 수정에서 등록상태 변경')
      message.success(`${f.name} 학생 정보를 수정했습니다.`)
      emit('saved')
    } else {
      const error = tuitionError()
      if (error) return message.warning(error)
      const created = await createStudent({
        ...f,
        tuitions: f.status === 'ENROLLED' ? f.tuitions : [],
        gender: f.gender ?? 'M',
        birthDate: f.birth ? dayjs(f.birth).format('YYYY-MM-DD') : '',
        enrolledOn: f.enrolled ? dayjs(f.enrolled).format('YYYY-MM-DD') : '',
        leadId: props.prefill?.leadId,
      })
      await uploadPhoto(created.id)
      message.success(`${created.name} 학생을 등록했습니다. (학생 번호 ${created.studentNo}${f.tuitions.length ? `, 수강료 ${f.tuitions.length}건` : ''})`)
      emit('created', created.id)
    }
    show.value = false
  } catch (e) {
    message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  } finally {
    saving.value = false
  }
}
const removePhone = ref(false)
// 반 배정이 바뀌면 수강료 목록도 다시 읽는다
const tuitionKey = ref(0)
function onEnrollmentChanged() {
  tuitionKey.value++
  emit('saved')
}
watch(show, () => (removePhone.value = false))
</script>

<template>
  <NDrawer v-model:show="show" :width="editing ? 600 : 560" placement="right">
    <NDrawerContent :title="editing ? `학생 정보 수정${original ? ` · ${original.studentNo}` : ''}` : prefill ? '상담 문의 → 학생 등록' : '학생 등록'" closable>
      <NAlert v-if="!editing && prefill" type="success" :bordered="false" class="mb">
        상담 문의 정보로 채웠습니다. 반·수강료를 정하고 등록하면 문의가 <b>등록 전환</b>되고 학생 관리로 이동합니다.
      </NAlert>
      <NSpin :show="loading">
        <NAlert v-if="!REAL && !editing && enrolled >= STUDENT_LIMIT * 0.9" type="warning" :bordered="false" class="mb">
          재원생 {{ enrolled }}명 / 한도 {{ STUDENT_LIMIT }}명 — 곧 요금제 한도에 도달합니다.
        </NAlert>
        <NForm ref="formRef" :model="form" :rules="rules" label-placement="top">
          <NFormItem label="사진">
            <div class="photo-row">
              <div class="photo" :class="{ empty: !photo }" role="button" tabindex="0" title="사진 선택" @click="photoInput?.click()" @keydown.enter="photoInput?.click()">
                <img v-if="photo" :src="photo" alt="학생 사진" />
                <ImagePlus v-else :size="22" />
              </div>
              <div class="photo-actions">
                <NButton size="small" secondary @click="photoInput?.click()"><template #icon><ImagePlus :size="15" /></template>{{ photo ? '사진 바꾸기' : '사진 선택' }}</NButton>
                <NButton v-if="photo" size="small" quaternary @click="removePhotoImage"><template #icon><Trash2 :size="15" /></template>삭제</NButton>
                <span class="muted small">고른 뒤 영역을 조정합니다 · 가로:세로 2:3, 가로 최대 500px로 자동 축소</span>
              </div>
              <input ref="photoInput" type="file" accept="image/*" hidden @change="pickPhoto" />
            </div>
          </NFormItem>
          <div class="two">
            <NFormItem
              label="학생 번호"
              :validation-status="!editing && noState ? (noState.ok ? 'success' : 'error') : undefined"
              :feedback="editing ? '등록한 뒤에는 바꿀 수 없습니다' : (noState?.text ?? '등하원 키패드 번호 · 비우면 자동')"
            >
              <NInput v-if="editing" :value="original?.studentNo ?? ''" disabled />
              <NInput v-else v-model:value="form.studentNo" :placeholder="nextNo ? `비우면 자동 (${nextNo})` : '비우면 자동'" maxlength="9" inputmode="numeric" />
            </NFormItem>
            <NFormItem label="이름" path="name"><NInput v-model:value="form.name" placeholder="홍길동" /></NFormItem>
            <NFormItem label="등록일자"><NDatePicker v-model:value="form.enrolled" type="date" style="width: 100%" /></NFormItem>
            <NFormItem label="등록상태" :feedback="form.status === 'ENROLLED' ? '재원생만 수업 일정·출결에 반영됩니다' : '수업 일정·출결에 반영되지 않습니다'">
              <NSelect v-model:value="form.status" :options="statusOptions" />
            </NFormItem>
            <NFormItem label="성별">
              <NRadioGroup v-model:value="form.gender">
                <NRadioButton v-for="(label, value) in GENDER" :key="value" :value="value">{{ label }}</NRadioButton>
              </NRadioGroup>
            </NFormItem>
            <NFormItem label="학년"><NSelect v-model:value="form.grade" :options="GRADES" /></NFormItem>
            <NFormItem label="학교"><NInput v-model:value="form.schoolName" placeholder="대명중" /></NFormItem>
            <NFormItem v-if="!editing" label="생년월일"><NDatePicker v-model:value="form.birth" type="date" clearable style="width: 100%" /></NFormItem>
            <NFormItem label="학생 연락처" path="phone" :class="{ full: editing }">
              <NInput v-model:value="form.phone" :placeholder="editing && !originalPhones && original?.phone ? `${original.phone} (바꿀 때만 입력)` : '선택'" :disabled="removePhone" />
            </NFormItem>
          </div>
          <div class="two">
            <NFormItem label="이메일" path="email" class="full">
              <NInput v-model:value="form.email" placeholder="선택 · 안내 메일을 받을 주소" />
            </NFormItem>
            <NFormItem label="주소" class="full">
              <NInput v-model:value="form.address" placeholder="선택 · 예: 서울시 강남구 대치동 123-4 101동 202호" :maxlength="200" />
            </NFormItem>
          </div>
          <p v-if="editing && original?.phone" class="muted small phone-note">
            <a @click="removePhone = !removePhone">{{ removePhone ? '연락처 삭제 취소' : '학생 연락처 삭제' }}</a>
          </p>
          <NDivider title-placement="left">보호자</NDivider>
          <div class="two">
            <NFormItem label="보호자 이름" path="guardianName"><NInput v-model:value="form.guardianName" /></NFormItem>
            <NFormItem label="관계">
              <NSelect v-model:value="form.guardianRelation" :options="mapOptions(GUARDIAN_RELATION)" />
            </NFormItem>
            <NFormItem label="보호자 연락처" path="guardianPhone" class="full">
              <NInput
                v-model:value="form.guardianPhone"
                :placeholder="editing ? (originalPhones ? '010-0000-0000' : `${original?.guardian?.phone ?? ''} (바꿀 때만 입력)`) : prefill ? `비우면 상담 문의 번호(${prefill.phoneMasked}) 사용` : '010-0000-0000 · 청구서·알림 수신'"
              />
            </NFormItem>
          </div>

          <template v-if="!editing && form.status === 'ENROLLED'">
            <NDivider title-placement="left">수강 반·수강료</NDivider>
            <div class="add-row">
              <NSelect v-model:value="pick" :options="classOptions" filterable placeholder="반 추가 (기본 수강료로 시작)" :disabled="!classes.length" @update:value="addClass" />
              <NButton secondary @click="addOther"><template #icon><Plus :size="15" /></template>반 없이 추가</NButton>
            </div>
            <p class="muted small">반을 지정하지 않아도 '반 없이 추가'로 월 수강료·특강·교재비를 넣을 수 있습니다.<template v-if="!classes.length"> (등록된 반이 없습니다)</template></p>
            <NEmpty v-if="!form.tuitions.length" size="small" description="수강료 없이 등록하면 월 일괄 청구에서 빠집니다. 나중에 학생 수정·교육비 관리에서 추가할 수 있습니다." class="t-empty" />
            <div v-else class="tuitions">
              <div class="t-head muted small"><span>항목</span><span>월 수강료</span><span>개별 할인</span><span /></div>
              <div v-for="(t, i) in form.tuitions" :key="i" class="t-row">
                <div class="t-name">
                  <template v-if="t.classGroupId">
                    <strong>{{ classOf(t.classGroupId)?.name }}</strong>
                    <span class="muted small">반 배정 · 기본 {{ won(classOf(t.classGroupId)?.tuition ?? 0) }}</span>
                  </template>
                  <NInput v-else v-model:value="t.name" size="small" placeholder="예: 월 수강료, 주말 특강, 교재비" />
                </div>
                <NInputNumber :value="t.amount ?? undefined" :step="10000" :min="0" size="small" @update:value="(v: number | null) => (t.amount = v ?? 0)"><template #suffix>원</template></NInputNumber>
                <NInputNumber v-model:value="t.discount" :step="10000" :min="0" :max="lineAmount(t)" size="small"><template #suffix>원</template></NInputNumber>
                <NButton quaternary size="small" title="빼기" @click="removeLine(t)"><X :size="15" /></NButton>
                <NInput v-if="t.discount > 0" :value="t.discountReason ?? ''" size="small" placeholder="할인 사유 (필수)" class="t-reason" @update:value="(v: string) => (t.discountReason = v)" />
              </div>
              <div class="t-total">월 청구 기준액 <b>{{ won(tuitionTotal) }}</b> <span class="muted small">(자동 할인 별도 · {{ dayjs().format('M') }}월부터 청구)</span></div>
            </div>
          </template>

          <NFormItem label="메모"><NInput v-model:value="form.memo" type="textarea" :rows="2" /></NFormItem>
        </NForm>

        <template v-if="editing && studentId">
          <NDivider title-placement="left">수강 반</NDivider>
          <StudentEnrollmentPanel :student-id="studentId" @changed="onEnrollmentChanged" />
          <NDivider title-placement="left">수강료</NDivider>
          <StudentTuitionPanel :key="tuitionKey" :student-id="studentId" @changed="emit('saved')" />
        </template>
      </NSpin>
      <template #footer>
        <NButton @click="show = false">{{ editing ? '닫기' : '취소' }}</NButton>
        <NButton type="primary" :loading="saving" :disabled="loading" style="margin-left: 8px" @click="submit">{{ editing ? '정보 저장' : '등록' }}</NButton>
      </template>
      <PhotoCropModal v-model:show="cropShow" :file="cropFile" title="학생 사진 영역 조정" @done="onCropped" />
    </NDrawerContent>
  </NDrawer>
</template>

<style scoped>
.two {
  display: grid;
  grid-template-columns: 1fr 1fr;
  column-gap: 14px;
}
.full {
  grid-column: span 2;
}
.mb {
  margin-bottom: 14px;
}
.phone-note {
  margin: -14px 0 8px;
}
.phone-note a {
  color: var(--critical-text);
  cursor: pointer;
}
.add-row {
  display: grid;
  grid-template-columns: 1fr auto;
  gap: 8px;
  margin-bottom: 8px;
}
.t-empty {
  margin: 10px 0 18px;
}
.tuitions {
  margin: 4px 0 18px;
  padding: 12px;
  border: 1px solid var(--border);
  border-radius: 12px;
}
.t-head,
.t-row {
  display: grid;
  grid-template-columns: 1fr 140px 130px 32px;
  gap: 8px;
  align-items: center;
}
.t-head {
  margin-bottom: 4px;
}
.t-row {
  margin-top: 8px;
}
.t-name {
  display: flex;
  flex-direction: column;
  min-width: 0;
}
.t-reason {
  grid-column: 2 / span 2;
}
.t-total {
  text-align: right;
  margin-top: 12px;
  font-size: 13px;
}
.t-total b {
  font-size: 16px;
  margin: 0 4px;
}
.small {
  font-size: 12px;
}
.photo-row {
  display: flex;
  gap: 14px;
  align-items: center;
}
.photo {
  width: 80px;
  height: 120px;
  flex: none;
  border-radius: 10px;
  overflow: hidden;
  display: grid;
  place-items: center;
  cursor: pointer;
  background: var(--surface-2);
  border: 1px solid var(--border);
  color: var(--text-3);
}
.photo.empty {
  border-style: dashed;
}
.photo img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}
.photo-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  align-items: center;
}
.photo-actions .muted {
  flex-basis: 100%;
}
</style>
