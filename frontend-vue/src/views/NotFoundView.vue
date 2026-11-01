<script setup lang="ts">
import { useRouter } from 'vue-router'

import AppHeader from '@/components/AppHeader.vue'

const router = useRouter()

function goHome(): void {
  void router.replace({ name: 'home' })
}
</script>

<template>
  <div class="nf">
    <AppHeader />

    <main class="nf__body">
      <p class="nf__code cm-mono">404</p>
      <h1 class="nf__title">这个页面不存在</h1>
      <p class="nf__detail">
        链接可能输错了，或者这条内容已经被作者删除。
      </p>
      <ElButton type="primary" @click="goHome">回到首页</ElButton>
    </main>
  </div>
</template>

<style scoped>
.nf {
  min-height: 100vh;
}

.nf__body {
  max-width: 480px;
  margin: 0 auto;
  padding: clamp(64px, 14vh, 140px) var(--cm-space-5);
  text-align: center;
}

.nf__code {
  font-size: 44px;
  font-weight: 700;
  color: var(--cm-line-strong);
  letter-spacing: 0.06em;
  line-height: 1;
  margin-bottom: var(--cm-space-4);
}

.nf__title {
  font-size: var(--cm-text-title);
  margin-bottom: var(--cm-space-3);
}

.nf__detail {
  color: var(--cm-ink-3);
  margin-bottom: var(--cm-space-6);
  line-height: var(--cm-leading-body);
}
</style>
