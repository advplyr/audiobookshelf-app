<template>
  <div class="w-full p-4">
    <h1 class="text-xl mb-2 font-semibold">{{ $strings.HeaderContinueListening }}</h1>

    <p v-if="!inProgressProgress.length && !loading" class="text-sm text-fg-muted">{{ $strings.LabelNoContinueListening }}</p>

    <template v-for="row in rows">
      <tables-podcast-latest-episode-row :episode="row.episode" :library-item-id="row.mp.libraryItemId" :key="row.mp.episodeId" @addToPlaylist="addEpisodeToPlaylist" />
    </template>
  </div>
</template>

<script>
export default {
  data() {
    return {
      loading: false,
      lastError: null,
      localMp: null,
      episodeMap: {}
    }
  },
  computed: {
    mpList() {
      return this.localMp || this.$store.state.user?.mediaProgress || []
    },
    mpCount() {
      return this.mpList.length
    },
    storeMpCount() {
      return (this.$store.state.user?.mediaProgress || []).length
    },
    mappedCount() {
      return Object.keys(this.episodeMap).length
    },
    inProgressProgress() {
      const mp = this.mpList
      return mp
        .filter((p) => p.episodeId && !p.isFinished && (p.currentTime > 0 || p.progress > 0))
        .sort((a, b) => (b.lastUpdate || 0) - (a.lastUpdate || 0))
    },
    rows() {
      return this.inProgressProgress
        .filter((p) => this.episodeMap[p.episodeId])
        .map((p) => ({ mp: p, episode: this.episodeMap[p.episodeId] }))
    }
  },
  watch: {
    inProgressProgress() {
      this.loadEpisodes()
    }
  },
  mounted() {
    this.loadEpisodes()
    if (!this.mpCount) this.refreshMediaProgress()
  },
  methods: {
    async refreshMediaProgress(attempt = 0) {
      const me = await this.$nativeHttp.get('/api/me').catch((error) => {
        console.error('Failed to get /api/me', error)
        this.lastError = String(error?.message || error)
        return null
      })
      if (me) {
        this.localMp = me.mediaProgress || []
        this.$store.commit('user/setUser', me)
      } else if (attempt < 3) {
        setTimeout(() => this.refreshMediaProgress(attempt + 1), 1200)
      }
    },
    async addEpisodeToPlaylist(episode) {
      const libraryItem = await this.$nativeHttp.get(`/api/items/${episode.libraryItemId}`).catch((error) => {
        console.error('Failed to get library item', error)
        this.$toast.error('Failed to get library item')
        return null
      })
      if (!libraryItem) return

      this.$store.commit('globals/setSelectedPlaylistItems', [{ libraryItem, episode }])
      this.$store.commit('globals/setShowPlaylistsAddCreateModal', true)
    },
    async loadEpisodes() {
      const missing = this.inProgressProgress.filter((p) => !this.episodeMap[p.episodeId])
      if (!missing.length) return
      this.loading = true
      for (const p of missing) {
        // eslint-disable-next-line no-await-in-loop
        const libraryItem = await this.$nativeHttp.get(`/api/items/${p.libraryItemId}`).catch((error) => {
          console.error('Failed to get library item', error)
          this.lastError = String(error?.message || error)
          return null
        })
        const episode = libraryItem?.media?.episodes?.find((e) => e.id === p.episodeId)
        if (episode) {
          episode.podcast = libraryItem.media
          this.$set(this.episodeMap, p.episodeId, episode)
        }
      }
      this.loading = false
    }
  }
}
</script>