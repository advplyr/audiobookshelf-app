// Helpers for browsing downloaded books while the server is unreachable.
//
// Input items are LocalLibraryItem objects as returned by $db.getLocalLibraryItems('book').
// Filter values use the same encoding as the server-backed library (see encode/decode in
// plugins/init.client.js), so FilterModal builds its sublists the same way online and offline.

/**
 * Keep only books that were downloaded from a server library item.
 * Items imported from device folders have no libraryItemId and are not part of the library.
 * When a server connection id is given, only that server's downloads are kept.
 */
export function selectServerBooks(items, serverConnectionConfigId) {
  return (items || []).filter((item) => {
    if (!item || !item.libraryItemId) return false
    if (item.mediaType !== 'book') return false
    if (serverConnectionConfigId && item.serverConnectionConfigId !== serverConnectionConfigId) return false
    return true
  })
}

export function decodeFilterValue(value) {
  try {
    return Buffer.from(decodeURIComponent(value), 'base64').toString()
  } catch (error) {
    return null
  }
}

const metadataOf = (item) => item?.media?.metadata || {}

const namesOf = (list) => (list || []).map((entry) => (typeof entry === 'string' ? entry : entry?.name)).filter(Boolean)

export function getAuthorNames(item) {
  const names = namesOf(metadataOf(item).authors)
  if (!names.length && metadataOf(item).authorName) return [metadataOf(item).authorName]
  return names
}

export function getSeriesNames(item) {
  const metadata = metadataOf(item)
  const names = namesOf(metadata.series)
  if (names.length) return names
  // Server-side seriesName looks like "Series name #2"
  if (metadata.seriesName) return [metadata.seriesName.replace(/\s*#[^#]*$/, '').trim()]
  return []
}

export function getGenres(item) {
  return metadataOf(item).genres || []
}

export function getTags(item) {
  return item?.media?.tags || []
}

export function getNarrators(item) {
  return metadataOf(item).narrators || []
}

export function getLanguages(item) {
  const language = metadataOf(item).language
  return language ? [language] : []
}

export function getTotalSize(item) {
  return (item?.localFiles || []).reduce((total, file) => total + (file.size || 0), 0)
}

function progressState(progress) {
  if (progress?.isFinished) return 'finished'
  if (progress?.progress > 0) return 'in-progress'
  return 'not-started'
}

function matchesProgress(progress, value) {
  switch (value) {
    case 'finished':
    case 'in-progress':
    case 'not-started':
      return progressState(progress) === value
    case 'not-finished':
      return !progress?.isFinished
    default:
      return true
  }
}

/**
 * Apply a FilterModal value (for example "genres.<encoded>", "progress.<encoded>" or "explicit").
 * Filters that cannot be evaluated offline leave the list unchanged.
 */
export function filterOfflineBooks(items, filterBy, getProgress = () => null) {
  if (!filterBy || filterBy === 'all') return items

  const dotIndex = filterBy.indexOf('.')
  const section = dotIndex === -1 ? filterBy : filterBy.slice(0, dotIndex)
  const value = dotIndex === -1 ? null : decodeFilterValue(filterBy.slice(dotIndex + 1))
  const hasValue = (list) => value !== null && list.includes(value)

  switch (section) {
    case 'genres':
      return items.filter((item) => hasValue(getGenres(item)))
    case 'tags':
      return items.filter((item) => hasValue(getTags(item)))
    case 'series':
      return items.filter((item) => hasValue(getSeriesNames(item)))
    case 'authors':
      return items.filter((item) => hasValue(getAuthorNames(item)))
    case 'narrators':
      return items.filter((item) => hasValue(getNarrators(item)))
    case 'languages':
      return items.filter((item) => hasValue(getLanguages(item)))
    case 'progress':
      return items.filter((item) => matchesProgress(getProgress(item.id), value))
    case 'ebooks':
      // Only the primary ebook is kept for local items, so "supplementary" matches nothing offline
      if (value === 'ebook') return items.filter((item) => !!item.media?.ebookFile)
      if (value === 'supplementary') return []
      return items
    case 'explicit':
      return items.filter((item) => !!metadataOf(item).explicit)
    case 'issues':
      return items.filter((item) => !!item.isInvalid)
    default:
      return items
  }
}

// Sort keys used by the server-backed library (see OrderModal.vue).
// Keys missing from this map (addedAt, birthtimeMs, mtimeMs) are not recorded on device and fall back to title.
const stripPrefix = (title) => title.replace(/^(the|a|an)\s+/i, '')

const SORT_ACCESSORS = {
  'media.metadata.title': (item, options) => {
    const title = metadataOf(item).title || ''
    return options.ignorePrefix ? stripPrefix(title) : title
  },
  'media.metadata.authorName': (item) => metadataOf(item).authorName || getAuthorNames(item).join(', '),
  'media.metadata.authorNameLF': (item) => metadataOf(item).authorNameLF || metadataOf(item).authorName || getAuthorNames(item).join(', '),
  'media.metadata.publishedYear': (item) => Number(metadataOf(item).publishedYear) || 0,
  'media.duration': (item) => item.media?.duration || 0,
  'media.numTracks': (item) => item.media?.numTracks || 0,
  size: (item) => getTotalSize(item),
  progress: (item, options) => options.getProgress(item.id)?.progress || 0,
  'progress.createdAt': (item, options) => options.getProgress(item.id)?.startedAt || 0,
  'progress.finishedAt': (item, options) => options.getProgress(item.id)?.finishedAt || 0
}

function compareValues(a, b) {
  if (typeof a === 'number' && typeof b === 'number') return a - b
  return String(a).localeCompare(String(b), undefined, { numeric: true, sensitivity: 'base' })
}

/**
 * Sort books the way the server would for the same OrderModal key.
 * Returns a new array; "random" keeps the stored order.
 */
export function sortOfflineBooks(items, orderBy, desc = false, options = {}) {
  if (orderBy === 'random') return [...items]

  const supported = SORT_ACCESSORS[orderBy]
  // Keys not recorded on device fall back to title A-Z, even when the list is set to descending
  const accessor = supported || SORT_ACCESSORS['media.metadata.title']
  const sortOptions = { ignorePrefix: !!options.ignorePrefix, getProgress: options.getProgress || (() => null) }
  const direction = supported && desc ? -1 : 1

  return items
    .map((item) => ({ item, value: accessor(item, sortOptions) }))
    .sort((a, b) => direction * compareValues(a.value, b.value))
    .map((entry) => entry.item)
}

/**
 * Build the FilterModal data (same shape as the server's filterdata) from local books.
 * Authors and series use their name as id because local items have no server ids for them.
 */
export function buildOfflineFilterData(items) {
  const uniqueNames = (getter) => [...new Set((items || []).flatMap((item) => getter(item)).filter(Boolean))].sort((a, b) => a.localeCompare(b))
  const uniqueObjects = (getter) => uniqueNames(getter).map((name) => ({ id: name, name }))

  return {
    genres: uniqueNames(getGenres),
    tags: uniqueNames(getTags),
    series: uniqueObjects(getSeriesNames),
    authors: uniqueObjects(getAuthorNames),
    narrators: uniqueNames(getNarrators),
    languages: uniqueNames(getLanguages)
  }
}

/**
 * Shape a local book so BookCard can render it like a server item.
 */
export function toOfflineBookEntity(item) {
  return { ...item, isLocal: true, size: getTotalSize(item) }
}
