import test from 'node:test'
import assert from 'node:assert/strict'
import {
  applySeriesPlay,
  emptyActivity,
  recordSeriesPlay,
  seriesIdsFromPlay
} from './continueSeriesActivity.js'

test('seriesIdsFromPlay returns every series on a book', () => {
  const ids = seriesIdsFromPlay({
    mediaType: 'book',
    series: [
      { id: 'a', name: 'A' },
      { id: 'b', name: 'B' }
    ]
  })
  assert.deepEqual(ids, ['a', 'b'])
})

test('seriesIdsFromPlay ignores podcasts', () => {
  assert.deepEqual(seriesIdsFromPlay({ mediaType: 'podcast', series: [{ id: 'x' }] }), [])
})

test('applySeriesPlay does not let an older write replace a newer play', () => {
  let state = applySeriesPlay(emptyActivity(), {
    libraryId: 'lib',
    seriesIds: ['s1'],
    libraryItemId: 'newer-book',
    playedAt: 500
  })
  state = applySeriesPlay(state, {
    libraryId: 'lib',
    seriesIds: ['s1', 's2'],
    libraryItemId: 'older-book',
    playedAt: 100
  })
  const list = state.byLibrary.lib
  assert.equal(list.find((r) => r.seriesId === 's1').lastPlayedAt, 500)
  assert.equal(list.find((r) => r.seriesId === 's1').lastLibraryItemId, 'newer-book')
  assert.equal(list.find((r) => r.seriesId === 's2').lastLibraryItemId, 'older-book')
})

test('applySeriesPlay records all series and dedupes by seriesId', () => {
  let state = emptyActivity()
  state = applySeriesPlay(state, {
    libraryId: 'lib',
    seriesIds: ['s1', 's2'],
    libraryItemId: 'local_book-1',
    playedAt: 100
  })
  state = applySeriesPlay(state, {
    libraryId: 'lib',
    seriesIds: ['s1'],
    libraryItemId: 'book-1',
    playedAt: 200
  })
  const list = state.byLibrary.lib
  assert.equal(list.length, 2)
  assert.equal(list.find((r) => r.seriesId === 's1').lastPlayedAt, 200)
  assert.equal(list.find((r) => r.seriesId === 's1').lastLibraryItemId, 'book-1')
})

test('recordSeriesPlay persists through preferences stub', async () => {
  let stored = null
  const preferences = {
    async get({ key }) {
      return { value: stored }
    },
    async set({ key, value }) {
      stored = value
    }
  }
  await recordSeriesPlay(preferences, {
    libraryId: 'lib-1',
    mediaType: 'book',
    libraryItemId: 'item-1',
    series: [{ id: 'ser-1', name: 'Series' }]
  })
  const state = JSON.parse(stored)
  assert.equal(state.byLibrary['lib-1'][0].seriesId, 'ser-1')
})