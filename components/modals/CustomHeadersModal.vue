<template>
  <modals-modal v-model="show" :width="'90%'" :max-width="'420px'" height="100%">
    <template #outer>
      <div class="absolute top-5 start-4 z-40">
        <p class="text-white text-2xl truncate">{{ $strings.HeaderCustomHeaders }}</p>
      </div>
    </template>
    <div class="w-full h-full overflow-hidden absolute top-0 left-0 flex items-center justify-center" @click="show = false">
      <div ref="container" class="w-full rounded-lg bg-primary border border-white border-opacity-20 overflow-y-auto overflow-x-hidden" style="max-height: 80vh" @click.stop>
        <div class="w-full h-full p-4" v-if="showAddHeader">
          <div class="mb-4">
            <ui-icon-btn icon="arrow_back" borderless class="rtl:-scale-x-100" @click="closeForm" />
          </div>
          <form @submit.prevent="submitForm">
            <ui-text-input-with-label v-model="newHeaderKey" :label="$strings.LabelName" dir="ltr" class="mb-2" />
            <ui-text-input-with-label v-model="newHeaderValue" :label="$strings.LabelValue" dir="ltr" class="mb-4" />
            <p v-if="formError" class="text-error text-sm mb-4">{{ formErrorText }}</p>

            <ui-btn type="submit" class="w-full">{{ $strings.ButtonSave }}</ui-btn>
          </form>
        </div>
        <div class="w-full h-full p-4" v-else>
          <template v-for="[key, value] in headerEntries">
            <div :key="key" class="w-full rounded-lg bg-white bg-opacity-5 py-2 pl-4 pr-12 relative mb-2 cursor-pointer" dir="ltr" @click="editHeader(key)">
              <p class="text-base font-semibold text-gray-200 leading-5 break-all">{{ key }}</p>
              <p class="text-sm text-gray-400 break-all">{{ value }}</p>

              <div class="absolute top-0 bottom-0 right-0 h-full p-4 flex items-center justify-center text-error">
                <button type="button" @click.stop="confirmRemoveHeader(key)"><span class="material-symbols text-lg">delete</span></button>
              </div>
            </div>
          </template>
          <p v-if="!headerEntries.length" class="py-4 text-center">{{ $strings.MessageNoCustomHeaders }}</p>

          <div class="w-full flex justify-center pt-4">
            <ui-btn @click="addHeader" class="w-full">{{ $strings.ButtonAddCustomHeader }}</ui-btn>
          </div>
        </div>
      </div>
    </div>
  </modals-modal>
</template>

<script>
import { Dialog } from '@capacitor/dialog'
import { validateCustomHeader } from '@/utils/customHeaders'

export default {
  props: {
    value: Boolean,
    customHeaders: {
      type: Object,
      default: null
    }
  },
  data() {
    return {
      newHeaderKey: '',
      newHeaderValue: '',
      // Name of the header being edited, null when adding a new one
      editingKey: null,
      formError: null,
      headersCopy: {},
      showAddHeader: false
    }
  },
  watch: {
    show(val) {
      if (val) this.init()
    }
  },
  computed: {
    show: {
      get() {
        return this.value
      },
      set(val) {
        this.$emit('input', val)
      }
    },
    headerEntries() {
      return Object.entries(this.headersCopy)
    },
    formErrorText() {
      const messages = {
        name: this.$strings.MessageHeaderNameInvalid,
        reserved: this.$strings.MessageHeaderNameReserved,
        duplicate: this.$strings.MessageHeaderNameDuplicate,
        value: this.$strings.MessageHeaderValueInvalid
      }
      return messages[this.formError] || ''
    }
  },
  methods: {
    init() {
      this.showAddHeader = false
      this.resetForm()
      this.headersCopy = { ...this.customHeaders }
    },
    resetForm() {
      this.newHeaderKey = ''
      this.newHeaderValue = ''
      this.editingKey = null
      this.formError = null
    },
    addHeader() {
      this.resetForm()
      this.showAddHeader = true
    },
    editHeader(key) {
      this.resetForm()
      this.editingKey = key
      this.newHeaderKey = key
      this.newHeaderValue = this.headersCopy[key]
      this.showAddHeader = true
    },
    closeForm() {
      this.resetForm()
      this.showAddHeader = false
    },
    submitForm() {
      const otherNames = Object.keys(this.headersCopy).filter((name) => name !== this.editingKey)
      const result = validateCustomHeader(this.newHeaderKey, this.newHeaderValue, otherNames)
      if (result.error) {
        this.formError = result.error
        return
      }

      let updated
      if (this.editingKey === null) {
        updated = { ...this.headersCopy, [result.name]: result.value }
      } else {
        updated = Object.fromEntries(this.headerEntries.map(([name, value]) => (name === this.editingKey ? [result.name, result.value] : [name, value])))
      }
      this.setHeaders(updated)
      this.closeForm()
    },
    async confirmRemoveHeader(key) {
      const { value } = await Dialog.confirm({
        title: this.$strings.HeaderConfirm,
        message: this.$strings.MessageConfirmDeleteCustomHeader
      })
      if (!value) return

      const updated = { ...this.headersCopy }
      delete updated[key]
      this.setHeaders(updated)
    },
    setHeaders(headers) {
      this.headersCopy = headers
      this.$emit('update:customHeaders', { ...headers })
    }
  }
}
</script>
