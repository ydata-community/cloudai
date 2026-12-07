<script setup lang="ts">
/** 主题设置里的缩略预览：一个小小的「导航 + 内容」示意图，颜色由 --m-* 变量传入 */
defineProps<{ vars: Record<string, string>; top?: boolean }>()
</script>

<template>
  <span class="mini" :class="{ top }" :style="vars" aria-hidden="true">
    <i class="m-nav"><b /><b /><b /></i>
    <i class="m-body">
      <i class="m-dot" />
      <i class="m-bars"><b /><b /><b /><b /></i>
      <i class="m-card" />
    </i>
  </span>
</template>

<style scoped>
.mini { display: flex; width: 100%; height: 100%; background: var(--m-bg); }
.m-body, .m-dot, .m-card, .m-nav b, .m-bars b { display: block; }
.m-nav { width: 28%; flex-shrink: 0; background: var(--m-nav); display: flex; flex-direction: column; gap: 4px; padding: 9px 5px 0; }
.m-nav b { height: 4px; border-radius: 2px; background: var(--m-line); opacity: .5; }
.m-nav b:first-child { opacity: 1; }
.m-body { flex: 1; position: relative; min-width: 0; }
.m-dot { position: absolute; right: 9px; top: 8px; width: 9px; height: 9px; border-radius: 50%; background: var(--m-bar); }
.m-bars { position: absolute; left: 9px; top: 8px; height: 20px; display: flex; align-items: flex-end; gap: 3px; }
.m-bars b { width: 5px; border-radius: 1.5px; background: var(--m-bar); }
.m-bars b:nth-child(1) { height: 45%; }
.m-bars b:nth-child(2) { height: 100%; }
.m-bars b:nth-child(3) { height: 65%; }
.m-bars b:nth-child(4) { height: 85%; }
.m-card { position: absolute; left: 9px; right: 8px; bottom: 7px; height: 13px; border-radius: 3px; background: var(--m-card); }
/* 顶部导航的示意 */
.mini.top { flex-direction: column; }
.top .m-nav { width: 100%; height: 14px; flex-direction: row; align-items: center; gap: 4px; padding: 0 8px; }
.top .m-nav b { width: 14px; height: 4px; }
.top .m-dot { top: 6px; }
.top .m-bars { top: 6px; height: 16px; }
.top .m-card { height: 11px; bottom: 6px; }
</style>
