/** Sequence string for one series membership on a book. */
export function getSeriesSequenceOnBook(book, seriesId) {
  const list = book?.media?.metadata?.series
  if (!Array.isArray(list)) return null
  const entry = list.find((s) => s && s.id === seriesId)
  return entry?.sequence ?? null
}

/** Numeric sort key; null/empty sorts last (like server NULLS LAST). */
export function parseSequenceValue(sequence) {
  if (sequence === null || sequence === undefined || sequence === '') return null
  const n = parseFloat(String(sequence).trim())
  return Number.isFinite(n) ? n : null
}

export function compareSeriesSequence(seqA, seqB) {
  const a = parseSequenceValue(seqA)
  const b = parseSequenceValue(seqB)
  if (a === null && b === null) return 0
  if (a === null) return 1
  if (b === null) return -1
  if (a < b) return -1
  if (a > b) return 1
  return 0
}

export function compareBooksBySeriesSequence(seriesId) {
  return (bookA, bookB) => {
    const cmp = compareSeriesSequence(getSeriesSequenceOnBook(bookA, seriesId), getSeriesSequenceOnBook(bookB, seriesId))
    if (cmp !== 0) return cmp
    return String(bookA?.id || '').localeCompare(String(bookB?.id || ''))
  }
}

export function sortBooksBySeriesSequence(books, seriesId) {
  if (!Array.isArray(books)) return []
  return [...books].sort(compareBooksBySeriesSequence(seriesId))
}