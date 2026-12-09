<script setup lang="ts">
import { ref } from 'vue'
import { Send } from '@lucide/vue'
import { api } from '../lib/site'

/** 메일 문의 (POST /api/v1/public/site/inquiries). 답변은 적어 준 메일로 */
const CATEGORIES = [
  { value: 'SUBSCRIPTION', label: '구독·도입' },
  { value: 'USAGE', label: '사용 방법' },
  { value: 'BILLING', label: '결제·요금' },
  { value: 'PARTNERSHIP', label: '제휴' },
  { value: 'ETC', label: '기타' },
]
const empty = () => ({ name: '', email: '', phone: '', academyName: '', category: 'SUBSCRIPTION', message: '', agreePrivacy: false, website: '' })
const form = ref(empty())
const busy = ref(false)
const error = ref('')
const done = ref(false)

function validate() {
  const f = form.value
  if (!f.name.trim()) return '이름을 입력하세요.'
  if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(f.email.trim())) return '답변 받을 메일 주소를 확인하세요.'
  if (f.phone.trim() && !/^0\d{1,2}-?\d{3,4}-?\d{4}$/.test(f.phone.trim())) return '연락처 형식을 확인하세요 (예: 010-1234-5678).'
  if (f.message.trim().length < 10) return '문의 내용을 10자 이상 적어 주세요.'
  if (!f.agreePrivacy) return '개인정보 수집·이용에 동의해 주세요.'
  return ''
}

async function submit() {
  error.value = validate()
  if (error.value) return
  busy.value = true
  try {
    const f = form.value
    await api('/public/site/inquiries', {
      method: 'POST',
      json: {
        name: f.name.trim(),
        email: f.email.trim(),
        phone: f.phone.trim() || null,
        academyName: f.academyName.trim() || null,
        category: f.category,
        message: f.message.trim(),
        agreePrivacy: true,
        website: f.website,
      },
    })
    done.value = true
    form.value = empty()
  } catch (e) {
    error.value = e instanceof Error ? e.message : '문의를 보내지 못했습니다.'
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <div v-if="done" class="done">
    <span class="check">✓</span>
    <h3>문의가 접수되었습니다</h3>
    <p>적어 주신 메일 주소로 답변드리겠습니다. 접수 확인 메일이 오지 않으면 스팸함도 확인해 주세요.</p>
    <button type="button" class="btn btn-ghost" @click="done = false">다른 문의 남기기</button>
  </div>
  <form v-else class="form-grid" novalidate @submit.prevent="submit">
    <div class="field">
      <label for="m-name">이름<span class="req">*</span></label>
      <input id="m-name" v-model="form.name" class="input" maxlength="50" autocomplete="name" />
    </div>
    <div class="field">
      <label for="m-email">메일 주소<span class="req">*</span></label>
      <input id="m-email" v-model="form.email" class="input" type="email" maxlength="120" autocomplete="email" />
    </div>
    <div class="field">
      <label for="m-phone">연락처</label>
      <input id="m-phone" v-model="form.phone" class="input" type="tel" maxlength="20" placeholder="010-1234-5678" autocomplete="tel" />
    </div>
    <div class="field">
      <label for="m-academy">학원 이름</label>
      <input id="m-academy" v-model="form.academyName" class="input" maxlength="100" autocomplete="organization" />
    </div>
    <div class="field full">
      <label for="m-cat">문의 유형<span class="req">*</span></label>
      <div class="cats" role="radiogroup" aria-label="문의 유형">
        <button v-for="c in CATEGORIES" :key="c.value" type="button" role="radio" :aria-checked="form.category === c.value" :class="{ on: form.category === c.value }" @click="form.category = c.value">{{ c.label }}</button>
      </div>
    </div>
    <div class="field full">
      <label for="m-msg">문의 내용<span class="req">*</span></label>
      <textarea id="m-msg" v-model="form.message" class="textarea" maxlength="4000" placeholder="학원 규모(학생 수), 궁금한 기능, 원하는 도입 시기 등을 적어 주시면 더 정확히 안내드립니다." />
      <small class="muted count">{{ form.message.length }} / 4000</small>
    </div>
    <div class="hp" aria-hidden="true">
      <label for="m-website">웹사이트</label>
      <input id="m-website" v-model="form.website" tabindex="-1" autocomplete="off" />
    </div>
    <div class="full privacy">
      <label class="check">
        <input v-model="form.agreePrivacy" type="checkbox" />
        <span><b>개인정보 수집·이용 동의 (필수)</b> — 수집 항목: 이름, 메일 주소, 연락처, 학원 이름 / 목적: 문의 답변 / 보유 기간: 처리 완료 후 1년. 동의하지 않으면 문의를 보낼 수 없습니다.</span>
      </label>
    </div>
    <p v-if="error" class="alert err full" role="alert">{{ error }}</p>
    <div class="full actions">
      <button class="btn btn-primary btn-lg" type="submit" :disabled="busy"><Send :size="18" /> {{ busy ? '보내는 중…' : '문의 보내기' }}</button>
    </div>
  </form>
</template>

<style scoped>
.cats {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.cats button {
  padding: 9px 16px;
  border-radius: 999px;
  border: 1px solid var(--border);
  background: var(--surface);
  font-weight: 700;
  font-size: 14px;
  cursor: pointer;
  color: var(--text-2);
}
.cats button.on {
  border-color: transparent;
  background: var(--grad);
  color: #fff;
}
.count {
  align-self: flex-end;
  font-size: 12px;
}
.privacy {
  padding: 14px 16px;
  border-radius: 14px;
  background: var(--surface-2);
}
.actions {
  display: flex;
  justify-content: flex-end;
}
.done {
  text-align: center;
  padding: 30px 10px;
}
.done .check {
  display: inline-grid;
  place-items: center;
  width: 60px;
  height: 60px;
  border-radius: 50%;
  background: var(--grad);
  color: #fff;
  font-size: 28px;
  font-weight: 900;
}
.done h3 {
  margin-top: 16px;
  font-size: 22px;
}
.done p {
  color: var(--text-2);
}
</style>
