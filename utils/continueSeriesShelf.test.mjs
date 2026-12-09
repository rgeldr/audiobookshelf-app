import test from 'node:test'
import assert from 'node:assert/strict'
import { emptyActivity, applySeriesPlay } from './continueSeriesActivity.js'
import { findTargetBookInSeries, mergeContinueSeriesIntoShelves } from './continueSeriesShelf.js'

const seriesBook = (id, sequence, finished = false, progress = 0) => ({
  id,
  media: {
    numTracks: 2,
    metadata: {
      series: [{ id: 'series-s', name: 'The S', sequence }]
    }
  },
  _finished: finished,
  _progress: progress
})

test('findTargetBookInSeries returns first unfinished book by sequence', () => {
  const books = [seriesBook('b1', '1', true), seriesBook('b2', '2', false, 0.5), seriesBook('b3', '3', false)]
  const getProgress = (id) => {
    const b = books.find((x) => x.id === id)
    return { isFinished: b._finished, progress: b._progress }
  }
  assert.equal(findTargetBookInSeries(books, 'series-s', getProgress).id, 'b2')
})

test('onlyShowLaterBooksInContinueSeries skips earlier unfinished books after a finish', () => {
  const books = [seriesBook('b1', '1', true), seriesBook('b2', '1', false), seriesBook('b3', '2', false)]
  const getProgress = (id) => ({ isFinished: books.find((b) => b.id === id)._finished })
  const target = findTargetBookInSeries(books, 'series-s', getProgress, { onlyShowLaterBooksInContinueSeries: true })
  assert.equal(target.id, 'b3')
})

test('merge adds in-progress series missing from server shelf', async () => {
  const books = [seriesBook('b1', '1', false, 0.2)]
  const activity = applySeriesPlay(emptyActivity(), {
    libraryId: 'lib',
    seriesIds: ['series-s'],
    libraryItemId: 'b1',
    playedAt: 5000
  })
  const shelves = [
    {
      id: 'continue-listening',
      type: 'book',
      entities: [{ id: 'b1' }]
    }
  ]
  const merged = await mergeContinueSeriesIntoShelves(shelves, {
    libraryId: 'lib',
    activity,
    getProgress: (id) => ({ isFinished: id !== 'b1', progress: 0.2 }),
    fetchSeriesBooks: async () => books,
    fetchFallbackBook: async () => null
  })
  const cs = merged.find((s) => s.id === 'continue-series')
  assert.equal(cs.entities.length, 1)
  assert.equal(cs.entities[0].id, 'b1')
})

test('merge dedupes server and client rows by seriesId', async () => {
  const serverEntity = {
    id: 'old',
    media: { numTracks: 1, metadata: { series: [{ id: 'series-s', sequence: '2' }] } }
  }
  const books = [seriesBook('b2', '2', false)]
  const activity = applySeriesPlay(emptyActivity(), {
    libraryId: 'lib',
    seriesIds: ['series-s'],
    libraryItemId: 'b2',
    playedAt: 9000
  })
  const shelves = [{ id: 'continue-series', type: 'book', entities: [serverEntity] }]
  const merged = await mergeContinueSeriesIntoShelves(shelves, {
    libraryId: 'lib',
    activity,
    getProgress: () => ({ isFinished: false }),
    fetchSeriesBooks: async () => books,
    fetchFallbackBook: async () => null
  })
  const cs = merged.find((s) => s.id === 'continue-series')
  assert.equal(cs.entities.length, 1)
  assert.equal(cs.entities[0].id, 'b2')
})

test('merge orders most recently played series first', async () => {
  const mk = (sid, bid, playedAt) => ({
    books: [seriesBook(bid, '1', false)],
    activity: applySeriesPlay(emptyActivity(), {
      libraryId: 'lib',
      seriesIds: [sid],
      libraryItemId: bid,
      playedAt
    })
  })
  const a = mk('series-a', 'ba', 100)
  const b = mk('series-b', 'bb', 500)
  let state = a.activity
  state = applySeriesPlay(state, { libraryId: 'lib', seriesIds: ['series-b'], libraryItemId: 'bb', playedAt: 500 })
  state = applySeriesPlay(state, { libraryId: 'lib', seriesIds: ['series-a'], libraryItemId: 'ba', playedAt: 100 })
  const fetch = async (_lib, sid) => (sid === 'series-a' ? a.books : b.books)
  const merged = await mergeContinueSeriesIntoShelves([], {
    libraryId: 'lib',
    activity: state,
    getProgress: () => ({ isFinished: false }),
    fetchSeriesBooks: fetch,
    fetchFallbackBook: async () => null
  })
  const ids = merged.find((s) => s.id === 'continue-series').entities.map((e) => e.id)
  assert.deepEqual(ids, ['bb', 'ba'])
})

test('merge drops series when every book is finished', async () => {
  const books = [seriesBook('b1', '1', true)]
  const activity = applySeriesPlay(emptyActivity(), {
    libraryId: 'lib',
    seriesIds: ['series-s'],
    libraryItemId: 'b1',
    playedAt: 1
  })
  const merged = await mergeContinueSeriesIntoShelves([{ id: 'continue-series', type: 'book', entities: [] }], {
    libraryId: 'lib',
    activity,
    getProgress: () => ({ isFinished: true }),
    fetchSeriesBooks: async () => books,
    fetchFallbackBook: async () => null
  })
  assert.equal(merged.find((s) => s.id === 'continue-series').entities.length, 0)
})

test('offline fallback uses last played book when series fetch is empty', async () => {
  const fallback = seriesBook('b9', '9', false)
  const activity = applySeriesPlay(emptyActivity(), {
    libraryId: 'lib',
    seriesIds: ['series-s'],
    libraryItemId: 'b9',
    playedAt: 50
  })
  const merged = await mergeContinueSeriesIntoShelves([], {
    libraryId: 'lib',
    activity,
    getProgress: () => ({ isFinished: false }),
    fetchSeriesBooks: async () => [],
    fetchFallbackBook: async (id) => (id === 'b9' ? fallback : null)
  })
  assert.equal(merged.find((s) => s.id === 'continue-series').entities[0].id, 'b9')
})