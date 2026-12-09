import test from 'node:test'
import assert from 'node:assert/strict'
import { fetchSeriesBooks } from './fetchSeriesBooks.js'

test('fetchSeriesBooks returns null when the HTTP request fails', async () => {
  const books = await fetchSeriesBooks(
    async () => {
      throw new Error('network')
    },
    (id) => `enc-${id}`,
    'lib-1',
    'series-a'
  )
  assert.equal(books, null)
})

test('fetchSeriesBooks returns an empty array when the series has no items', async () => {
  const books = await fetchSeriesBooks(
    async () => ({ results: [], total: 0 }),
    (id) => `enc-${id}`,
    'lib-1',
    'series-a'
  )
  assert.deepEqual(books, [])
})

test('fetchSeriesBooks pages until all results are loaded', async () => {
  const calls = []
  const books = await fetchSeriesBooks(
    async (url) => {
      calls.push(url)
      if (url.includes('page=0')) {
        return { results: [{ id: 'b1', media: { numTracks: 1 } }], total: 2 }
      }
      return { results: [{ id: 'b2', media: { numTracks: 1 } }], total: 2 }
    },
    (id) => `enc-${id}`,
    'lib-1',
    'series-a'
  )
  assert.equal(calls.length, 2)
  assert.deepEqual(books.map((b) => b.id), ['b1', 'b2'])
})

test('fetchSeriesBooks uses encodeSeriesId in the filter query', async () => {
  let seenUrl = ''
  await fetchSeriesBooks(
    async (url) => {
      seenUrl = url
      return { results: [], total: 0 }
    },
    (id) => `b64(${id})`,
    'lib-1',
    'uuid-series-id'
  )
  assert.match(seenUrl, /filter=series\.b64\(uuid-series-id\)/)
})