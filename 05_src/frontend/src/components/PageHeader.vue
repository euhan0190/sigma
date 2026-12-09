<script setup lang="ts">
/** bare: 다른 화면의 탭 안에 넣을 때 제목·설명 없이 오른쪽 버튼만 */
defineProps<{ title: string; description?: string; bare?: boolean }>()
</script>

<template>
  <header class="page-header rise" :class="{ bare }">
    <div v-if="!bare">
      <h1>{{ title }}</h1>
      <p v-if="description" class="muted">{{ description }}</p>
    </div>
    <div class="actions"><slot /></div>
  </header>
</template>

<style scoped>
.page-header.bare {
  justify-content: flex-end;
  margin-bottom: 14px;
}
.page-header {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 20px;
  flex-wrap: wrap;
}
h1 {
  margin: 0;
  font-size: 24px;
  font-weight: 800;
  letter-spacing: -0.02em;
}
p {
  margin: 6px 0 0;
  font-size: 13.5px;
}
.actions {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}
</style>
