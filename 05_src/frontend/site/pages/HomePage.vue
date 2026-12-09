<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import {
  ArrowRight,
  BarChart3,
  Bell,
  BookOpenCheck,
  CalendarClock,
  Check,
  ChevronDown,
  ClipboardCheck,
  FileText,
  Headset,
  Layers,
  Mail,
  MessageCircle,
  MessagesSquare,
  Receipt,
  School,
  Smartphone,
  Sparkles,
  UserPlus,
  Users,
  Wand2,
} from '@lucide/vue'
import DeviceShot from '../components/DeviceShot.vue'
import { LINKS, shot, won } from '../lib/site'
import { aiText, featureText, FEATURE_ORDER, loadPlans, type PublicPlan } from '../lib/plans'

// ---------- 사용자별 소개 탭 ----------
const audiences = [
  {
    key: 'director',
    label: '원장·직원',
    icon: School,
    title: '학원 운영을 한 화면에서',
    desc: '대시보드에서 오늘 수업·출결·미납·상담 일정을 한눈에 보고, 학생 등록부터 청구·수납, 학부모 소통까지 이어서 처리합니다.',
    points: ['학생·보호자·수강료를 한 번에 등록 (엑셀 업로드 지원)', '상담 문의를 칸반으로 관리하고 클릭 한 번에 학생 등록 전환', '월 일괄 청구 → 결제 안내 → 미납 독촉까지 자동화', '역할(원장·실장·행정·강사)별 권한 설정'],
    shot: 'dashboard',
    kind: 'browser' as const,
    link: LINKS.director,
  },
  {
    key: 'parent',
    label: '학부모',
    icon: Smartphone,
    title: '아이의 학원 생활을 손안에',
    desc: '초대 링크 한 번으로 가입하면 시간표·출결·수납·학습지·공지를 휴대폰에서 바로 확인하고, 클리닉을 30분 단위로 신청하거나 선생님께 요청사항을 남길 수 있습니다.',
    points: ['오늘 수업·다음 수업·남은 과제를 홈에서 한눈에', '받은 학습지를 풀고 사진으로 풀이 제출', '선생님 답변·새 학습지·공지·미납을 알림으로', '자녀가 여럿이면 탭 한 번으로 전환'],
    shot: 'portal-home',
    kind: 'phone' as const,
    link: LINKS.parent,
  },
  {
    key: 'attendance',
    label: '출결·등하원',
    icon: ClipboardCheck,
    title: '번호만 누르면 등원·하원 끝',
    desc: '학원 입구 태블릿에 출결 등록 앱을 띄워 두면 학생이 번호를 눌러 등원·하원을 기록하고, 보호자에게 바로 알림이 갑니다.',
    points: ['키오스크용 큰 숫자 키패드', '수업 출결(출석·지각·조퇴)에 자동 반영', '등하원 현황을 실시간으로 확인하고 직접 처리', '수업별 출결 체크와 8주 출결 현황'],
    shot: 'checkin',
    kind: 'tablet' as const,
    link: LINKS.attendance,
  },
]
const tab = ref(0)
const current = computed(() => audiences[tab.value]!)

// ---------- 기능 한눈에 ----------
const features = [
  { icon: Users, title: '학생 관리', desc: '재원·휴원·퇴원 상태, 보호자, 수강 반, 수강료, 상담 기록까지 학생 한 명의 모든 것을 한 화면에.', big: true, shot: 'student-detail' },
  { icon: MessagesSquare, title: '상담·입학', desc: '문의 → 상담 예약 → 상담 완료 → 등록 전환. 입학 전환 퍼널로 전환율까지.' },
  { icon: Layers, title: '수업·시간표', desc: '반을 만들거나 학생별로 본수업·클리닉 시간을 지정하면 주간 시간표와 수업 회차가 자동으로.' },
  { icon: ClipboardCheck, title: '출결·등하원', desc: '수업별 출결 체크, 키오스크 등하원, 결석 시 보호자 자동 알림.' },
  { icon: Wand2, title: 'AI 문제 생성', desc: '교과과정이나 교재 파일로 문항을 만들고, 학부모 앱으로 보내 자동 채점.', big: true, shot: 'worksheet-generate', accent: true },
  { icon: Receipt, title: '수납 관리', desc: '월 일괄 청구, 결제 안내, 미납 독촉, 수납 내역을 한 흐름으로.' },
  { icon: Bell, title: '소통', desc: '문자·알림톡 발송, 공지사항, 학부모 요청/상담 이력 관리.' },
  { icon: BarChart3, title: '통계·리포트', desc: '매출·학생·운영 지표를 차트와 표로.' },
]

// ---------- AI 흐름 ----------
const aiSteps = [
  { icon: BookOpenCheck, title: '교과과정·자료 선택', desc: '과목·학년의 단원을 고르거나 PDF·이미지·텍스트 교재를 첨부' },
  { icon: Sparkles, title: 'AI가 문항 생성', desc: '문항 수(1~30)·난이도·유형(객관식·단답형·서술형)대로 정답·해설까지' },
  { icon: Smartphone, title: '학생에게 보내기', desc: '글자 답안 또는 사진 풀이 방식으로 학부모 앱에 전송' },
  { icon: Check, title: '자동 채점·피드백', desc: '객관식·단답형은 제출 즉시 채점, 서술형·사진은 선생님이 채점' },
]

// ---------- 도입 절차 ----------
const onboarding = [
  { title: '학원 개설', desc: '이메일 인증 후 학원 정보와 원장 계정을 만들면 바로 시작합니다.' },
  { title: '14일 무료 체험', desc: '체험 기간 동안 모든 기능을 써 보며 학원에 맞는지 확인하세요.' },
  { title: '학생·반 등록', desc: '엑셀 업로드로 학생을 한 번에, 반과 시간표를 만들고 학부모를 초대합니다.' },
  { title: '요금제 선택', desc: '학원 설정 › 구독·결제에서 학원 규모에 맞는 요금제를 고릅니다.' },
]

// ---------- 요금제 요약 ----------
const plans = ref<PublicPlan[] | null>(null)
const planError = ref(false)
onMounted(async () => {
  try {
    plans.value = await loadPlans()
  } catch {
    planError.value = true
  }
})
const highlight = (_p: PublicPlan, i: number, all: PublicPlan[]) => all.length >= 3 && i === 1

// ---------- 자주 묻는 질문 ----------
const faqs = [
  { q: '설치가 필요한가요?', a: '설치 없이 웹 브라우저에서 바로 씁니다. PC·태블릿·휴대폰 모두 지원하고, 출결 등록 앱은 태블릿 홈 화면에 앱처럼 추가할 수 있습니다.' },
  { q: '무료 체험 후 자동으로 결제되나요?', a: '아니요. 체험은 14일이며 카드 등록 없이 시작합니다. 체험이 끝나기 전에 학원 설정 › 구독·결제에서 요금제를 고르세요. 온라인 결제 수단 등록은 준비 중이라 결제 방법은 고객지원으로 안내해 드립니다.' },
  { q: '학부모님은 어떻게 가입하나요?', a: '학생 상세 화면에서 보호자에게 포털 초대를 보내면(문자 또는 메일) 링크나 초대 코드로 가입합니다. 초대는 72시간 동안 유효합니다.' },
  { q: 'AI 문제 생성 비용은 어떻게 되나요?', a: '학원이 직접 등록한 AI API 키(Claude·OpenAI·Gemini·DeepSeek)를 쓰면 공급자에 직접 비용을 냅니다. 학원 키가 없으면 요금제에 포함된 공용 AI 사용량 안에서 쓸 수 있습니다.' },
  { q: '개인정보는 안전한가요?', a: '학생·보호자 연락처는 암호화해 저장하고 화면에는 가려서 보여 줍니다. 원문 조회는 권한이 있는 직원만 가능하며 조회 기록이 남습니다. 학원 간 데이터는 서로 볼 수 없게 분리됩니다.' },
  { q: '직원마다 볼 수 있는 메뉴를 다르게 할 수 있나요?', a: '원장·실장·행정·강사 역할별로 권한을 나눠 두었고, 강사·직원 › 권한 설정에서 역할별 권한을 바꿀 수 있습니다.' },
]
const openFaq = ref<number | null>(0)

function openChat() {
  window.dispatchEvent(new Event('sigma:open-chat'))
}
</script>

<template>
  <!-- 1. 히어로 -->
  <section class="hero">
    <div class="mesh" aria-hidden="true"><i></i><i></i><i></i><i></i></div>
    <div class="grid-lines" aria-hidden="true"></div>
    <div class="container hero-inner">
      <div class="hero-copy">
        <span class="eyebrow" v-reveal><Sparkles :size="15" /> 학원 운영 올인원 구독 서비스</span>
        <h1 v-reveal="80">
          학원 운영의 모든 순간을<br />
          <span class="grad-text">하나의 화면에서</span>
        </h1>
        <p class="lead" v-reveal="160">학생·상담·수업·출결·학습·수납·소통까지. 원장님은 운영에, 선생님은 수업에, 학부모님은 아이에게 집중할 수 있도록 Sigma가 나머지를 정리합니다.</p>
        <div class="hero-cta" v-reveal="220">
          <a :href="LINKS.signup" class="btn btn-primary btn-lg">14일 무료 체험 시작 <ArrowRight :size="18" /></a>
          <a :href="LINKS.director" class="btn btn-ghost btn-lg">화면 둘러보기</a>
        </div>
        <ul class="hero-facts" v-reveal="280">
          <li><Check :size="16" /> 설치 없이 웹에서 바로</li>
          <li><Check :size="16" /> PC·태블릿·휴대폰</li>
          <li><Check :size="16" /> 학부모 앱 포함</li>
        </ul>
      </div>
      <div class="hero-visual" v-reveal="200">
        <div class="hero-browser">
          <DeviceShot name="dashboard" url="sigma 학원관리 · 대시보드" alt="Sigma 대시보드 화면" eager />
        </div>
        <div class="hero-phone float-a">
          <DeviceShot name="portal-home" kind="phone" alt="학부모 앱 홈 화면" eager />
        </div>
        <div class="hero-badge float-b">
          <span class="dot"><ClipboardCheck :size="18" /></span>
          <div>
            <strong>등원 알림 발송</strong>
            <small>번호 입력 → 보호자에게 즉시</small>
          </div>
        </div>
        <div class="hero-badge2 float-c">
          <span class="dot ai"><Wand2 :size="18" /></span>
          <div>
            <strong>AI 학습지 20문항</strong>
            <small>정답·해설까지 자동 생성</small>
          </div>
        </div>
      </div>
    </div>
  </section>

  <!-- 2. 사실 정보 띠 -->
  <section class="facts">
    <div class="container facts-inner">
      <div v-reveal><strong>11</strong><span>학원 관리 메뉴</span></div>
      <div v-reveal="60"><strong>6</strong><span>학부모 앱 탭</span></div>
      <div v-reveal="120"><strong>4</strong><span>지원하는 AI 공급자</span></div>
      <div v-reveal="180"><strong>14일</strong><span>무료 체험</span></div>
    </div>
  </section>

  <!-- 3. 기능 한눈에 -->
  <section class="section" id="features">
    <div class="container">
      <div class="section-head">
        <span class="eyebrow" v-reveal>한눈에 보는 기능</span>
        <h2 v-reveal="60">학원에 필요한 기능을 <span class="grad-text">하나로</span></h2>
        <p v-reveal="120">여러 프로그램을 오가지 않아도 됩니다. 학생 한 명의 등록부터 수납·학습·소통까지 같은 데이터로 이어집니다.</p>
      </div>
      <div class="bento">
        <article v-for="(f, i) in features" :key="f.title" class="tile" :class="{ big: f.big, accent: f.accent }" v-reveal="(i % 4) * 60">
          <span class="ic"><component :is="f.icon" :size="22" /></span>
          <h3>{{ f.title }}</h3>
          <p>{{ f.desc }}</p>
          <div v-if="f.shot" class="tile-shot"><img :src="shot(f.shot)" :alt="`${f.title} 화면`" loading="lazy" /></div>
        </article>
      </div>
    </div>
  </section>

  <!-- 4. 사용자별 소개 -->
  <section class="section audience">
    <div class="container">
      <div class="section-head">
        <span class="eyebrow" v-reveal>누가 쓰나요?</span>
        <h2 v-reveal="60">원장님, 학부모님, 그리고 학원 입구까지</h2>
        <p v-reveal="120">같은 데이터를 쓰는 세 가지 화면. 각자에게 필요한 것만 보여 줍니다.</p>
      </div>
      <div class="tabs" role="tablist" v-reveal>
        <button v-for="(a, i) in audiences" :key="a.key" type="button" role="tab" :aria-selected="tab === i" :class="{ on: tab === i }" @click="tab = i">
          <component :is="a.icon" :size="18" /> {{ a.label }}
        </button>
      </div>
      <div class="aud card" :key="current.key">
        <div class="aud-copy">
          <h3>{{ current.title }}</h3>
          <p>{{ current.desc }}</p>
          <ul>
            <li v-for="p in current.points" :key="p"><Check :size="18" /> {{ p }}</li>
          </ul>
          <a :href="current.link" class="btn btn-primary">{{ current.label }} 화면 자세히 보기 <ArrowRight :size="16" /></a>
        </div>
        <div class="aud-shot" :class="`kind-${current.kind}`">
          <DeviceShot :name="current.shot" :kind="current.kind" :alt="`${current.label} 화면`" />
        </div>
      </div>
    </div>
  </section>

  <!-- 5. AI 하이라이트 -->
  <section class="section dark-band ai">
    <div class="container">
      <div class="section-head">
        <span class="eyebrow ai-eyebrow" v-reveal><Wand2 :size="15" /> AI 문제 생성</span>
        <h2 v-reveal="60">교과과정만 고르면<br /><span class="grad-text">학습지가 완성됩니다</span></h2>
        <p v-reveal="120">학년별 교과과정 단원이나 교재 파일을 바탕으로 AI가 문항·정답·해설을 만들고, 학부모 앱에서 풀고 제출하면 자동으로 채점합니다.</p>
      </div>
      <div class="ai-flow">
        <div v-for="(s, i) in aiSteps" :key="s.title" class="ai-step" v-reveal="i * 80">
          <span class="ai-num">{{ i + 1 }}</span>
          <component :is="s.icon" :size="24" class="ai-ic" />
          <h3>{{ s.title }}</h3>
          <p>{{ s.desc }}</p>
        </div>
      </div>
      <div class="ai-shots">
        <div class="ai-main" v-reveal>
          <DeviceShot name="worksheet-generate" url="학습 관리 › AI 문제 생성" alt="AI 문제 생성 화면" />
        </div>
        <div class="ai-side" v-reveal="120">
          <DeviceShot name="curriculum" url="학습 관리 › 교과과정" alt="교과과정 화면" />
          <DeviceShot name="worksheet-submissions" url="학습 관리 › 제출·채점" alt="제출·채점 화면" />
        </div>
      </div>
      <p class="ai-note" v-reveal>Claude · OpenAI · Google Gemini · DeepSeek 지원 — 학원 키를 직접 등록하거나, 요금제에 포함된 공용 AI를 쓸 수 있습니다.</p>
    </div>
  </section>

  <!-- 6. 학부모 앱 미리보기 -->
  <section class="section parent-preview">
    <div class="container pp">
      <div class="pp-copy">
        <span class="eyebrow" v-reveal><Smartphone :size="15" /> 학부모 앱</span>
        <h2 v-reveal="60">학부모님 휴대폰이<br />학원 알림판이 됩니다</h2>
        <p v-reveal="120">별도 앱 설치 없이 초대 링크로 가입합니다. 홈·시간표·출결·학습지·수납·소통 탭(학원이 열면 클리닉 신청 탭도)과 상단 알림으로 학원 소식을 놓치지 않습니다.</p>
        <ul class="pp-list" v-reveal="160">
          <li><CalendarClock :size="18" /> 오늘 수업과 다음 수업, 남은 과제</li>
          <li><MessageCircle :size="18" /> 요청사항을 남기고 선생님 답변을 대화로</li>
          <li><Bell :size="18" /> 선생님 답변·새 학습지·공지·미납 알림</li>
        </ul>
        <a :href="LINKS.parent" class="btn btn-ghost" v-reveal="200">학부모 앱 자세히 보기 <ArrowRight :size="16" /></a>
      </div>
      <div class="phones" v-reveal="100">
        <div class="ph p1"><DeviceShot name="portal-notices" kind="phone" alt="학부모 앱 소통 화면" /></div>
        <div class="ph p2"><DeviceShot name="portal-home" kind="phone" alt="학부모 앱 홈 화면" /></div>
        <div class="ph p3"><DeviceShot name="portal-bell" kind="phone" alt="학부모 앱 알림 화면" /></div>
      </div>
    </div>
  </section>

  <!-- 7. 도입 절차 -->
  <section class="section tight onboard">
    <div class="container">
      <div class="section-head">
        <span class="eyebrow" v-reveal>구독 방법</span>
        <h2 v-reveal="60">오늘 시작해서, 오늘 쓰세요</h2>
      </div>
      <ol class="onboard-steps">
        <li v-for="(s, i) in onboarding" :key="s.title" class="card" v-reveal="i * 80">
          <span class="step-no">STEP {{ i + 1 }}</span>
          <h3>{{ s.title }}</h3>
          <p>{{ s.desc }}</p>
        </li>
      </ol>
      <div class="center" v-reveal>
        <a :href="LINKS.signup" class="btn btn-primary btn-lg"><UserPlus :size="18" /> 학원 개설하고 무료 체험</a>
      </div>
    </div>
  </section>

  <!-- 8. 요금제 요약 -->
  <section class="section pricing-sum" id="pricing">
    <div class="container">
      <div class="section-head">
        <span class="eyebrow" v-reveal>요금제</span>
        <h2 v-reveal="60">학원 규모에 맞게 고르세요</h2>
        <p v-reveal="120">모든 요금제는 14일 무료 체험으로 시작합니다. 연간 결제 금액과 자세한 비교는 요금·구독 페이지에서 확인하세요.</p>
      </div>
      <div v-if="plans?.length" class="plan-row">
        <article v-for="(p, i) in plans" :key="p.code" class="plan card" :class="{ hl: highlight(p, i, plans) }" v-reveal="i * 80">
          <span v-if="highlight(p, i, plans)" class="hl-tag">추천</span>
          <h3>{{ p.name }}</h3>
          <div class="price"><strong>{{ won(p.monthlyPrice) }}</strong><span>/월</span></div>
          <ul>
            <template v-for="code in FEATURE_ORDER" :key="code">
              <li v-for="f in p.features.filter((x) => x.code === code)" :key="f.code" :class="{ off: !f.enabled }">
                <Check :size="16" /> {{ featureText(f) }}
              </li>
            </template>
            <li :class="{ off: !p.ai?.enabled }"><Wand2 :size="16" /> {{ aiText(p.ai) }}</li>
          </ul>
        </article>
      </div>
      <p v-else-if="planError" class="center muted">요금제 정보를 불러오지 못했습니다. <a :href="LINKS.pricing" class="link">요금·구독 페이지</a>에서 다시 확인해 주세요.</p>
      <p v-else class="center muted">요금제를 불러오는 중…</p>
      <div class="center" v-reveal><a :href="LINKS.pricing" class="btn btn-ghost">요금제 자세히 비교 <ArrowRight :size="16" /></a></div>
    </div>
  </section>

  <!-- 9. 자주 묻는 질문 -->
  <section class="section faq">
    <div class="container narrow">
      <div class="section-head">
        <span class="eyebrow" v-reveal>자주 묻는 질문</span>
        <h2 v-reveal="60">궁금한 점이 있으신가요?</h2>
      </div>
      <div class="faq-list">
        <div v-for="(f, i) in faqs" :key="f.q" class="faq-item card" :class="{ open: openFaq === i }" v-reveal="i * 40">
          <button type="button" :aria-expanded="openFaq === i" @click="openFaq = openFaq === i ? null : i">
            {{ f.q }} <ChevronDown :size="20" />
          </button>
          <p v-if="openFaq === i">{{ f.a }}</p>
        </div>
      </div>
      <p class="center muted small">더 많은 사용 방법은 <a :href="LINKS.docs" class="link">사용자 문서</a>에서 확인하세요.</p>
    </div>
  </section>

  <!-- 10. 문의 -->
  <section class="section tight contact">
    <div class="container">
      <div class="section-head">
        <span class="eyebrow" v-reveal><Headset :size="15" /> 고객지원</span>
        <h2 v-reveal="60">편한 방법으로 문의하세요</h2>
      </div>
      <div class="contact-grid">
        <a :href="`${LINKS.support}#mail`" class="contact-card card" v-reveal>
          <span class="ic"><Mail :size="24" /></span>
          <h3>메일 문의</h3>
          <p>도입·요금·제휴 문의를 남기면 메일로 답변드립니다.</p>
          <span class="go">문의 남기기 <ArrowRight :size="16" /></span>
        </a>
        <button type="button" class="contact-card card" v-reveal="80" @click="openChat">
          <span class="ic"><MessageCircle :size="24" /></span>
          <h3>실시간 채팅</h3>
          <p>오른쪽 아래 채팅 버튼으로 상담원과 바로 대화하세요.</p>
          <span class="go">채팅 열기 <ArrowRight :size="16" /></span>
        </button>
        <a :href="LINKS.support" class="contact-card card" v-reveal="160">
          <span class="ic"><FileText :size="24" /></span>
          <h3>문의게시판</h3>
          <p>다른 원장님들의 질문과 답변을 보고, 직접 질문을 올릴 수 있습니다.</p>
          <span class="go">게시판 가기 <ArrowRight :size="16" /></span>
        </a>
      </div>
    </div>
  </section>

  <section class="final">
    <div class="container final-inner" v-reveal>
      <div>
        <h2>지금 학원을 개설하고<br />14일 동안 모든 기능을 써 보세요</h2>
        <p>카드 등록 없이 시작합니다. 데이터는 체험 후에도 그대로 이어집니다.</p>
      </div>
      <div class="final-cta">
        <a :href="LINKS.signup" class="btn btn-white btn-lg">무료 체험 시작 <ArrowRight :size="18" /></a>
        <a :href="LINKS.login" class="btn btn-outline-white btn-lg">로그인</a>
      </div>
    </div>
  </section>
</template>

<style scoped>
/* ---------- 히어로 ---------- */
.hero {
  position: relative;
  padding: calc(var(--nav-h) + 70px) 0 90px;
  overflow: hidden;
}
.hero-inner {
  position: relative;
  z-index: 1;
  display: grid;
  grid-template-columns: 1fr 1.15fr;
  gap: 48px;
  align-items: center;
}
.hero h1 {
  margin-top: 22px;
  font-size: clamp(38px, 5.4vw, 64px);
  font-weight: 900;
  letter-spacing: -0.045em;
  line-height: 1.12;
}
.lead {
  margin: 22px 0 0;
  max-width: 540px;
  color: var(--text-2);
  font-size: 19px;
}
.hero-cta {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  margin-top: 34px;
}
.hero-facts {
  display: flex;
  flex-wrap: wrap;
  gap: 18px;
  margin: 28px 0 0;
  padding: 0;
  list-style: none;
  color: var(--text-2);
  font-size: 14px;
  font-weight: 600;
}
.hero-facts li {
  display: inline-flex;
  gap: 6px;
  align-items: center;
}
.hero-facts svg {
  color: var(--green);
}
.hero-visual {
  position: relative;
  padding: 10px 30px 60px 0;
}
.hero-browser {
  transform: perspective(1600px) rotateY(-9deg) rotateX(3deg);
  transform-origin: left center;
}
.hero-phone {
  position: absolute;
  right: -6px;
  bottom: 0;
  width: 34%;
  min-width: 150px;
}
.hero-phone :deep(.phone) {
  padding: 16px 7px 9px;
  border-radius: 30px;
}
.hero-phone :deep(.phone::before) {
  width: 34px;
  height: 4px;
  top: 6px;
}
.hero-phone :deep(.phone .screen img) {
  border-radius: 24px;
}
.hero-badge,
.hero-badge2 {
  position: absolute;
  display: flex;
  gap: 10px;
  align-items: center;
  padding: 12px 16px;
  border-radius: 16px;
  background: var(--glass);
  backdrop-filter: blur(14px);
  border: 1px solid var(--glass-border);
  box-shadow: var(--shadow);
  font-size: 14px;
}
.hero-badge {
  left: -24px;
  bottom: 30px;
}
.hero-badge2 {
  left: 24%;
  top: -18px;
}
.hero-badge small,
.hero-badge2 small {
  display: block;
  color: var(--muted);
  font-size: 12px;
}
.dot {
  display: grid;
  place-items: center;
  width: 38px;
  height: 38px;
  border-radius: 12px;
  color: #fff;
  background: linear-gradient(135deg, #12b76a, #13c2c2);
}
.dot.ai {
  background: var(--grad-warm);
}
.float-a {
  animation: bob 7s ease-in-out infinite;
}
.float-b {
  animation: bob 6s ease-in-out -2s infinite;
}
.float-c {
  animation: bob 8s ease-in-out -4s infinite;
}
@keyframes bob {
  50% {
    transform: translateY(-10px);
  }
}
@media (prefers-reduced-motion: reduce) {
  .float-a,
  .float-b,
  .float-c {
    animation: none;
  }
}

/* ---------- 사실 띠 ---------- */
.facts {
  padding: 26px 0;
  border-block: 1px solid var(--border);
  background: var(--surface);
}
.facts-inner {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 16px;
  text-align: center;
}
.facts strong {
  display: block;
  font-size: 34px;
  font-weight: 900;
  letter-spacing: -0.04em;
  background: var(--grad);
  -webkit-background-clip: text;
  background-clip: text;
  color: transparent;
}
.facts span {
  color: var(--muted);
  font-size: 14px;
  font-weight: 600;
}

/* ---------- 벤토 ---------- */
.bento {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  grid-auto-flow: dense;
  gap: 18px;
}
.tile {
  position: relative;
  padding: 26px;
  border-radius: 24px;
  background: var(--surface);
  border: 1px solid var(--border);
  overflow: hidden;
  transition:
    transform 0.3s,
    box-shadow 0.3s,
    border-color 0.3s;
}
.tile:hover {
  transform: translateY(-4px);
  box-shadow: var(--shadow);
  border-color: color-mix(in srgb, var(--brand) 40%, var(--border));
}
.tile.big {
  grid-column: span 2;
  grid-row: span 2;
}
.tile.accent {
  background:
    radial-gradient(600px 300px at 100% 0%, rgba(238, 94, 168, 0.18), transparent 60%),
    radial-gradient(500px 300px at 0% 100%, rgba(100, 87, 249, 0.2), transparent 60%),
    var(--surface);
}
.ic {
  display: grid;
  place-items: center;
  width: 46px;
  height: 46px;
  border-radius: 14px;
  color: var(--brand);
  background: color-mix(in srgb, var(--brand) 12%, transparent);
}
.tile h3 {
  margin-top: 18px;
  font-size: 19px;
  font-weight: 800;
}
.tile p {
  margin: 8px 0 0;
  color: var(--text-2);
  font-size: 15px;
}
.tile-shot {
  margin: 22px -26px -26px 26px;
  border-top-left-radius: 16px;
  overflow: hidden;
  border: 1px solid var(--border);
  box-shadow: var(--shadow);
}
.tile-shot img {
  width: 100%;
}
@media (max-width: 960px) {
  .bento {
    grid-template-columns: repeat(2, 1fr);
  }
}
@media (max-width: 560px) {
  .bento {
    grid-template-columns: 1fr;
  }
  .tile.big {
    grid-column: auto;
    grid-row: auto;
  }
}

/* ---------- 사용자별 ---------- */
.audience {
  background: linear-gradient(180deg, transparent, var(--bg-2));
}
.tabs {
  display: flex;
  justify-content: center;
  gap: 8px;
  margin-bottom: 26px;
  flex-wrap: wrap;
}
.tabs button {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  height: 46px;
  padding: 0 20px;
  border-radius: 999px;
  border: 1px solid var(--border);
  background: var(--surface);
  color: var(--text-2);
  font-weight: 700;
  cursor: pointer;
  transition: all 0.25s;
}
.tabs button.on {
  color: #fff;
  border-color: transparent;
  background: var(--grad);
  box-shadow: 0 12px 28px -14px rgba(100, 87, 249, 0.9);
}
.aud {
  display: grid;
  grid-template-columns: 1fr 1.25fr;
  gap: 40px;
  align-items: center;
  padding: 40px;
  border-radius: 28px;
  animation: fadeUp 0.5s ease;
}
@keyframes fadeUp {
  from {
    opacity: 0;
    transform: translateY(10px);
  }
}
.aud h3 {
  font-size: 30px;
  font-weight: 800;
}
.aud-copy p {
  color: var(--text-2);
  margin: 12px 0 18px;
}
.aud ul {
  list-style: none;
  padding: 0;
  margin: 0 0 26px;
  display: grid;
  gap: 10px;
}
.aud li {
  display: flex;
  gap: 10px;
  font-weight: 600;
  font-size: 15px;
}
.aud li svg {
  flex: none;
  color: var(--green);
  margin-top: 3px;
}
.aud-shot.kind-phone {
  max-width: 300px;
  margin: 0 auto;
}
.aud-shot.kind-tablet {
  max-width: 420px;
  margin: 0 auto;
}
@media (max-width: 900px) {
  .aud {
    grid-template-columns: 1fr;
    padding: 24px;
  }
}

/* ---------- AI ---------- */
.ai-eyebrow {
  background: rgba(238, 94, 168, 0.18);
  color: #ffb3da;
}
.ai-flow {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 16px;
  counter-reset: a;
}
.ai-step {
  position: relative;
  padding: 26px 22px;
  border-radius: 22px;
  background: rgba(255, 255, 255, 0.05);
  border: 1px solid rgba(255, 255, 255, 0.1);
  backdrop-filter: blur(8px);
}
.ai-num {
  position: absolute;
  top: 18px;
  right: 20px;
  font-size: 40px;
  font-weight: 900;
  color: rgba(255, 255, 255, 0.08);
}
.ai-ic {
  color: #b9a9ff;
}
.ai-step h3 {
  margin-top: 14px;
  font-size: 18px;
}
.ai-step p {
  margin: 8px 0 0;
  color: var(--text-2);
  font-size: 14px;
}
.ai-shots {
  display: grid;
  grid-template-columns: 1.5fr 1fr;
  gap: 18px;
  margin-top: 48px;
}
.ai-side {
  display: grid;
  gap: 18px;
}
.ai-note {
  margin: 30px 0 0;
  text-align: center;
  color: var(--text-2);
  font-size: 15px;
}
@media (max-width: 900px) {
  .ai-flow {
    grid-template-columns: 1fr 1fr;
  }
  .ai-shots {
    grid-template-columns: 1fr;
  }
}
@media (max-width: 520px) {
  .ai-flow {
    grid-template-columns: 1fr;
  }
}

/* ---------- 학부모 앱 ---------- */
.parent-preview {
  overflow-x: clip;
}
.pp {
  display: grid;
  grid-template-columns: 1fr 1.2fr;
  gap: 40px;
  align-items: center;
}
.pp-copy h2 {
  margin-top: 14px;
  font-size: clamp(30px, 4vw, 44px);
  font-weight: 800;
}
.pp-copy p {
  color: var(--text-2);
  font-size: 17px;
}
.pp-list {
  list-style: none;
  padding: 0;
  margin: 20px 0 28px;
  display: grid;
  gap: 12px;
}
.pp-list li {
  display: flex;
  gap: 10px;
  align-items: center;
  font-weight: 600;
}
.pp-list svg {
  color: var(--brand);
}
.phones {
  position: relative;
  height: 600px;
}
.ph {
  position: absolute;
  width: 46%;
  max-width: 270px;
}
.ph.p1 {
  left: 0;
  top: 60px;
  transform: rotate(-7deg);
}
.ph.p2 {
  left: 27%;
  top: 0;
  z-index: 2;
}
.ph.p3 {
  right: 0;
  top: 70px;
  transform: rotate(7deg);
}
@media (max-width: 900px) {
  .pp {
    grid-template-columns: 1fr;
  }
  .phones {
    height: 470px;
  }
}
@media (max-width: 480px) {
  .phones {
    height: 360px;
  }
}

/* ---------- 도입 절차 ---------- */
.onboard-steps {
  list-style: none;
  padding: 0;
  margin: 0 0 36px;
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 16px;
}
.onboard-steps li {
  padding: 26px;
  position: relative;
}
.onboard-steps li:not(:last-child)::after {
  content: '';
  position: absolute;
  right: -12px;
  top: 50%;
  width: 8px;
  height: 8px;
  border-top: 2px solid var(--muted);
  border-right: 2px solid var(--muted);
  transform: translateY(-50%) rotate(45deg);
}
.step-no {
  font-size: 12px;
  font-weight: 800;
  color: var(--brand);
  letter-spacing: 0.08em;
}
.onboard-steps h3 {
  margin-top: 10px;
  font-size: 20px;
}
.onboard-steps p {
  margin: 8px 0 0;
  color: var(--text-2);
  font-size: 15px;
}
@media (max-width: 900px) {
  .onboard-steps {
    grid-template-columns: 1fr 1fr;
  }
  .onboard-steps li::after {
    display: none;
  }
}
@media (max-width: 520px) {
  .onboard-steps {
    grid-template-columns: 1fr;
  }
}
.center {
  text-align: center;
}

/* ---------- 요금제 ---------- */
.pricing-sum {
  background: linear-gradient(180deg, var(--bg-2), transparent);
}
.plan-row {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(260px, 1fr));
  gap: 18px;
  margin-bottom: 30px;
}
.plan {
  position: relative;
  padding: 30px;
  border-radius: 24px;
}
.plan.hl {
  border: 2px solid transparent;
  background:
    linear-gradient(var(--surface), var(--surface)) padding-box,
    var(--grad) border-box;
  box-shadow: var(--shadow);
}
.hl-tag {
  position: absolute;
  top: -12px;
  right: 22px;
  padding: 4px 12px;
  border-radius: 999px;
  background: var(--grad);
  color: #fff;
  font-size: 12px;
  font-weight: 800;
}
.plan h3 {
  font-size: 20px;
}
.price {
  margin: 12px 0 18px;
}
.price strong {
  font-size: 34px;
  font-weight: 900;
  letter-spacing: -0.04em;
}
.price span {
  color: var(--muted);
}
.plan ul {
  list-style: none;
  padding: 0;
  margin: 0;
  display: grid;
  gap: 9px;
  font-size: 14px;
}
.plan li {
  display: flex;
  gap: 8px;
}
.plan li svg {
  flex: none;
  margin-top: 3px;
  color: var(--green);
}
.plan li.off {
  color: var(--muted);
  text-decoration: line-through;
}
.plan li.off svg {
  color: var(--muted);
}
.link {
  color: var(--brand);
  font-weight: 700;
}

/* ---------- FAQ ---------- */
.narrow {
  max-width: 860px;
}
.faq-list {
  display: grid;
  gap: 10px;
  margin-bottom: 24px;
}
.faq-item button {
  width: 100%;
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 12px;
  padding: 20px 22px;
  border: 0;
  background: none;
  font-size: 17px;
  font-weight: 700;
  text-align: left;
  cursor: pointer;
}
.faq-item button svg {
  flex: none;
  transition: transform 0.25s;
  color: var(--muted);
}
.faq-item.open button svg {
  transform: rotate(180deg);
}
.faq-item p {
  margin: 0;
  padding: 0 22px 20px;
  color: var(--text-2);
}

/* ---------- 문의 ---------- */
.contact-grid {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 18px;
}
.contact-card {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  padding: 28px;
  text-align: left;
  cursor: pointer;
  transition:
    transform 0.25s,
    box-shadow 0.25s;
}
.contact-card:hover {
  transform: translateY(-4px);
  box-shadow: var(--shadow);
}
.contact-card h3 {
  margin-top: 16px;
  font-size: 20px;
}
.contact-card p {
  color: var(--text-2);
  font-size: 15px;
  flex: 1;
}
.go {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--brand);
  font-weight: 700;
  font-size: 14px;
}
@media (max-width: 820px) {
  .contact-grid {
    grid-template-columns: 1fr;
  }
}

/* ---------- 마지막 CTA ---------- */
.final {
  padding: 0 0 100px;
}
.final-inner {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 30px;
  flex-wrap: wrap;
  padding: 56px;
  border-radius: 32px;
  color: #fff;
  background:
    radial-gradient(500px 260px at 90% 10%, rgba(255, 255, 255, 0.25), transparent 60%),
    var(--grad);
  box-shadow: var(--shadow-lg);
}
.final h2 {
  font-size: clamp(26px, 3.4vw, 38px);
  font-weight: 800;
}
.final p {
  margin: 12px 0 0;
  opacity: 0.88;
}
.final-cta {
  display: flex;
  gap: 12px;
  flex-wrap: wrap;
}

@media (max-width: 960px) {
  .hero-inner {
    grid-template-columns: 1fr;
  }
  .hero-visual {
    padding: 30px 10px 60px 0;
  }
  .hero-browser {
    transform: none;
  }
}
@media (max-width: 640px) {
  .hero {
    padding-top: calc(var(--nav-h) + 40px);
  }
  .lead {
    font-size: 17px;
  }
  .facts-inner {
    grid-template-columns: 1fr 1fr;
    row-gap: 22px;
  }
  .hero-badge {
    left: 0;
    bottom: 6px;
    transform: scale(0.88);
    transform-origin: left bottom;
  }
  .hero-badge2 {
    display: none;
  }
  .hero-phone {
    width: 36%;
    min-width: 110px;
  }
  .final-inner {
    padding: 34px 24px;
  }
}
</style>
