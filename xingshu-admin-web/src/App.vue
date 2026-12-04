<script setup lang="ts">
import { RouterView } from 'vue-router'
</script>

<template>
  <!--
    key 取顶层匹配路由：子路由切换时 AppLayout 组件复用不重建，
    页面级过渡由 AppLayout 内容区的 RouterView 承担；
    否则整个 Shell（侧栏/顶栏）会随 route.path 变化被卸载重挂，出现"菜单消失再显现"。
  -->
  <RouterView v-slot="{ Component, route }">
    <transition name="page-fade" mode="out-in">
      <component :is="Component" :key="route.matched[0]?.path ?? route.path" />
    </transition>
  </RouterView>
</template>
