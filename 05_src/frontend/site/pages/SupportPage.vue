<script setup lang="ts">
import { onMounted } from 'vue'
import { BookOpen, FileText, Mail, MessageCircle } from '@lucide/vue'
import BoardPanel from '../components/BoardPanel.vue'
import MailForm from '../components/MailForm.vue'
import { LINKS } from '../lib/site'

function openChat() {
  window.dispatchEvent(new Event('sigma:open-chat'))
}
onMounted(() => {
  // 다른 페이지에서 #mail·#board 로 들어오면 해당 위치로
  if (location.hash && location.hash !== '#chat') document.querySelector(location.hash)?.scrollIntoView()
})
</script>

<template>
  <section class="s-hero">
    <div class="mesh" aria-hidden="true"><i></i><i></i><i></i></div>
    <div class="container s-inner">
      <span class="eyebrow" v-reveal>고객지원</span>
      <h1 v-reveal="60">무엇이든 <span class="grad-text">물어보세요</span></h1>
      <p class="lead" v-reveal="120">도입 상담, 사용 방법, 요금·결제, 오류 신고까지. 편한 방법을 고르세요.</p>
      <div class="channels">
        <a href="#board" class="ch card" v-reveal="140">
          <span class="ic"><FileText :size="22" /></span>
          <strong>문의게시판</strong>
          <small>다른 학원의 질문과 답변 보기 · 질문 올리기</small>
        </a>
        <a href="#mail" class="ch card" v-reveal="200">
          <span class="ic"><Mail :size="22" /></span>
          <strong>메일 문의</strong>
          <small>도입·요금·제휴 문의를 메일로 답변</small>
        </a>
        <button type="button" class="ch card" v-reveal="260" @click="openChat">
          <span class="ic"><MessageCircle :size="22" /></span>
          <strong>실시간 채팅</strong>
          <small>상담원과 바로 대화</small>
        </button>
        <a :href="LINKS.docs" class="ch card" v-reveal="320">
          <span class="ic"><BookOpen :size="22" /></span>
          <strong>사용자 문서</strong>
          <small>메뉴별 사용 방법과 자주 묻는 질문</small>
        </a>
      </div>
    </div>
  </section>

  <section id="board" class="section tight">
    <div class="container">
      <div class="section-head left">
        <span class="eyebrow">문의게시판</span>
        <h2>질문과 답변</h2>
        <p>공개 글은 누구나 볼 수 있고, 비밀글은 작성자와 운영자만 봅니다. 연락처 같은 개인정보는 적지 마세요.</p>
      </div>
      <BoardPanel />
    </div>
  </section>

  <section id="mail" class="section mail-sec">
    <div class="container mail-grid">
      <div class="mail-copy">
        <span class="eyebrow" v-reveal>메일 문의</span>
        <h2 v-reveal="60">도입 상담이 필요하신가요?</h2>
        <p v-reveal="120">학원 규모와 필요한 기능을 알려 주시면 맞는 요금제와 시작 방법을 메일로 안내해 드립니다. 담당자가 확인한 뒤 적어 주신 메일 주소로 답변드립니다.</p>
        <ul v-reveal="160">
          <li>도입·요금제 상담</li>
          <li>기존 데이터(학생 명단) 옮기기 문의</li>
          <li>결제·세금계산서 문의</li>
          <li>제휴·대량 도입 문의</li>
        </ul>
      </div>
      <div class="mail-card card" v-reveal="100">
        <MailForm />
      </div>
    </div>
  </section>
</template>

<style scoped>
.s-hero {
  position: relative;
  padding: calc(var(--nav-h) + 64px) 0 40px;
  overflow: hidden;
}
.s-inner {
  position: relative;
  z-index: 1;
  text-align: center;
}
.s-hero h1 {
  margin-top: 16px;
  font-size: clamp(34px, 4.8vw, 56px);
  font-weight: 900;
}
.lead {
  color: var(--text-2);
  font-size: 18px;
}
.channels {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 14px;
  margin-top: 40px;
  text-align: left;
}
.ch {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 6px;
  text-align: left;
  padding: 22px;
  cursor: pointer;
  transition:
    transform 0.25s,
    box-shadow 0.25s;
}
.ch:hover {
  transform: translateY(-4px);
  box-shadow: var(--shadow);
}
.ic {
  display: grid;
  place-items: center;
  width: 44px;
  height: 44px;
  margin-bottom: 8px;
  border-radius: 14px;
  color: #fff;
  background: var(--grad);
}
.ch strong {
  font-size: 17px;
}
.ch small {
  color: var(--text-2);
  font-size: 13.5px;
}
.mail-sec {
  background: linear-gradient(180deg, transparent, var(--bg-2));
}
.mail-grid {
  display: grid;
  grid-template-columns: 0.8fr 1.2fr;
  gap: 48px;
  align-items: start;
}
.mail-copy h2 {
  margin-top: 14px;
  font-size: clamp(28px, 3.4vw, 38px);
}
.mail-copy p {
  color: var(--text-2);
}
.mail-copy ul {
  padding-left: 18px;
  color: var(--text-2);
  line-height: 2;
}
.mail-card {
  padding: 30px;
}
@media (max-width: 960px) {
  .channels {
    grid-template-columns: 1fr 1fr;
  }
  .mail-grid {
    grid-template-columns: 1fr;
  }
}
@media (max-width: 480px) {
  .channels {
    grid-template-columns: 1fr;
  }
  .mail-card {
    padding: 20px 16px;
  }
}
</style>
