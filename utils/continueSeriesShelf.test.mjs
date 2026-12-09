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

/**
 * Jason server series order (44 items). Finished through ~7.2; book 8 in progress;
 * nothing after 8 marked finished; onlyShowLaterBooksInContinueSeries OFF.
 */
function jasonDresdenFixture() {
  const seriesId = 'series-dresden'
  const rows = [
    ['df-0-2', '0.2'],
    ['df-0-3', '0.3'],
    ['df-01', '1'],
    ['df-02', '2'],
    ['df-02-1', '2.1'],
    ['df-03', '3'],
    ['df-04', '4'],
    ['df-05', '5'],
    ['df-05-1', '5.1'],
    ['df-06', '6'],
    ['df-07', '7'],
    ['df-07-1', '7.1'],
    ['df-07-2', '7.2'],
    ['df-08', '8'],
    ['df-09', '9'],
    ['df-09-1', '9.1'],
    ['df-09-2', '9.2'],
    ['df-09-3', '9.3'],
    ['df-10', '10'],
    ['df-10-1', '10.1'],
    ['df-10-2', '10.2'],
    ['df-10-3', '10.3'],
    ['df-10-4', '10.4'],
    ['df-10-9', '10.9'],
    ['df-11', '11'],
    ['df-11-1', '11.1'],
    ['df-11-2', '11.2'],
    ['df-11-3', '11.3'],
    ['df-12', '12'],
    ['df-goodbye', 'Goodbye'],
    ['df-12-1', '12.1'],
    ['df-13', '13'],
    ['df-13-1', '13.1'],
    ['df-14', '14'],
    ['df-14-5', '14.5'],
    ['df-15', '15'],
    ['df-15-1', '15.1'],
    ['df-15-2', '15.2'],
    ['df-15-3', '15.3'],
    ['df-16', '16'],
    ['df-17', '17'],
    ['df-17-5', '17.5'],
    ['df-18', '18'],
    ['df-18-5', '18.5']
  ]
  const finishedThrough72 = new Set(
    rows.slice(0, 13).map(([id]) => id)
  )
  const books = rows.map(([id, sequence]) => ({
    id,
    media: {
      numTracks: 3,
      metadata: {
        series: [{ id: seriesId, name: 'The Dresden Files', sequence }]
      }
    },
    _finished: finishedThrough72.has(id),
    _progress: id === 'df-08' ? 0.22 : 0
  }))
  const getProgress = (id) => {
    const b = books.find((x) => x.id === id)
    return b ? { isFinished: b._finished, progress: b._progress, lastUpdate: b._finished ? 1 : 0 } : null
  }
  return { seriesId, books, getProgress }
}

test('findTargetBookInSeries picks book 8 for Jason Dresden when onlyShowLater is off', () => {
  const { seriesId, books, getProgress } = jasonDresdenFixture()
  const target = findTargetBookInSeries(books, seriesId, getProgress, { onlyShowLaterBooksInContinueSeries: false })
  assert.equal(target.id, 'df-08')
})

test('merge keeps server Twelve Months row when no activity record recomputes the series', async () => {
  const { seriesId, books, getProgress } = jasonDresdenFixture()
  const serverEntity = {
    id: 'df-18',
    series: { id: seriesId, name: 'The Dresden Files', sequence: '18' },
    media: {
      numTracks: 3,
      metadata: { series: [{ id: seriesId, name: 'The Dresden Files', sequence: '18' }] }
    }
  }
  const merged = await mergeContinueSeriesIntoShelves([{ id: 'continue-series', type: 'book', entities: [serverEntity] }], {
    libraryId: 'lib',
    activity: emptyActivity(),
    onlyShowLaterBooksInContinueSeries: false,
    getProgress,
    fetchSeriesBooks: async () => books,
    fetchFallbackBook: async () => null
  })
  const cs = merged.find((s) => s.id === 'continue-series')
  assert.equal(cs.entities[0].id, 'df-08')
})

test('merge recomputes to book 8 when activity matches and series fetch succeeds', async () => {
  const { seriesId, books, getProgress } = jasonDresdenFixture()
  const activity = applySeriesPlay(emptyActivity(), {
    libraryId: 'lib',
    seriesIds: [seriesId],
    libraryItemId: 'df-08',
    playedAt: 1_700_000_000_000
  })
  const merged = await mergeContinueSeriesIntoShelves([], {
    libraryId: 'lib',
    activity,
    onlyShowLaterBooksInContinueSeries: false,
    getProgress,
    fetchSeriesBooks: async () => books,
    fetchFallbackBook: async () => null
  })
  assert.equal(merged.find((s) => s.id === 'continue-series').entities[0].id, 'df-08')
})

test('overlay inserts Dresden from activity alone when server personalized has no row', async () => {
  const { seriesId, books, getProgress } = jasonDresdenFixture()
  const activity = applySeriesPlay(emptyActivity(), {
    libraryId: 'lib',
    seriesIds: [seriesId],
    libraryItemId: 'df-18',
    playedAt: 1_700_000_000_000
  })
  const merged = await mergeContinueSeriesIntoShelves([], {
    libraryId: 'lib',
    activity,
    onlyShowLaterBooksInContinueSeries: false,
    getProgress,
    fetchSeriesBooks: async () => books,
    fetchFallbackBook: async (id) => books.find((b) => b.id === id) || null
  })
  const cs = merged.find((s) => s.id === 'continue-series')
  assert.ok(cs, 'overlay must create continue-series shelf from activity')
  assert.equal(cs.entities[0].id, 'df-08')
})

test('stale lastLibraryItemId is ignored when series fetch returns the full list', async () => {
  const { seriesId, books, getProgress } = jasonDresdenFixture()
  const activity = applySeriesPlay(emptyActivity(), {
    libraryId: 'lib',
    seriesIds: [seriesId],
    libraryItemId: 'df-18',
    playedAt: 1_700_000_000_000
  })
  const merged = await mergeContinueSeriesIntoShelves([], {
    libraryId: 'lib',
    activity,
    onlyShowLaterBooksInContinueSeries: false,
    getProgress,
    fetchSeriesBooks: async () => books,
    fetchFallbackBook: async () => null
  })
  assert.equal(merged.find((s) => s.id === 'continue-series').entities[0].id, 'df-08')
})

test('online fetch failure does not fall back to stale lastLibraryItemId', async () => {
  const { seriesId, books, getProgress } = jasonDresdenFixture()
  const activity = applySeriesPlay(emptyActivity(), {
    libraryId: 'lib',
    seriesIds: [seriesId],
    libraryItemId: 'df-18',
    playedAt: 1
  })
  const merged = await mergeContinueSeriesIntoShelves([], {
    libraryId: 'lib',
    activity,
    allowOfflineFallback: false,
    onlyShowLaterBooksInContinueSeries: false,
    getProgress,
    fetchSeriesBooks: async () => null,
    fetchFallbackBook: async (id) => books.find((b) => b.id === id) || null
  })
  assert.equal(merged.find((s) => s.id === 'continue-series'), undefined)
})

test('successful empty series list does not use lastLibraryItemId fallback', async () => {
  const activity = applySeriesPlay(emptyActivity(), {
    libraryId: 'lib',
    seriesIds: ['series-s'],
    libraryItemId: 'b9',
    playedAt: 1
  })
  const merged = await mergeContinueSeriesIntoShelves([], {
    libraryId: 'lib',
    activity,
    allowOfflineFallback: false,
    getProgress: () => ({ isFinished: false }),
    fetchSeriesBooks: async () => [],
    fetchFallbackBook: async () => seriesBook('b9', '9', false)
  })
  assert.equal(merged.find((s) => s.id === 'continue-series'), undefined)
})

test('Jason online paths show book 8 and leave other shelves alone', async () => {
  const { seriesId, books, getProgress } = jasonDresdenFixture()
  assert.equal(books.length, 44)
  const listening = { id: 'continue-listening', type: 'book', entities: [{ id: 'df-08', title: 'Proven Guilty' }] }
  const recent = { id: 'recently-added', type: 'book', entities: [{ id: 'df-18' }] }
  const activity = applySeriesPlay(emptyActivity(), {
    libraryId: 'lib',
    seriesIds: [seriesId],
    libraryItemId: 'df-18',
    playedAt: 50
  })
  const lines = []
  const orig = console.error
  console.error = (msg) => lines.push(String(msg))
  try {
    const merged = await mergeContinueSeriesIntoShelves([listening, recent], {
      libraryId: 'lib',
      activity,
      allowOfflineFallback: false,
      onlyShowLaterBooksInContinueSeries: false,
      getProgress,
      fetchSeriesBooks: async () => books,
      fetchFallbackBook: async () => {
        throw new Error('fallback must not run online')
      }
    })
    assert.deepEqual(
      merged.map((s) => s.id),
      ['continue-listening', 'continue-series', 'recently-added']
    )
    assert.equal(merged[0].entities[0].id, 'df-08')
    assert.equal(merged[1].entities[0].id, 'df-08')
    assert.equal(merged[2].entities[0].id, 'df-18')
    const line = lines.find((l) => l.includes('[continue-series] merge') && l.includes(seriesId))
    assert.match(line, /fetchN=44/)
    assert.match(line, /usedFallback=false/)
    assert.match(line, /target=df-08/)
    assert.match(line, /activityItem=df-18/)
    assert.match(line, /fetch=ok/)
  } finally {
    console.error = orig
  }
})

test('a failed fetch keeps an existing server continue-series card', async () => {
  const serverEntity = {
    id: 'keep-me',
    series: { id: 'series-s', name: 'S', sequence: '2' },
    media: { numTracks: 1, metadata: { series: [{ id: 'series-s', sequence: '2' }] } }
  }
  const merged = await mergeContinueSeriesIntoShelves([{ id: 'continue-series', type: 'book', entities: [serverEntity] }], {
    libraryId: 'lib',
    activity: emptyActivity(),
    allowOfflineFallback: false,
    getProgress: () => ({ isFinished: false }),
    fetchSeriesBooks: async () => null,
    fetchFallbackBook: async () => seriesBook('other', '9', false)
  })
  assert.equal(merged.find((s) => s.id === 'continue-series').entities[0].id, 'keep-me')
})

test('offline fallback uses last played book when series fetch fails', async () => {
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
    allowOfflineFallback: true,
    getProgress: () => ({ isFinished: false }),
    fetchSeriesBooks: async () => null,
    fetchFallbackBook: async (id) => (id === 'b9' ? fallback : null)
  })
  assert.equal(merged.find((s) => s.id === 'continue-series').entities[0].id, 'b9')
})