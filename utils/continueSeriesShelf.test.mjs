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
  assert.equal(merged.find((s) => s.id === 'continue-series'), undefined)
})

test('a finished series stays off the shelf even when a fallback book exists', async () => {
  const books = [seriesBook('b1', '1', true)]
  const activity = applySeriesPlay(emptyActivity(), {
    libraryId: 'lib',
    seriesIds: ['series-s'],
    libraryItemId: 'b1',
    playedAt: 1
  })
  const merged = await mergeContinueSeriesIntoShelves([], {
    libraryId: 'lib',
    activity,
    getProgress: () => ({ isFinished: true }),
    fetchSeriesBooks: async () => books,
    fetchFallbackBook: async () => seriesBook('b1', '1', true)
  })
  assert.equal(merged.find((s) => s.id === 'continue-series'), undefined)
})

test('no activity and no server shelf does not insert an empty Continue Series row', async () => {
  const merged = await mergeContinueSeriesIntoShelves([{ id: 'continue-listening', type: 'book', entities: [{ id: 'x' }] }], {
    libraryId: 'lib',
    activity: emptyActivity(),
    getProgress: () => null,
    fetchSeriesBooks: async () => [],
    fetchFallbackBook: async () => null
  })
  assert.equal(merged.find((s) => s.id === 'continue-series'), undefined)
  assert.equal(merged[0].id, 'continue-listening')
})

test('a client-only series is inserted after Continue Listening', async () => {
  const books = [seriesBook('b1', '1', false)]
  const activity = applySeriesPlay(emptyActivity(), {
    libraryId: 'lib',
    seriesIds: ['series-s'],
    libraryItemId: 'b1',
    playedAt: 10
  })
  const merged = await mergeContinueSeriesIntoShelves(
    [
      { id: 'continue-listening', type: 'book', entities: [] },
      { id: 'recently-added', type: 'book', entities: [] }
    ],
    {
      libraryId: 'lib',
      activity,
      getProgress: () => ({ isFinished: false }),
      fetchSeriesBooks: async () => books,
      fetchFallbackBook: async () => null
    }
  )
  assert.deepEqual(
    merged.map((s) => s.id),
    ['continue-listening', 'continue-series', 'recently-added']
  )
})

/** Dresden-like series: numeric and fractional sequences, gaps, and a later finished book. */
function dresdenFixture() {
  const seriesId = 'series-dresden'
  const book = (id, sequence, { finished = false, progress = 0 } = {}) => ({
    id,
    media: {
      numTracks: 3,
      metadata: {
        series: [{ id: seriesId, name: 'The Dresden Files', sequence }]
      }
    },
    _finished: finished,
    _progress: progress
  })
  const books = [
    book('df-01', '1', { finished: true }),
    book('df-02', '2', { finished: true }),
    book('df-03', '3', { finished: true }),
    book('df-04', '4', { finished: true }),
    book('df-05', '5', { finished: true }),
    book('df-06', '6', { finished: true }),
    book('df-07', '7', { finished: true }),
    book('df-07-1', '7.1'),
    book('df-07-2', '7.2'),
    book('df-08', '8', { finished: false, progress: 0.22 }),
    book('df-09', '9'),
    book('df-10', '10'),
    book('df-11', '11'),
    book('df-12', '12'),
    book('df-13', '13'),
    book('df-14', '14'),
    book('df-15', '15'),
    book('df-16', '16'),
    book('df-17', '17', { finished: true }),
    book('df-18', '18')
  ]
  const getProgress = (id) => {
    const b = books.find((x) => x.id === id)
    return b ? { isFinished: b._finished, progress: b._progress } : null
  }
  return { seriesId, books, getProgress }
}

test('onlyShowLaterBooksInContinueSeries still shows earliest in-progress book (Dresden book 8, not 18)', () => {
  const { seriesId, books, getProgress } = dresdenFixture()
  const target = findTargetBookInSeries(books, seriesId, getProgress, { onlyShowLaterBooksInContinueSeries: true })
  assert.equal(target.id, 'df-08')
})

test('merge replaces server Twelve Months row with in-progress Proven Guilty when onlyShowLater is on', async () => {
  const { seriesId, books, getProgress } = dresdenFixture()
  const serverEntity = {
    id: 'df-18',
    media: {
      numTracks: 3,
      metadata: { series: [{ id: seriesId, name: 'The Dresden Files', sequence: '18' }] }
    }
  }
  const activity = applySeriesPlay(emptyActivity(), {
    libraryId: 'lib',
    seriesIds: [seriesId],
    libraryItemId: 'df-08',
    playedAt: 1_700_000_000_000
  })
  const merged = await mergeContinueSeriesIntoShelves([{ id: 'continue-series', type: 'book', entities: [serverEntity] }], {
    libraryId: 'lib',
    activity,
    onlyShowLaterBooksInContinueSeries: true,
    getProgress,
    fetchSeriesBooks: async () => books,
    fetchFallbackBook: async () => null
  })
  const cs = merged.find((s) => s.id === 'continue-series')
  assert.equal(cs.entities.length, 1)
  assert.equal(cs.entities[0].id, 'df-08')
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