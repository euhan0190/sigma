<script setup lang="ts">
import SiteHeader from './SiteHeader.vue'
import SiteFooter from './SiteFooter.vue'
import ChatWidget from './ChatWidget.vue'

defineProps<{ page: string }>()
</script>

<template>
  <SiteHeader :page="page" />
  <main>
    <slot />
  </main>
  <SiteFooter />
  <ChatWidget />
</template>
