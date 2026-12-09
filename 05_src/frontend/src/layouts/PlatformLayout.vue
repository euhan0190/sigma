<script setup lang="ts">
import AppShell from './AppShell.vue'
import { platformMenu } from '@/router/menus'
import { REAL_AUTH } from '@/api/client'
import { useAppStore } from '@/stores/app'

const app = useAppStore()
</script>

<template>
  <AppShell :menu="platformMenu" brand-sub="플랫폼 운영 콘솔" :user-name="REAL_AUTH ? app.me?.name ?? '' : '운영관리자'" :user-role="REAL_AUTH ? app.me?.operatorRole ?? '' : 'SUPER_ADMIN'" />
</template>
