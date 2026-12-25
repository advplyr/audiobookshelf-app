<template>
  <div class="w-full h-full"></div>
</template>

<script>
export default {
  async asyncData({ redirect, app }) {
    let lastTab = null
    try {
      if (await app.$localStore.getRememberLastTab()) {
        lastTab = await app.$localStore.getLastTab()
      }
    } catch (error) {
      console.error('Failed to load last tab', error)
    }
    return redirect(lastTab || '/bookshelf')
  },
  data() {
    return {}
  },
  computed: {},
  methods: {}
}
</script>
