// Run with: node --experimental-default-type=module --test tests/
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { selectServerBooks, filterOfflineBooks, sortOfflineBooks, buildOfflineFilterData, toOfflineBookEntity, decodeFilterValue } from '../utils/offlineBooks.js'

// Same encoding as plugins/init.client.js
const encode = (text) => encodeURIComponent(Buffer.from(text).toString('base64'))

const book = (id, overrides = {}) => ({
  id: `local_${id}`,
  libraryItemId: id,
  mediaType: 'book',
  serverConnectionConfigId: 'srv-1',
  isInvalid: false,
  localFiles: [{ id: `${id}-f`, size: 100 }],
  media: {
    metadata: {
      title: `Title ${id}`,
      authorName: 'Default Author',
      authors: [{ id: 'a-default', name: 'Default Author' }],
      narrators: [],
      genres: [],
      publishedYear: '2001',
      language: 'English',
      explicit: false,
      series: [],
      seriesName: null
    },
    tags: [],
    duration: 3600,
    numTracks: 1,
    ebookFile: null
  },
  ...overrides
})

const books = [
  book('b1', { media: { ...book('b1').media, metadata: { ...book('b1').media.metadata, title: 'The Hobbit', authorName: 'Tolkien', authors: [{ id: 'tolkien', name: 'Tolkien' }], genres: ['Fantasy', 'Adventure'], tags: [], series: [{ id: 'mid', name: 'Middle-earth', sequence: '0' }], publishedYear: '1937', narrators: ['Andy Serkis'] } }, localFiles: [{ id: 'x', size: 500 }] }),
  book('b2', { media: { ...book('b2').media, metadata: { ...book('b2').media.metadata, title: 'Dune', authorName: 'Herbert', authors: [{ id: 'herbert', name: 'Herbert' }], genres: ['Science Fiction'], seriesName: 'Dune #1', publishedYear: '1965', explicit: true }, tags: ['classic'], duration: 90000, ebookFile: { ino: '1', ebookFormat: 'epub' } }, localFiles: [{ id: 'y', size: 900 }] }),
  book('b3', { media: { ...book('b3').media, metadata: { ...book('b3').media.metadata, title: 'A Brief History', authorName: 'Hawking', authors: [{ id: 'hawking', name: 'Hawking' }], genres: ['Science'], language: 'French', publishedYear: '1988' }, duration: 1200 }, localFiles: [{ id: 'z', size: 200 }], isInvalid: true })
]

// Progress keyed by local item id, like globals/localMediaProgress
const progressById = {
  local_b1: { localLibraryItemId: 'local_b1', isFinished: true, progress: 1, startedAt: 10, finishedAt: 50 },
  local_b2: { localLibraryItemId: 'local_b2', isFinished: false, progress: 0.4, startedAt: 30, finishedAt: null }
}
const getProgress = (id) => progressById[id] || null

const ids = (list) => list.map((item) => item.libraryItemId)

test('selectServerBooks keeps only downloads of library items, scoped to the server when known', () => {
  const mixed = [book('b1'), book('b2', { serverConnectionConfigId: 'srv-2' }), book('b3', { libraryItemId: null }), book('p1', { mediaType: 'podcast' })]
  assert.deepEqual(ids(selectServerBooks(mixed, 'srv-1')), ['b1'])
  assert.deepEqual(ids(selectServerBooks(mixed, null)), ['b1', 'b2'])
  assert.deepEqual(selectServerBooks(null, 'srv-1'), [])
})

test('decodeFilterValue reverses the FilterModal encoding and rejects garbage', () => {
  assert.equal(decodeFilterValue(encode('Science Fiction')), 'Science Fiction')
  assert.equal(decodeFilterValue('%%%'), null)
})

test('filterOfflineBooks: all and unknown filters leave the list unchanged', () => {
  assert.equal(filterOfflineBooks(books, 'all'), books)
  assert.equal(filterOfflineBooks(books, ''), books)
  assert.equal(filterOfflineBooks(books, 'feed-open'), books)
})

test('filterOfflineBooks: metadata sublists match by value', () => {
  assert.deepEqual(ids(filterOfflineBooks(books, `genres.${encode('Fantasy')}`)), ['b1'])
  assert.deepEqual(ids(filterOfflineBooks(books, `tags.${encode('classic')}`)), ['b2'])
  assert.deepEqual(ids(filterOfflineBooks(books, `series.${encode('Dune')}`)), ['b2'])
  assert.deepEqual(ids(filterOfflineBooks(books, `series.${encode('Middle-earth')}`)), ['b1'])
  assert.deepEqual(ids(filterOfflineBooks(books, `authors.${encode('Herbert')}`)), ['b2'])
  assert.deepEqual(ids(filterOfflineBooks(books, `narrators.${encode('Andy Serkis')}`)), ['b1'])
  assert.deepEqual(ids(filterOfflineBooks(books, `languages.${encode('French')}`)), ['b3'])
  assert.deepEqual(ids(filterOfflineBooks(books, `genres.${encode('Poetry')}`)), [])
})

test('filterOfflineBooks: progress uses local progress, not the server', () => {
  assert.deepEqual(ids(filterOfflineBooks(books, `progress.${encode('finished')}`, getProgress)), ['b1'])
  assert.deepEqual(ids(filterOfflineBooks(books, `progress.${encode('in-progress')}`, getProgress)), ['b2'])
  assert.deepEqual(ids(filterOfflineBooks(books, `progress.${encode('not-started')}`, getProgress)), ['b3'])
  assert.deepEqual(ids(filterOfflineBooks(books, `progress.${encode('not-finished')}`, getProgress)), ['b2', 'b3'])
})

test('filterOfflineBooks: flags and ebooks', () => {
  assert.deepEqual(ids(filterOfflineBooks(books, 'explicit')), ['b2'])
  assert.deepEqual(ids(filterOfflineBooks(books, 'issues')), ['b3'])
  assert.deepEqual(ids(filterOfflineBooks(books, `ebooks.${encode('ebook')}`)), ['b2'])
  assert.deepEqual(filterOfflineBooks(books, `ebooks.${encode('supplementary')}`), [])
})

test('sortOfflineBooks: title ascending and descending, numeric-aware, input not mutated', () => {
  const input = [book('n10', { media: { ...book('n10').media, metadata: { ...book('n10').media.metadata, title: 'Part 10' } } }), book('n2', { media: { ...book('n2').media, metadata: { ...book('n2').media.metadata, title: 'Part 2' } } })]
  const before = ids(input)
  assert.deepEqual(ids(sortOfflineBooks(input, 'media.metadata.title')).length, 2)
  assert.deepEqual(
    sortOfflineBooks(input, 'media.metadata.title').map((i) => i.media.metadata.title),
    ['Part 2', 'Part 10']
  )
  assert.deepEqual(
    sortOfflineBooks(input, 'media.metadata.title', true).map((i) => i.media.metadata.title),
    ['Part 10', 'Part 2']
  )
  assert.deepEqual(ids(input), before)
})

test('sortOfflineBooks: ignores leading articles only when asked', () => {
  const titled = (id, title) => book(id, { media: { ...book(id).media, metadata: { ...book(id).media.metadata, title } } })
  const items = [titled('x1', 'The Apple'), titled('x2', 'Banana')]
  assert.deepEqual(
    sortOfflineBooks(items, 'media.metadata.title').map((i) => i.media.metadata.title),
    ['Banana', 'The Apple']
  )
  assert.deepEqual(
    sortOfflineBooks(items, 'media.metadata.title', false, { ignorePrefix: true }).map((i) => i.media.metadata.title),
    ['The Apple', 'Banana']
  )
})

test('sortOfflineBooks: year, size, duration, progress and started-date keys', () => {
  assert.deepEqual(ids(sortOfflineBooks(books, 'media.metadata.publishedYear')), ['b1', 'b2', 'b3'])
  assert.deepEqual(ids(sortOfflineBooks(books, 'size', true)), ['b2', 'b1', 'b3'])
  assert.deepEqual(ids(sortOfflineBooks(books, 'media.duration')), ['b3', 'b1', 'b2'])
  assert.deepEqual(ids(sortOfflineBooks(books, 'progress', true, { getProgress })), ['b1', 'b2', 'b3'])
  assert.deepEqual(ids(sortOfflineBooks(books, 'progress.createdAt', true, { getProgress })), ['b2', 'b1', 'b3'])
})

test('sortOfflineBooks: keys not recorded on device fall back to title, random keeps order', () => {
  const byTitle = sortOfflineBooks(books, 'media.metadata.title').map((i) => i.media.metadata.title)
  assert.deepEqual(
    sortOfflineBooks(books, 'addedAt').map((i) => i.media.metadata.title),
    byTitle
  )
  // Descending "date added" must not reverse the title fallback
  assert.deepEqual(
    sortOfflineBooks(books, 'addedAt', true).map((i) => i.media.metadata.title),
    byTitle
  )
  assert.deepEqual(ids(sortOfflineBooks(books, 'random')), ['b1', 'b2', 'b3'])
})

test('buildOfflineFilterData: unique, sorted, shaped like server filterdata', () => {
  const data = buildOfflineFilterData([...books, book('b4', { media: { ...book('b4').media, metadata: { ...book('b4').media.metadata, genres: ['Fantasy'], authors: [{ id: 'tolkien', name: 'Tolkien' }] } } })])
  assert.deepEqual(data.genres, ['Adventure', 'Fantasy', 'Science', 'Science Fiction'])
  assert.deepEqual(data.tags, ['classic'])
  assert.deepEqual(data.series, [
    { id: 'Dune', name: 'Dune' },
    { id: 'Middle-earth', name: 'Middle-earth' }
  ])
  assert.deepEqual(
    data.authors.map((a) => a.name),
    ['Hawking', 'Herbert', 'Tolkien']
  )
  assert.deepEqual(data.narrators, ['Andy Serkis'])
  assert.deepEqual(data.languages, ['English', 'French'])
})

test('buildOfflineFilterData values round-trip through filterOfflineBooks', () => {
  const data = buildOfflineFilterData(books)
  for (const genre of data.genres) {
    assert.ok(filterOfflineBooks(books, `genres.${encode(genre)}`).length > 0, `genre ${genre} should match at least one book`)
  }
  for (const series of data.series) {
    assert.ok(filterOfflineBooks(books, `series.${encode(series.id)}`).length > 0, `series ${series.name} should match`)
  }
})

test('toOfflineBookEntity marks the item local and sums its size without mutating it', () => {
  const source = book('b1')
  const entity = toOfflineBookEntity(source)
  assert.equal(entity.isLocal, true)
  assert.equal(entity.size, 100)
  assert.equal(source.isLocal, undefined)
  assert.equal(source.size, undefined)
})
