<template>
  <div class="inline-flex toggle-btn-wrapper shadow-md">
    <button v-for="(item, index) in items" :key="`${name}-${index}`" type="button" class="toggle-btn outline-none relative border border-border px-4 py-1" :class="{ selected: item.value === value }" @click.stop="clickBtn(item.value)">
      {{ item.text }}
    </button>
  </div>
</template>

<script>
export default {
  props: {
    name: String,
    value: [String, Number, Boolean],
    items: {
      type: Array,
      default: Object
    }
  },
  data() {
    return {}
  },
  computed: {},
  methods: {
    clickBtn(value) {
      this.$emit('input', value)
    }
  },
  mounted() {}
}
</script>

<style scoped>
.toggle-btn-wrapper .toggle-btn:first-child {
  border-start-start-radius: 0.375rem /* 6px */;
  border-end-start-radius: 0.375rem /* 6px */;
}
.toggle-btn-wrapper .toggle-btn:last-child {
  border-start-end-radius: 0.375rem /* 6px */;
  border-end-end-radius: 0.375rem /* 6px */;
}
.toggle-btn-wrapper .toggle-btn:first-child::before {
  border-start-start-radius: 0.375rem /* 6px */;
  border-end-start-radius: 0.375rem /* 6px */;
}
.toggle-btn-wrapper .toggle-btn:last-child::before {
  border-start-end-radius: 0.375rem /* 6px */;
  border-end-end-radius: 0.375rem /* 6px */;
}

.toggle-btn-wrapper .toggle-btn:not(:first-child) {
  margin-inline-start: -1px;
}
.toggle-btn {
  background-color: rgb(var(--color-bg-toggle));
  color: rgb(var(--color-fg) / 0.5);
}
.toggle-btn.selected {
  background-color: rgb(var(--color-bg-toggle-selected));
  color: rgb(var(--color-fg));
}
</style>