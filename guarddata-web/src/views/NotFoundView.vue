<script setup lang="ts">
import PageHeader from '../components/PageHeader.vue'
</script>

<template>
  <PageHeader title="页面不存在" description="这个地址没有对应的页面。" />
  <RouterLink to="/incidents" class="back">返回事件列表</RouterLink>
</template>

<style scoped>
.back {
  font-size: var(--text-sm);
}
</style>
