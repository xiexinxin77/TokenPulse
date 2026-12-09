<script setup>
defineProps({
  title: {
    type: String,
    required: true
  },
  milestone: {
    type: String,
    required: true
  }
})
</script>

<template>
  <section class="placeholder card">
    <h1>{{ title }}</h1>
    <p>该视图将在里程碑 {{ milestone }} 接入真实数据后开放。</p>
  </section>
</template>

<style scoped>
.card {
  background: var(--surface);
  border: 1px solid var(--border);
  border-radius: 10px;
  padding: 28px 24px;
}

h1 {
  margin: 0 0 8px;
  font-size: 18px;
  font-weight: 600;
}

p {
  margin: 0;
  color: var(--text2);
}
</style>
