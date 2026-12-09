import { getSeriesSequenceOnBook, parseSequenceValue, sortBooksBySeriesSequence } from './seriesSequence.js'

export function seriesIdFromShelfEntity(entity) {
  if (entity?.series?.id) return entity.series.id
  const list = entity?.media?.metadata?.series
  if (!Array.isArray(list) || !list.length) return null
  return list[0]?.id || null
}

function maxFinishedSequence(books, seriesId, getProgress) {
  let max = null
  for (const book of books) {
    const progress = getProgress(book.id)
    if (!progress?.isFinished) continue
    const seq = parseSequenceValue(getSeriesSequenceOnBook(book, seriesId))
    if (seq === null) continue
    if (max === null || seq > max) max = seq
  }
  return max
}

export function findTargetBookInSeries(books, seriesId, getProgress, { onlyShowLaterBooksInContinueSeries = false } = {}) {
  const withAudio = (books || []).filter((b) => b?.media?.numTracks > 0)
  const sorted = sortBooksBySeriesSequence(withAudio, seriesId)
  const maxFinished = onlyShowLaterBooksInContinueSeries ? maxFinishedSequence(sorted, seriesId, getProgress) : null

  for (const book of sorted) {
    const progress = getProgress(book.id)
    if (progress?.isFinished) continue
    if (maxFinished !== null) {
      const seq = parseSequenceValue(getSeriesSequenceOnBook(book, seriesId))
      if (seq === null || seq <= maxFinished) continue
    }
    return book
  }
  return null
}

export function bookToContinueSeriesEntity(book, seriesId) {
  const meta = book.media?.metadata || {}
  const seriesList = Array.isArray(meta.series) ? meta.series : []
  const match = seriesList.find((s) => s?.id === seriesId) || { id: seriesId, name: meta.seriesName || '' }
  return {
    ...book,
    media: {
      ...book.media,
      metadata: {
        ...meta,
        series: [{ id: match.id, name: match.name, sequence: match.sequence }]
      }
    }
  }
}

function seriesLastUpdateFromBooks(books, seriesId, getProgress) {
  let max = 0
  for (const book of books) {
    const p = getProgress(book.id)
    if (!p?.lastUpdate) continue
    if (p.lastUpdate > max) max = p.lastUpdate
  }
  return max
}

export function logContinueSeriesMergeLine({ libraryId, seriesId, activityItem, fetchN, usedFallback, target, fetchStatus }) {
  const line = `[continue-series] merge lib=${libraryId} series=${seriesId} activityItem=${activityItem || ''} fetchN=${fetchN} usedFallback=${usedFallback} target=${target || 'null'} fetch=${fetchStatus || ''}`
  console.error(line)
  return line
}

/**
 * @param {object[]|null} books — null = request failed; [] = success with no items
 */
export async function pickContinueSeriesTarget(books, ctx) {
  const {
    seriesId,
    lastLibraryItemId,
    allowOfflineFallback,
    onlyShowLaterBooksInContinueSeries,
    getProgress,
    fetchFallbackBook
  } = ctx

  if (books === null) {
    if (allowOfflineFallback && lastLibraryItemId && fetchFallbackBook) {
      const target = await fetchFallbackBook(lastLibraryItemId)
      return { target, fetchN: 0, usedFallback: !!target, fetchStatus: 'fail' }
    }
    return { target: null, fetchN: 0, usedFallback: false, fetchStatus: 'fail' }
  }

  if (books.length > 0) {
    const target = findTargetBookInSeries(books, seriesId, getProgress, { onlyShowLaterBooksInContinueSeries })
    return { target, fetchN: books.length, usedFallback: false, fetchStatus: 'ok' }
  }

  return { target: null, fetchN: 0, usedFallback: false, fetchStatus: 'empty' }
}

/**
 * @param {object[]} shelves
 * @param {object} options
 * @param {string} options.libraryId
 * @param {object} options.activity — continue series activity state
 * @param {string[]} [options.hiddenSeriesIds]
 * @param {boolean} [options.onlyShowLaterBooksInContinueSeries]
 * @param {boolean} [options.allowOfflineFallback]
 * @param {(libraryItemId: string) => object|null} options.getProgress
 * @param {(libraryId: string, seriesId: string) => Promise<object[]|null>} options.fetchSeriesBooks
 * @param {(serverLibraryItemId: string) => Promise<object|null>} [options.fetchFallbackBook]
 */
export async function mergeContinueSeriesIntoShelves(shelves, options) {
  const {
    libraryId,
    activity,
    hiddenSeriesIds = [],
    onlyShowLaterBooksInContinueSeries = false,
    allowOfflineFallback = false,
    getProgress,
    fetchSeriesBooks: fetchBooks,
    fetchFallbackBook
  } = options

  const hidden = new Set(hiddenSeriesIds)
  const records = (activity?.byLibrary?.[libraryId] || []).filter((r) => r?.seriesId && !hidden.has(r.seriesId))
  const activityBySeries = new Map(records.map((r) => [r.seriesId, r]))

  const pickCtx = {
    allowOfflineFallback,
    onlyShowLaterBooksInContinueSeries,
    getProgress,
    fetchFallbackBook
  }

  const nextShelves = shelves.map((s) => ({ ...s, entities: [...(s.entities || [])] }))
  let shelfIdx = nextShelves.findIndex((s) => s.id === 'continue-series')
  if (shelfIdx < 0) {
    const listeningIdx = nextShelves.findIndex((s) => s.id === 'continue-listening')
    const insertAt = listeningIdx >= 0 ? listeningIdx + 1 : 0
    nextShelves.splice(insertAt, 0, {
      id: 'continue-series',
      label: 'Continue Series',
      labelStringKey: 'LabelContinueSeries',
      type: 'book',
      entities: []
    })
    shelfIdx = insertAt
  }

  const merged = new Map()

  for (const entity of nextShelves[shelfIdx].entities || []) {
    const seriesId = seriesIdFromShelfEntity(entity)
    if (!seriesId || hidden.has(seriesId)) continue
    const played = activityBySeries.get(seriesId)?.lastPlayedAt || 0
    merged.set(seriesId, { entity, lastPlayedAt: played })
  }

  async function applyTargetForSeries(seriesId, lastLibraryItemId, sortTimeBase, { bumpFromProgress }) {
    const books = await fetchBooks(libraryId, seriesId)
    const { target, fetchN, usedFallback, fetchStatus } = await pickContinueSeriesTarget(books, {
      ...pickCtx,
      seriesId,
      lastLibraryItemId
    })

    logContinueSeriesMergeLine({
      libraryId,
      seriesId,
      activityItem: lastLibraryItemId,
      fetchN,
      usedFallback,
      target: target?.id || null,
      fetchStatus
    })

    if (!target) {
      if (fetchStatus === 'fail' && merged.has(seriesId)) return
      merged.delete(seriesId)
      return
    }

    const entity = bookToContinueSeriesEntity(target, seriesId)
    const existing = merged.get(seriesId)
    let sortTime = Math.max(sortTimeBase, existing?.lastPlayedAt || 0)
    if (bumpFromProgress && books?.length) {
      const bump = seriesLastUpdateFromBooks(books, seriesId, getProgress)
      if (bump > sortTime) sortTime = bump
    }
    merged.set(seriesId, { entity, lastPlayedAt: sortTime })
  }

  for (const record of records) {
    const { seriesId, lastPlayedAt, lastLibraryItemId } = record
    await applyTargetForSeries(seriesId, lastLibraryItemId, lastPlayedAt, { bumpFromProgress: false })
  }

  for (const [seriesId, row] of [...merged.entries()]) {
    if (activityBySeries.has(seriesId)) continue
    await applyTargetForSeries(seriesId, null, row.lastPlayedAt || 0, { bumpFromProgress: true })
  }

  const entities = [...merged.values()]
    .sort((a, b) => b.lastPlayedAt - a.lastPlayedAt)
    .map((row) => row.entity)

  if (!entities.length) {
    nextShelves.splice(shelfIdx, 1)
    return nextShelves
  }

  nextShelves[shelfIdx] = {
    ...nextShelves[shelfIdx],
    entities,
    total: entities.length
  }

  return nextShelves
}