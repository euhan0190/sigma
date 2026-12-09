<script setup lang="ts">
import { LINKS } from '../lib/site'

const year = new Date().getFullYear()
</script>

<template>
  <footer class="foot">
    <div class="container">
      <div class="top">
        <div class="about">
          <a :href="LINKS.home" class="brand"><span class="logo">Σ</span> Sigma 학원관리</a>
          <p>학생·상담·수업·출결·학습·수납·소통을 한 곳에서. 원장님은 운영에, 선생님은 수업에, 학부모님은 아이에게 집중하도록 돕습니다.</p>
        </div>
        <div class="cols">
          <div>
            <h4>서비스</h4>
            <a :href="LINKS.director">원장·직원용</a>
            <a :href="LINKS.parent">학부모 앱</a>
            <a :href="LINKS.attendance">출결·등하원</a>
            <a :href="LINKS.pricing">요금·구독</a>
          </div>
          <div>
            <h4>도움말</h4>
            <a :href="LINKS.docs">사용자 문서</a>
            <a :href="LINKS.support">문의게시판</a>
            <a :href="`${LINKS.support}#mail`">메일 문의</a>
            <a :href="`${LINKS.support}#chat`">실시간 채팅</a>
          </div>
          <div>
            <h4>시작하기</h4>
            <a :href="LINKS.signup">무료 체험(14일)</a>
            <a :href="LINKS.login">로그인</a>
            <a :href="LINKS.app">학원관리 프로그램</a>
          </div>
        </div>
      </div>
      <div class="bottom">
        <span>© {{ year }} Sigma 학원관리</span>
        <span>문의는 고객지원 메뉴의 메일 문의·문의게시판·실시간 채팅을 이용해 주세요.</span>
      </div>
    </div>
  </footer>
</template>

<style scoped>
.foot {
  padding: 70px 0 40px;
  background: #070a16;
  color: #c4c9e4;
  --text: #eef0fb;
}
.top {
  display: grid;
  grid-template-columns: 1.2fr 2fr;
  gap: 48px;
}
.brand {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  color: #fff;
  font-weight: 800;
  font-size: 18px;
}
.logo {
  display: grid;
  place-items: center;
  width: 34px;
  height: 34px;
  border-radius: 10px;
  background: var(--grad);
  color: #fff;
}
.about p {
  margin-top: 16px;
  max-width: 380px;
  color: #8f96b8;
  font-size: 14px;
}
.cols {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 24px;
}
.cols h4 {
  color: #fff;
  font-size: 14px;
  margin-bottom: 14px;
}
.cols a {
  display: block;
  padding: 4px 0;
  font-size: 14px;
  color: #9aa1c4;
  transition: color 0.2s;
}
.cols a:hover {
  color: #fff;
}
.bottom {
  display: flex;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  margin-top: 56px;
  padding-top: 24px;
  border-top: 1px solid rgba(255, 255, 255, 0.08);
  font-size: 13px;
  color: #6f769a;
}
@media (max-width: 820px) {
  .top {
    grid-template-columns: 1fr;
  }
}
@media (max-width: 480px) {
  .cols {
    grid-template-columns: 1fr 1fr;
  }
}
</style>
