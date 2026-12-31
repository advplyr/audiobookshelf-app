const pkg = require('./package.json')

// iOS 14.0 has no inset-inline-* (14.5+) and no logical corner radii (15+), so Safari drops those declarations.
// After each rule that uses them, add physical fallbacks inside @supports not (...). Each side is scoped on its own:
// the LTR rule only applies outside [dir="rtl"], the RTL rule only inside it, so no side resets the other.
const IOS14_LOGICAL_SIDES = {
  'inset-inline-start': { test: 'inset-inline-start', ltr: 'left', rtl: 'right' },
  'inset-inline-end': { test: 'inset-inline-start', ltr: 'right', rtl: 'left' },
  'border-start-start-radius': { test: 'border-start-start-radius', ltr: 'border-top-left-radius', rtl: 'border-top-right-radius' },
  'border-start-end-radius': { test: 'border-start-start-radius', ltr: 'border-top-right-radius', rtl: 'border-top-left-radius' },
  'border-end-start-radius': { test: 'border-start-start-radius', ltr: 'border-bottom-left-radius', rtl: 'border-bottom-right-radius' },
  'border-end-end-radius': { test: 'border-start-start-radius', ltr: 'border-bottom-right-radius', rtl: 'border-bottom-left-radius' }
}
const LTR_COND = ':not([dir="rtl"])'
const RTL_COND = '[dir="rtl"]'

// Scope one selector to a direction: html/[dir] leading compounds get the condition inside the compound
const scopeSelector = (sel, cond, ancestor) => {
  if (/^html(?![\w-])/.test(sel)) return sel.replace(/^html/, (m) => m + cond)
  if (/^\[dir/.test(sel)) return sel.replace(/^\[dir[^\]]*\]/, (m) => m + cond)
  return `${ancestor} ${sel}`
}

// Split a shorthand value on spaces that are outside parentheses (calc() etc.)
const splitTopLevel = (value) => {
  const parts = []
  let depth = 0
  let current = ''
  for (const ch of value.trim()) {
    if (ch === '(') depth++
    else if (ch === ')') depth--
    if (depth === 0 && /\s/.test(ch)) {
      if (current) parts.push(current)
      current = ''
    } else current += ch
  }
  if (current) parts.push(current)
  return parts
}

const declarationsText = (map) =>
  Object.keys(map)
    .map((prop) => `${prop}: ${map[prop]}`)
    .join('; ')

const ios14LogicalFallback = () => ({
  postcssPlugin: 'ios14-logical-fallback',
  OnceExit(root) {
    const rules = []
    root.walkRules((rule) => {
      if (rule.parent && rule.parent.type === 'atrule' && /keyframes$/i.test(rule.parent.name)) return
      rules.push(rule)
    })
    for (const rule of rules) {
      const groups = {}
      for (const decl of rule.nodes) {
        if (decl.type !== 'decl') continue
        const prop = decl.prop.toLowerCase()
        const imp = decl.important ? ' !important' : ''
        let items = []
        if (prop === 'inset-inline') {
          const [start, end = start] = splitTopLevel(decl.value)
          if (start !== undefined) items = [['inset-inline-start', start], ['inset-inline-end', end]]
        } else if (Object.prototype.hasOwnProperty.call(IOS14_LOGICAL_SIDES, prop)) {
          items = [[prop, decl.value]]
        }
        for (const [logical, value] of items) {
          const side = IOS14_LOGICAL_SIDES[logical]
          groups[side.test] = groups[side.test] || []
          groups[side.test].push({ side, value, imp })
        }
      }
      const ltrSelector = rule.selectors.map((s) => scopeSelector(s, LTR_COND, `html${LTR_COND}`)).join(', ')
      const rtlSelector = rule.selectors.map((s) => scopeSelector(s, RTL_COND, RTL_COND)).join(', ')
      const css = Object.keys(groups).map((test) => {
        const ltrRules = groups[test].map(({ side, value, imp }) => `${ltrSelector} { ${side.ltr}: ${value}${imp} }`)
        const rtlRules = groups[test].map(({ side, value, imp }) => `${rtlSelector} { ${side.rtl}: ${value}${imp} }`)
        return `@supports not (${test}: 0) { ${ltrRules.join(' ')} ${rtlRules.join(' ')} }`
      })
      if (css.length) rule.after(css.join(' '))
    }
  }
})
ios14LogicalFallback.postcss = true

export default {
  ssr: false,
  target: 'static',
  telemetry: false,
  env: {
    PROD: '1',
    ANDROID_APP_URL: 'https://play.google.com/store/apps/details?id=com.audiobookshelf.app',
    IOS_APP_URL: ''
  },

  publicRuntimeConfig: {
    version: pkg.version
  },

  head: {
    title: 'Audiobookshelf',
    htmlAttrs: {
      lang: 'en'
    },
    meta: [{ charset: 'utf-8' }, { name: 'viewport', content: 'viewport-fit=cover, width=device-width, initial-scale=1, user-scalable=no, maximum-scale=1' }, { hid: 'description', name: 'description', content: '' }, { name: 'format-detection', content: 'telephone=no' }],
    script: [
      {
        src: '/libs/sortable.js'
      }
    ],
    link: [{ rel: 'icon', type: 'image/x-icon', href: '/favicon.ico' }]
  },

  css: ['@/assets/tailwind.css', '@/assets/app.css'],

  plugins: ['@/plugins/server.js', '@/plugins/db.js', '@/plugins/localStore.js', '@/plugins/init.client.js', '@/plugins/axios.js', '@/plugins/capacitor/index.js', '@/plugins/capacitor/AbsAudioPlayer.js', '@/plugins/nativeHttp.js', '@/plugins/toast.js', '@/plugins/constants.js', '@/plugins/haptics.js', '@/plugins/i18n.js'],

  components: true,

  modules: ['@nuxtjs/axios'],

  axios: {},

  build: {
    postcss: {
      postcssOptions: {
        plugins: {
          tailwindcss: {},
          autoprefixer: {},
          // Keep logical properties (start/end) for RTL
          'postcss-preset-env': {
            features: {
              'logical-properties-and-values': false
            }
          }
        }
      }
    },
    babel: {
      plugins: [['@babel/plugin-proposal-private-property-in-object', { loose: true }]]
    },
    // Nuxt resolves object-form postcss plugins by name, so the inline plugin is appended to the resolved list here
    extend(config) {
      let attached = 0
      const visit = (rule) => {
        if (!rule || typeof rule !== 'object') return
        ;[].concat(rule.oneOf || [], rule.rules || []).forEach(visit)
        ;[].concat(rule.use || []).forEach((use) => {
          const plugins = use && typeof use === 'object' && /postcss-loader/.test(use.loader || '') && use.options && use.options.postcssOptions && use.options.postcssOptions.plugins
          if (!Array.isArray(plugins)) return
          attached++
          if (!plugins.includes(ios14LogicalFallback)) plugins.push(ios14LogicalFallback)
        })
      }
      config.module.rules.forEach(visit)
      if (!attached) console.warn('[nuxt.config] iOS 14 logical-property fallback was not attached: postcss-loader options not found')
    }
  }
}
