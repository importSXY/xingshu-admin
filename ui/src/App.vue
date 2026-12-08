<script setup lang="ts">
import { RouterView } from 'vue-router'
</script>

<template>
  <!--
    key 取顶层匹配路由：子路由切换时 AppLayout 组件复用不重建，
    页面级过渡由 AppLayout 内容区的 RouterView 承担；
    否则整个 Shell（侧栏/顶栏）会随 route.path 变化被卸载重挂，出现"菜单消失再显现"。

    这里刻意不包 <transition>：顶层切换是「框架 ↔ 登录页」这类整体替换，
    AppLayout 又是多根组件（外壳 + 改密弹窗），<Transition mode="out-in"> 拿不到单根元素，
    离场结束后不会触发进场 —— 退出登录跳 /login 会停在空 RouterView，整页白屏。
    页面之间的淡入淡出由 AppLayout 内容区那一层负责，那里包裹的都是单根页面。
  -->
  <RouterView v-slot="{ Component, route }">
    <component :is="Component" :key="route.matched[0]?.path ?? route.path" />
  </RouterView>
</template>
