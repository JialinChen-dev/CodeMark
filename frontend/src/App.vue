<script setup lang="ts">
import { useNotificationCenter } from '@/composables/useNotificationCenter'

/**
 * 应用外壳
 * 极薄的一层：只负责渲染当前路由 + 挂一次全局接线。
 *
 * 顶栏和内容栏由各自的页面组合（登录页需要全屏聚焦，不该有导航干扰），
 * 所以布局不放这里 —— 放这里会逼着每个页面用条件渲染去"关掉"它。
 *
 * 唯一放在这里的逻辑是通知红点的接线：未读数是全站常驻状态，
 * 不属于任何单个页面，放在页面里会导致"只有打开通知页才更新"。
 */
useNotificationCenter()
</script>

<template>
  <RouterView v-slot="{ Component }">
    <component :is="Component" />
  </RouterView>
</template>
