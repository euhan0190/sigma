<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ArrowRight, Check, Minus, Wand2 } from '@lucide/vue'
import DeviceShot from '../components/DeviceShot.vue'
import { LINKS, won } from '../lib/site'
import { aiText, FEATURE_LABEL, FEATURE_ORDER, featureText, loadPlans, type PublicPlan } from '../lib/plans'

const plans = ref<PublicPlan[] | null>(null)
const error = ref(false)
const yearly = ref(false)

onMounted(async () => {
  try {
    plans.value = await loadPlans()
  } catch {
    error.value = true
  }
})

const recommended = computed(() => (plans.value && plans.value.length >= 3 ? plans.value[1]!.code : null))
const price = (p: PublicPlan) => (yearly.value ? p.yearlyPrice : p.monthlyPrice)
/** 연간 결제 시 월 환산 금액과 할인 개월 수 */
const perMonth = (p: PublicPlan) => Math.round(p.yearlyPrice / 12)
const savedMonths = (p: PublicPlan) => (p.monthlyPrice > 0 ? Math.round((p.monthlyPrice * 12 - p.yearlyPrice) / p.monthlyPrice) : 0)
const feature = (p: PublicPlan, code: string) => p.features.find((f) => f.code === code)
const codes = computed(() => FEATURE_ORDER.filter((c) => plans.value?.some((p) => feature(p, c))))

function cell(p: PublicPlan, code: string) {
  const f = feature(p, code)
  if (!f || !f.enabled) return null
  const meta = FEATURE_LABEL[code]
  if (meta?.unit) return f.limit == null ? '무제한' : `${f.limit.toLocaleString('ko-KR')}${meta.unit}`
  return true
}

const steps = [
  { title: '학원 개설', desc: '무료 체험 시작 → 이메일 인증 → 학원 이름·원장 계정 입력. 바로 학원관리 화면이 열립니다.' },
  { title: '14일 체험', desc: '체험은 Standard 요금제 기능으로 시작합니다. 카드 등록은 필요 없고, 체험 중에는 요금제를 바꿔도 결제되지 않습니다.' },
  { title: '학생·반 등록', desc: '학생 엑셀 업로드, 반·시간표 만들기, 학부모 포털 초대로 실제 운영을 시작합니다.' },
  { title: '요금제 선택', desc: '학원 설정 › 구독·결제에서 사용량(재원생·직원 계정)을 보고 요금제를 고릅니다.' },
]

const faqs = [
  { q: '요금제는 언제든 바꿀 수 있나요?', a: '학원 설정 › 구독·결제의 요금제 비교에서 바꿉니다. 체험 중에는 바로 바뀌고, 구독 중에는 다음 결제일부터 적용됩니다. 새 요금제의 한도(재원생 수 등)를 넘으면 바꿀 수 없습니다.' },
  { q: '결제는 어떻게 하나요?', a: '온라인 결제 수단 등록은 준비 중입니다. 지금은 고객지원(메일 문의·채팅)으로 결제 방법을 안내해 드립니다.' },
  { q: '가격에 부가세가 포함되어 있나요?', a: '표시된 금액은 부가세(VAT) 별도입니다.' },
  { q: '문자·알림톡 비용은 따로인가요?', a: '네. 문자·알림톡은 메시지 포인트를 차감하는 방식이며, 포인트는 구독·결제 화면에서 확인하고 충전을 요청합니다.' },
  { q: 'AI 문제 생성 비용은요?', a: '학원 설정 › AI 연동에 학원이 발급한 API 키를 등록하면 그 공급자에 직접 비용을 냅니다(요금제 사용량에서 빠짐). 학원 키가 없으면 요금제에 포함된 공용 AI 사용량 안에서 쓰고, 초과분은 요금제 정책에 따릅니다.' },
]
</script>

<template>
  <section class="p-hero">
    <div class="mesh" aria-hidden="true"><i></i><i></i><i></i></div>
    <div class="container center">
      <span class="eyebrow" v-reveal>요금·구독</span>
      <h1 v-reveal="60">학원 규모에 맞는 <span class="grad-text">합리적인 요금제</span></h1>
      <p class="lead" v-reveal="120">모든 요금제는 14일 무료 체험으로 시작합니다. 학원이 커지면 언제든 올리세요.</p>
      <div class="toggle" role="group" aria-label="결제 주기" v-reveal="160">
        <button type="button" :class="{ on: !yearly }" @click="yearly = false">월간</button>
        <button type="button" :class="{ on: yearly }" @click="yearly = true">연간 <small>할인</small></button>
      </div>
    </div>
  </section>

  <section class="container plans-wrap">
    <div v-if="plans?.length" class="plans">
      <article v-for="(p, i) in plans" :key="p.code" class="plan" :class="{ rec: p.code === recommended }" v-reveal="i * 80">
        <span v-if="p.code === recommended" class="tag">추천</span>
        <h2>{{ p.name }}</h2>
        <div class="price">
          <strong>{{ won(price(p)) }}</strong>
          <span>/{{ yearly ? '년' : '월' }}</span>
        </div>
        <p class="sub">
          <template v-if="yearly">월 {{ won(perMonth(p)) }} 꼴<span v-if="savedMonths(p) > 0"> · {{ savedMonths(p) }}개월 할인</span></template>
          <template v-else>부가세 별도</template>
        </p>
        <a :href="LINKS.signup" class="btn" :class="p.code === recommended ? 'btn-primary' : 'btn-ghost'">14일 무료 체험</a>
        <ul>
          <template v-for="code in FEATURE_ORDER" :key="code">
            <li v-for="f in p.features.filter((x) => x.code === code)" :key="f.code" :class="{ off: !f.enabled }">
              <Check v-if="f.enabled" :size="17" /><Minus v-else :size="17" /> {{ featureText(f) }}
            </li>
          </template>
          <li :class="{ off: !p.ai?.enabled }"><Wand2 :size="17" /> {{ aiText(p.ai) }}</li>
        </ul>
      </article>
    </div>
    <div v-else-if="error" class="fallback card">
      <h2>요금제 정보를 불러오지 못했습니다</h2>
      <p>잠시 후 새로고침해 주세요. 요금 문의는 고객지원으로 남겨 주시면 안내해 드립니다.</p>
      <a :href="LINKS.support" class="btn btn-primary">고객지원</a>
    </div>
    <div v-else class="fallback"><p class="muted">요금제를 불러오는 중…</p></div>
  </section>

  <!-- 기능 비교 -->
  <section v-if="plans?.length" class="section tight">
    <div class="container">
      <div class="section-head">
        <span class="eyebrow" v-reveal>기능 비교</span>
        <h2 v-reveal="60">요금제별로 무엇이 다른가요?</h2>
      </div>
      <div class="table card" v-reveal>
        <table>
          <thead>
            <tr>
              <th scope="col">기능</th>
              <th v-for="p in plans" :key="p.code" scope="col" :class="{ rec: p.code === recommended }">{{ p.name }}</th>
            </tr>
          </thead>
          <tbody>
            <tr>
              <th scope="row">학생·수업·출결 체크·수납·문자/알림톡·공지·학부모 앱</th>
              <td v-for="p in plans" :key="p.code"><Check :size="18" class="yes" /></td>
            </tr>
            <tr v-for="code in codes" :key="code">
              <th scope="row">
                {{ FEATURE_LABEL[code]?.label ?? code }}
                <small>{{ FEATURE_LABEL[code]?.desc }}</small>
              </th>
              <td v-for="p in plans" :key="p.code">
                <template v-if="cell(p, code) === null"><Minus :size="18" class="no" /></template>
                <template v-else-if="cell(p, code) === true"><Check :size="18" class="yes" /></template>
                <template v-else>{{ cell(p, code) }}</template>
              </td>
            </tr>
            <tr>
              <th scope="row">AI 문제 생성 (운영사 공용 AI)<small>학원 키를 등록하면 요금제와 상관없이 학원 키로 사용</small></th>
              <td v-for="p in plans" :key="p.code" class="ai-cell">{{ aiText(p.ai) }}</td>
            </tr>
          </tbody>
        </table>
      </div>
      <p class="muted small center note">표시 금액은 부가세 별도입니다. 문자·알림톡은 메시지 포인트로 별도 차감됩니다.</p>
    </div>
  </section>

  <!-- 구독 방법 -->
  <section class="section dark-band">
    <div class="container howto">
      <div>
        <span class="eyebrow light" v-reveal>구독 방법</span>
        <h2 v-reveal="60">가입부터 요금제 선택까지 4단계</h2>
        <ol class="steps">
          <li v-for="(s, i) in steps" :key="s.title" v-reveal="i * 70">
            <span class="no">{{ i + 1 }}</span>
            <div>
              <h3>{{ s.title }}</h3>
              <p>{{ s.desc }}</p>
            </div>
          </li>
        </ol>
        <a :href="LINKS.signup" class="btn btn-white btn-lg" v-reveal>지금 학원 개설하기 <ArrowRight :size="18" /></a>
      </div>
      <div class="howto-shot" v-reveal="120">
        <DeviceShot name="subscription" url="학원 설정 › 구독·결제" alt="구독·결제 화면" />
        <p class="cap">학원 설정 › 구독·결제 — 현재 요금제, 재원생·직원 계정 사용량, 메시지 포인트, 요금제 비교</p>
      </div>
    </div>
  </section>

  <section class="section">
    <div class="container narrow">
      <div class="section-head">
        <span class="eyebrow" v-reveal>자주 묻는 질문</span>
        <h2 v-reveal="60">요금·결제 FAQ</h2>
      </div>
      <dl class="faq">
        <div v-for="(f, i) in faqs" :key="f.q" class="card" v-reveal="i * 40">
          <dt>{{ f.q }}</dt>
          <dd>{{ f.a }}</dd>
        </div>
      </dl>
      <p class="center"><a :href="LINKS.support" class="btn btn-ghost">요금 문의하기 <ArrowRight :size="16" /></a></p>
    </div>
  </section>
</template>

<style scoped>
.p-hero {
  position: relative;
  padding: calc(var(--nav-h) + 70px) 0 40px;
  overflow: hidden;
}
.p-hero .container {
  position: relative;
  z-index: 1;
}
.center {
  text-align: center;
}
.p-hero h1 {
  margin-top: 18px;
  font-size: clamp(34px, 4.8vw, 56px);
  font-weight: 900;
}
.lead {
  color: var(--text-2);
  font-size: 18px;
  margin: 16px auto 0;
  max-width: 620px;
}
.toggle {
  display: inline-flex;
  margin-top: 30px;
  padding: 5px;
  border-radius: 999px;
  background: var(--surface);
  border: 1px solid var(--border);
  box-shadow: var(--shadow-sm);
}
.toggle button {
  border: 0;
  background: none;
  padding: 10px 22px;
  border-radius: 999px;
  font-weight: 700;
  cursor: pointer;
  color: var(--text-2);
}
.toggle button.on {
  background: var(--grad);
  color: #fff;
}
.toggle small {
  margin-left: 4px;
  padding: 1px 6px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.25);
  font-size: 11px;
}
.plans-wrap {
  position: relative;
  z-index: 1;
  padding-bottom: 40px;
}
.plans {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(280px, 1fr));
  gap: 20px;
  align-items: stretch;
}
.plan {
  position: relative;
  display: flex;
  flex-direction: column;
  padding: 34px 30px;
  border-radius: 28px;
  background: var(--surface);
  border: 1px solid var(--border);
  box-shadow: var(--shadow-sm);
}
.plan.rec {
  border: 2px solid transparent;
  background:
    linear-gradient(var(--surface), var(--surface)) padding-box,
    var(--grad) border-box;
  box-shadow: var(--shadow-lg);
  transform: translateY(-8px);
}
.tag {
  position: absolute;
  top: -13px;
  left: 30px;
  padding: 4px 14px;
  border-radius: 999px;
  background: var(--grad);
  color: #fff;
  font-size: 12px;
  font-weight: 800;
}
.plan h2 {
  font-size: 22px;
}
.price {
  margin-top: 14px;
}
.price strong {
  font-size: 40px;
  font-weight: 900;
  letter-spacing: -0.04em;
}
.price span {
  color: var(--muted);
  margin-left: 2px;
}
.sub {
  margin: 4px 0 20px;
  color: var(--muted);
  font-size: 14px;
  min-height: 22px;
}
.plan .btn {
  width: 100%;
}
.plan ul {
  list-style: none;
  padding: 0;
  margin: 24px 0 0;
  display: grid;
  gap: 11px;
  font-size: 15px;
}
.plan li {
  display: flex;
  gap: 9px;
}
.plan li svg {
  flex: none;
  margin-top: 3px;
  color: var(--green);
}
.plan li.off {
  color: var(--muted);
}
.plan li.off svg {
  color: var(--muted);
}
.fallback {
  max-width: 560px;
  margin: 0 auto;
  padding: 34px;
  text-align: center;
}
.fallback p {
  color: var(--text-2);
}
.table {
  overflow-x: auto;
  padding: 6px;
}
table {
  width: 100%;
  border-collapse: collapse;
  min-width: 640px;
}
th,
td {
  padding: 16px 18px;
  text-align: center;
  border-bottom: 1px solid var(--border);
  font-size: 15px;
}
thead th {
  font-size: 16px;
}
thead th.rec {
  color: var(--brand);
}
tbody th {
  text-align: left;
  font-weight: 700;
}
tbody th small {
  display: block;
  font-weight: 500;
  color: var(--muted);
  font-size: 13px;
}
tbody tr:last-child th,
tbody tr:last-child td {
  border-bottom: 0;
}
.yes {
  color: var(--green);
}
.no {
  color: var(--muted);
}
.ai-cell {
  font-size: 13.5px;
  color: var(--text-2);
}
.note {
  margin-top: 16px;
}
.howto {
  display: grid;
  grid-template-columns: 1fr 1.1fr;
  gap: 48px;
  align-items: center;
}
.howto h2 {
  margin-top: 14px;
  font-size: clamp(28px, 3.6vw, 40px);
}
.eyebrow.light {
  background: rgba(255, 255, 255, 0.1);
  color: #cfc8ff;
}
.steps {
  list-style: none;
  padding: 0;
  margin: 28px 0 32px;
  display: grid;
  gap: 18px;
}
.steps li {
  display: flex;
  gap: 16px;
}
.no {
  flex: none;
  display: grid;
  place-items: center;
  width: 38px;
  height: 38px;
  border-radius: 12px;
  background: var(--grad);
  color: #fff;
  font-weight: 800;
}
.steps h3 {
  font-size: 18px;
}
.steps p {
  margin: 4px 0 0;
  color: var(--text-2);
  font-size: 15px;
}
.cap {
  margin-top: 12px;
  color: var(--text-2);
  font-size: 13px;
  text-align: center;
}
.narrow {
  max-width: 860px;
}
.faq {
  display: grid;
  gap: 12px;
  margin: 0 0 28px;
}
.faq > div {
  padding: 22px 24px;
}
.faq dt {
  font-weight: 800;
  font-size: 17px;
}
.faq dd {
  margin: 8px 0 0;
  color: var(--text-2);
}
@media (max-width: 900px) {
  .howto {
    grid-template-columns: 1fr;
  }
  .plan.rec {
    transform: none;
  }
}
</style>
