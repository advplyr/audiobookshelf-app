import { Capacitor } from '@capacitor/core'

// Server address replacement for WebView requests (<img>, PDF, ebooks)
const IOS_MEDIA_PROXY_PREFIX = 'abs-server://localhost'
const ANDROID_MEDIA_PROXY_PATH = '/_abs_server_'

// Set by the app, or not allowed as a custom header
const RESERVED_HEADER_NAMES = ['authorization', 'host', 'content-length', 'content-type', 'range', 'connection', 'transfer-encoding', 'x-refresh-token', 'user-agent', 'accept-encoding']

const HTTP_TOKEN_REGEX = /^[!#$%&'*+\-.^_`|~0-9A-Za-z]+$/
const PRINTABLE_ASCII_REGEX = /^[\x20-\x7E]+$/

export function hasCustomHeaders(customHeaders) {
  return !!customHeaders && typeof customHeaders === 'object' && Object.keys(customHeaders).length > 0
}

// Both platforms follow redirects with the custom headers, so redirects are not followed when they are sent
export function shouldDisableRedirects(customHeaders) {
  return hasCustomHeaders(customHeaders)
}

export function getMediaProxyPrefix() {
  if (Capacitor.getPlatform() === 'ios') return IOS_MEDIA_PROXY_PREFIX
  return `${window.location.origin}${ANDROID_MEDIA_PROXY_PATH}`
}

export function isIosMediaProxyUrl(url) {
  return typeof url === 'string' && url.startsWith(IOS_MEDIA_PROXY_PREFIX)
}

// Server URL for an iOS media proxy URL, other URLs are returned unchanged
export function mediaProxyUrlToServerUrl(url, serverAddress) {
  if (!isIosMediaProxyUrl(url) || !serverAddress) return url
  return `${serverAddress}${url.slice(IOS_MEDIA_PROXY_PREFIX.length)}`
}

// App headers win over custom headers with the same name
export function mergeHeaders(customHeaders, appHeaders = {}) {
  const appNames = Object.keys(appHeaders).map((name) => name.toLowerCase())
  const merged = {}
  for (const [name, value] of Object.entries(customHeaders || {})) {
    const lower = name.toLowerCase()
    if (RESERVED_HEADER_NAMES.includes(lower) || appNames.includes(lower)) continue
    merged[name] = value
  }
  return { ...merged, ...appHeaders }
}

// Custom headers are only sent to the server address (scheme, host, port and base path)
export function isUrlOnServer(url, serverAddress) {
  try {
    const target = new URL(url)
    const server = new URL(serverAddress)
    if (target.protocol !== server.protocol || target.host !== server.host) return false
    const basePath = server.pathname.replace(/\/$/, '')
    if (!basePath) return true
    return target.pathname === basePath || target.pathname.startsWith(`${basePath}/`)
  } catch (error) {
    return false
  }
}

export function getRequestHeaders(serverConnectionConfig, url, appHeaders = {}) {
  if (!hasCustomHeaders(serverConnectionConfig?.customHeaders) || !isUrlOnServer(url, serverConnectionConfig.address)) {
    return appHeaders
  }
  return mergeHeaders(serverConnectionConfig.customHeaders, appHeaders)
}

/**
 * Validates a custom header entered by the user.
 * @param {string} rawName
 * @param {string} rawValue
 * @param {string[]} [otherNames=[]] names of the other custom headers (the one being edited excluded)
 * @returns {{ name?: string, value?: string, error?: 'name'|'reserved'|'duplicate'|'value' }}
 */
export function validateCustomHeader(rawName, rawValue, otherNames = []) {
  const name = (rawName || '').trim()
  const value = (rawValue || '').trim()
  if (!name || !HTTP_TOKEN_REGEX.test(name)) return { error: 'name' }
  const lower = name.toLowerCase()
  if (RESERVED_HEADER_NAMES.includes(lower)) return { error: 'reserved' }
  if (otherNames.some((other) => other.toLowerCase() === lower)) return { error: 'duplicate' }
  if (!value || !PRINTABLE_ASCII_REGEX.test(value)) return { error: 'value' }
  return { name, value }
}
