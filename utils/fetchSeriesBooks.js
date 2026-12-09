/**
 * Page series filter results in server sequence order (same query as playback queue).
 * @param {(url: string) => Promise<object|null>} httpGet
 * @param {(value: string) => string} encodeSeriesId
 */
export async function fetchSeriesBooks(httpGet, encodeSeriesId, libraryId, seriesId) {
  const books = []
  const seenIds = new Set()
  let page = 0
  let total = null
  while (total === null || books.length < total) {
    const url = `/api/libraries/${libraryId}/items?filter=series.${encodeSeriesId(seriesId)}&sort=sequence&desc=0&minified=1&limit=100&page=${page}`
    page += 1
    const payload = await httpGet(url).catch(() => null)
    if (!payload || !Array.isArray(payload.results)) return null
    if (total === null) total = typeof payload.total === 'number' ? payload.total : payload.results.length
    let added = 0
    for (const book of payload.results) {
      if (!book || seenIds.has(book.id)) continue
      seenIds.add(book.id)
      books.push(book)
      added += 1
    }
    if (!added) break
  }
  return books
}