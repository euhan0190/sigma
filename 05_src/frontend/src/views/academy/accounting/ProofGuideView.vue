<script setup lang="ts">
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import { NAlert, NButton, NInput } from 'naive-ui'
import { ArrowLeft, Search } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import { ACCOUNTS } from '@/api/accounting'

/**
 * 회계 관리 > 지출 관리 > 지출증빙 안내 (좌측 메뉴 없음, 지출 관리 화면의 버튼으로 연다).
 * 수학교습소(면세 교육서비스업, 개인사업자)가 5월 종합소득세 신고 때 경비를 인정받기 위한 국세청 증빙 기준을 정리했다.
 * 세무 안내 자료를 바탕으로 한 일반 기준이며, 개별 사안은 세무사·국세청(126) 확인을 권한다.
 */
const router = useRouter()
const q = ref('')
const TOC = [
  { id: 'g-core', title: '핵심 3가지' },
  { id: 'g-amount', title: '금액별 기준' },
  { id: 'g-pay', title: '결제수단별' },
  { id: 'g-account', title: '항목별 증빙' },
  { id: 'g-ent', title: '접대비·경조사비' },
  { id: 'g-spouse', title: '배우자 카드' },
  { id: 'g-asset', title: '감가상각' },
  { id: 'g-no', title: '경비가 아닌 것' },
  { id: 'g-book', title: '장부와 신고 일정' },
  { id: 'g-src', title: '출처' },
]
// 해시 라우팅이라 #앵커 링크 대신 직접 스크롤한다
const go = (id: string) => document.getElementById(id)?.scrollIntoView({ behavior: 'smooth', block: 'start' })
const accounts = () => {
  const k = q.value.trim()
  return k ? ACCOUNTS.filter((a) => [a.label, a.examples, a.proof, a.tip ?? ''].some((s) => s.includes(k))) : ACCOUNTS
}
</script>

<template>
  <div class="page guide">
    <PageHeader title="지출증빙 안내" description="교습소 운영에 쓴 돈을 5월 종합소득세 신고 때 경비로 인정받으려면 무엇을 챙겨야 하는지 정리했습니다.">
      <NButton secondary @click="router.push('/accounting/expenses')"><template #icon><ArrowLeft :size="16" /></template>지출 관리로 돌아가기</NButton>
    </PageHeader>

    <NAlert type="warning" class="mb" title="장부 정리를 돕는 안내입니다">
      국세청 일반 기준과 세무 안내 자료를 정리한 것이며 세무 상담이 아닙니다. 금액이 크거나 애매한 지출은 신고 전에 세무사나 국세청 상담센터(국번 없이 126)에 확인하세요. 세법 기준값은 연간 합계표 &gt; 기준·마감에서 바꿀 수 있습니다.
    </NAlert>

    <div class="layout">
      <nav class="toc">
        <button v-for="t in TOC" :key="t.id" type="button" @click="go(t.id)">{{ t.title }}</button>
      </nav>

      <div class="body">
        <section id="g-core" class="card pad">
          <h2>핵심 3가지</h2>
          <ol class="core">
            <li><b>사업에 실제로 쓴 지출</b>이어야 합니다. 카드 명의보다 "교습소 운영과 관련된 지출인지"가 기준입니다.</li>
            <li>
              <b>적격증빙</b>을 받습니다. 세금계산서, 계산서, 신용·체크카드 전표, 지출증빙용 현금영수증 네 가지입니다. 건당 <b>3만 원을 넘으면</b> 이 중 하나가 있어야 합니다.
            </li>
            <li><b>증빙은 5년간 보관</b>합니다. 홈택스에 자동으로 남지 않는 것(간이영수증, 배우자 카드 전표, 청첩장·부고 캡처)은 지출 관리 화면에 사진으로 첨부해 두세요.</li>
          </ol>
          <p class="muted">교습소는 면세사업자라 매입 부가세를 환급받지 못합니다. 대신 부가세를 포함한 결제 금액 전체가 경비가 됩니다.</p>
        </section>

        <section id="g-amount" class="card pad">
          <h2>금액별 기준</h2>
          <p>영수증 한 장당 경비 인정 금액에 상한은 없습니다. <b>3만 원은 상한이 아니라 적격증빙이 필요해지는 기준</b>입니다.</p>
          <table class="tbl">
            <thead><tr><th>증빙</th><th>건당 금액</th><th>처리</th></tr></thead>
            <tbody>
              <tr><td>카드 전표·지출증빙 현금영수증·세금계산서·계산서</td><td>제한 없음</td><td class="ok">금액과 관계없이 경비 인정</td></tr>
              <tr><td>간이영수증·일반 영수증</td><td>3만 원 이하</td><td class="ok">경비 인정</td></tr>
              <tr><td>간이영수증·일반 영수증</td><td>3만 원 초과</td><td class="warn">경비는 인정될 수 있으나 금액의 2% 증빙불비가산세 (소규모사업자 면제)</td></tr>
              <tr><td>접대비, 적격증빙 없음</td><td>3만 원 초과</td><td class="bad">가산세가 아니라 경비 자체가 불인정</td></tr>
              <tr><td>경조사비, 청첩장·부고</td><td>20만 원 이하</td><td class="ok">경비 인정 (넘으면 초과분이 아니라 전액 불인정 위험)</td></tr>
              <tr><td>비품 (컴퓨터·에어컨·책상 등)</td><td>100만 원 초과</td><td class="warn">한 번에 넣지 않고 고정자산으로 감가상각</td></tr>
            </tbody>
          </table>
          <p class="muted small">소규모사업자: 그해 신규 개업했거나 직전 연도 수입금액이 4,800만 원에 못 미치는 사업자. 증빙불비가산세와 무기장가산세가 면제됩니다.</p>
        </section>

        <section id="g-pay" class="card pad">
          <h2>결제수단별</h2>
          <table class="tbl">
            <thead><tr><th>결제 방법</th><th>인정 여부</th><th>챙길 것</th></tr></thead>
            <tbody>
              <tr><td>본인 카드</td><td class="ok">인정</td><td>홈택스에 "사업용 신용카드"로 등록하면 사용 내역이 자동 집계됩니다. 교습소 지출과 생활비를 섞지 않도록 한 장을 사업 전용으로 정하는 것이 가장 깔끔합니다.</td></tr>
              <tr><td>쿠팡 등 온라인 쇼핑</td><td class="ok">인정</td><td>카드 결제 전표가 증빙입니다. 주문 내역(무엇을 샀는지)을 메모하거나 캡처해 두면 사업 관련성을 설명하기 쉽습니다. 생활용품을 함께 산 주문은 교습소 물건 금액만 넣으세요.</td></tr>
              <tr><td>배우자 카드</td><td class="warn">인정받을 수 있음</td><td>사업용 카드 등록은 본인 명의만 되어 자동 집계가 안 됩니다. 카드 전표와 구매 내역을 직접 모으고, 배우자 연말정산 카드 공제에서 빼야 합니다. 아래 "배우자 카드"를 보세요.</td></tr>
              <tr><td>계좌이체</td><td class="warn">이체 내역만으로는 부족</td><td>3만 원 초과면 계산서나 지출증빙용 현금영수증을 요청하세요. 월세처럼 받기 어려운 경우 계약서와 이체 내역을 함께 보관합니다.</td></tr>
              <tr><td>현금</td><td class="warn">3만 원 기준 주의</td><td>지출증빙용 현금영수증(사업자번호로 발급)을 받으세요. 간이영수증만 받으면 3만 원 초과분은 가산세 대상입니다.</td></tr>
            </tbody>
          </table>
        </section>

        <section id="g-account" class="card pad">
          <div class="head-line">
            <h2>항목별 증빙</h2>
            <NInput v-model:value="q" size="small" clearable placeholder="항목·예시 검색" style="width: 180px"><template #prefix><Search :size="14" /></template></NInput>
          </div>
          <table class="tbl">
            <thead><tr><th>계정과목</th><th>예시</th><th>챙길 증빙</th><th>주의</th></tr></thead>
            <tbody>
              <tr v-for="a in accounts()" :key="a.code">
                <td><b>{{ a.label }}</b></td>
                <td>{{ a.examples }}</td>
                <td>{{ a.proof }}</td>
                <td class="muted">{{ a.tip ?? '' }}</td>
              </tr>
            </tbody>
          </table>
        </section>

        <section id="g-ent" class="card pad">
          <h2>접대비(기업업무추진비)·경조사비</h2>
          <ul>
            <li><b>재원생 학부모 경조사</b>: 학부모는 교습소의 고객이므로 사업 관련 지출로 보아 접대비로 처리할 수 있습니다. 직원 경조사는 복리후생비입니다.</li>
            <li><b>증빙</b>: 청첩장·모바일 청첩장 캡처·부고 문자 캡처(날짜·장소·당사자가 보이게) + 계좌이체 내역. 현금으로 냈다면 장부에 꼭 적어 둡니다.</li>
            <li><b>장부 기재</b>: "원생 ○○○ 학부모 부친상, 10만 원"처럼 원생과의 관계가 드러나게 적습니다. 소명 요청이 오면 재원생 명단과 맞춰 설명할 수 있어야 합니다.</li>
            <li><b>건당 20만 원까지</b> 청첩장 등으로 인정됩니다. 넘게 내면 적격증빙이 없는 접대비가 되어 전액 인정되지 않을 수 있습니다.</li>
            <li><b>재원 중인 원생</b>의 학부모여야 합니다. 그만둔 원생, 친구·친척·지인의 경조사는 개인 지출입니다.</li>
            <li><b>적정 건수는 없습니다.</b> 실제로 낸 건은 몇 건이든 넣을 수 있고, 내지 않은 건은 한 건도 넣으면 안 됩니다. 허위 경비는 세금 추징과 함께 부당과소신고 가산세(최대 40%)가 붙습니다.</li>
            <li><b>접대비는 본인 명의 카드</b>로 결제한 것만 적격증빙으로 봅니다. 배우자 카드 접대비는 인정받기 어렵습니다.</li>
            <li><b>연간 한도</b>: 중소기업 기본 3,600만 원 + 수입금액의 0.3%. 개업 첫해는 영업한 개월 수만큼 월할합니다(예: 11월 개업이면 2개월분 600만 원). 교습소 규모에서는 닿을 일이 드물지만, 수입에 비해 접대비가 지나치게 크면 소명 요청을 받을 수 있습니다.</li>
          </ul>
        </section>

        <section id="g-spouse" class="card pad">
          <h2>배우자 카드</h2>
          <ul>
            <li>교습소에 실제로 쓴 지출이면 경비로 인정받을 수 있습니다. 카드사 이용 내역서와 쿠팡 주문 내역처럼 무엇을 샀는지 보이는 자료를 함께 보관하세요.</li>
            <li>교재·문구·토너·책상처럼 용도가 분명한 것만 넣습니다. 식비·마트 장보기·주유처럼 생활비와 구분되지 않는 항목은 빼는 것이 안전합니다.</li>
            <li>
              <b>이중공제 금지</b>: 배우자가 근로소득자라면 그 카드 사용액이 배우자 연말정산 신용카드 소득공제에 들어갑니다. 교습소 경비로 넣은 금액은 배우자 공제에서 빼야 합니다. 대부분 경비로 넣는 쪽이 유리합니다(경비는 전액이 소득에서 빠지고, 카드 공제는 총급여 25% 초과분의 15%만 빠짐).
            </li>
            <li>배우자 연말정산(1~2월)이 내 종합소득세 신고(5월)보다 먼저입니다. 지출 관리 &gt; 배우자 카드에서 "공제 제외 목록"을 내려받아 연말정산 전에 전달하세요.</li>
            <li>이미 배우자가 카드 공제를 받은 지출은 경비로 넣지 않는 것이 가장 간단합니다.</li>
          </ul>
        </section>

        <section id="g-asset" class="card pad">
          <h2>감가상각</h2>
          <p>
            건당 100만 원을 넘는 비품, 인테리어 공사, 간판, 냉난방 설치처럼 여러 해 쓰는 것은 산 해에 한 번에 넣지 않고 보통 5년에 나눠 넣습니다. 첫해는 산 달부터 12월까지 월할입니다. 임차한 건물은 감가상각하지 않고 월세를 임차료로 넣습니다.
            <a class="link" @click="router.push('/accounting/assets')">고정자산·감가상각 화면으로</a>
          </p>
          <p class="muted small">예: 냉난방기 1,390,000원을 12월에 사면 1년치 278,000원, 올해(1개월분) 약 23,166원, 다음 해부터 해마다 278,000원.</p>
        </section>

        <section id="g-no" class="card pad">
          <h2>경비가 아닌 것</h2>
          <ul>
            <li>본인 식대와 생활비, 가족 식비, 생필품 (직원 없는 1인 사업자의 본인 점심값 포함)</li>
            <li>대표 본인 급여, 소득세·지방소득세, 벌금·과태료·가산세</li>
            <li>국민연금·노란우산공제 (경비가 아니라 소득공제 항목으로 따로 반영)</li>
            <li>개인 의류, 가족 여행, 개인 병원비</li>
            <li><b>자녀 학원비</b>: 가정의 지출이라 교습소 경비가 될 수 없습니다. 취학 전 자녀 학원비는 근로소득자인 배우자 연말정산의 교육비 세액공제로 받을 수 있습니다.</li>
            <li>임대 보증금 (돌려받는 돈)</li>
          </ul>
          <p class="muted small">자택에서 공부방을 운영했다면 월세·관리비·전기료는 주거용과 섞여 인정받기 까다롭습니다. 넣더라도 수업에 쓴 면적 비율만큼만 넣으세요(지출 입력의 "사업 사용 비율").</p>
        </section>

        <section id="g-book" class="card pad">
          <h2>장부와 신고 일정</h2>
          <table class="tbl">
            <tbody>
              <tr><td>간편장부 대상</td><td>교육서비스업은 직전 연도 수입금액 7,500만 원 미만(새로 개업한 해 포함). 그 이상이면 복식부기 의무자입니다.</td></tr>
              <tr><td>간편장부 작성</td><td>날짜·거래 내용·거래처·수입·비용·증빙을 한 줄씩. 연간 합계표 &gt; "간편장부(건별)"로 내려받을 수 있습니다.</td></tr>
              <tr><td>복식부기로 신고하면</td><td>간편장부 대상자가 복식부기로 기장·신고하면 산출세액의 20%(연 100만 원 한도) 기장세액공제.</td></tr>
              <tr><td>장부 없이 신고하면</td><td>실제 비용 대신 경비율로 계산되고, 소규모사업자가 아니면 산출세액의 20% 무기장가산세가 붙을 수 있습니다.</td></tr>
              <tr><td>사업장현황신고</td><td>교습소는 면세사업자라 부가가치세 신고 대신 매년 2월 10일까지 지난해 수입금액을 신고합니다.</td></tr>
              <tr><td>종합소득세 신고</td><td>매년 5월 1일~31일, 지난해 귀속 소득. 연도 중 공부방에서 교습소로 옮겼다면 두 기간의 수입·경비를 합쳐 신고합니다.</td></tr>
              <tr><td>신고 후</td><td>연간 합계표 &gt; 기준·마감에서 그 연도를 마감해 장부가 바뀌지 않게 합니다.</td></tr>
            </tbody>
          </table>
        </section>

        <section id="g-src" class="card pad">
          <h2>출처</h2>
          <ul class="small">
            <li><a href="https://www.nts.go.kr/nts/na/ntt/selectNttInfo.do?mi=2207&amp;nttSn=74430" target="_blank" rel="noopener">국세청 — 간편장부 대상자·기장세액공제·무기장가산세 안내</a></li>
            <li><a href="https://taxguide.im/blog/qualifying-proof-expenditure-over-30000-won" target="_blank" rel="noopener">세무가이드 — 3만 원 초과 지출의 적격증빙과 비용 인정</a></li>
            <li><a href="https://taxguide.im/blog/penalty-for-failure-to-receive-qualifying-proof" target="_blank" rel="noopener">세무가이드 — 증빙불비 가산세</a></li>
            <li><a href="https://help.bznav.com/hc/ko/articles/42364156405913" target="_blank" rel="noopener">비즈넵 — 개인사업자 경조사비 경비 인정</a></li>
            <li><a href="https://economist.co.kr/article/view/ecn202610290041" target="_blank" rel="noopener">이코노미스트 — 경조사비 인정 한도 개정안(20만 → 30만 원)</a></li>
            <li><a href="https://help.3o3.co.kr/hc/ko/articles/31821076974617" target="_blank" rel="noopener">삼쩜삼 — 간편장부 대상자와 복식부기 의무자</a></li>
          </ul>
          <p class="muted small">법령 원문: 소득세법 제160조의2(경비 등의 지출증명 수취 및 보관), 소득세법 시행령 제208조의2, 소득세법 제81조의6(증명서류 수취 불성실 가산세) — 국세법령정보시스템에서 확인할 수 있습니다.</p>
        </section>
      </div>
    </div>
  </div>
</template>

<style scoped>
.mb {
  margin-bottom: 14px;
}
.layout {
  display: grid;
  grid-template-columns: 170px minmax(0, 1fr);
  gap: 16px;
  align-items: start;
}
.toc {
  position: sticky;
  top: 80px;
  display: grid;
  gap: 2px;
}
.toc button {
  text-align: left;
  font: inherit;
  font-size: 13px;
  padding: 6px 10px;
  border: 0;
  border-radius: 8px;
  background: none;
  color: inherit;
  cursor: pointer;
}
.toc button:hover {
  background: var(--surface-2, #f1f5f9);
}
.body {
  display: grid;
  gap: 12px;
}
.pad {
  padding: 18px 22px;
  font-size: 13.5px;
  line-height: 1.65;
}
h2 {
  margin: 0 0 10px;
  font-size: 16px;
}
.head-line {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 12px;
  margin-bottom: 8px;
}
.head-line h2 {
  margin: 0;
}
.core {
  margin: 0 0 8px;
  padding-left: 20px;
  display: grid;
  gap: 6px;
}
ul {
  margin: 0;
  padding-left: 18px;
  display: grid;
  gap: 6px;
}
.tbl {
  width: 100%;
  border-collapse: collapse;
  font-size: 13px;
}
.tbl th,
.tbl td {
  padding: 7px 8px;
  border-bottom: 1px solid var(--border);
  text-align: left;
  vertical-align: top;
}
.tbl th {
  white-space: nowrap;
}
.tbl tbody td:first-child {
  white-space: nowrap;
}
.ok {
  color: var(--success, #15803d);
}
.warn {
  color: var(--warning, #b45309);
}
.bad {
  color: var(--danger, #dc2626);
  font-weight: 600;
}
@media (max-width: 900px) {
  .layout {
    grid-template-columns: 1fr;
  }
  .toc {
    display: none;
  }
}
</style>
