export const STORAGE_KEY = 'continueSeriesActivity'

export function emptyActivity() {
  return { byLibrary: {} }
}

export function normalizeLibraryItemId(libraryItemId) {
  return String(libraryItemId || '').replace(/^local_/, '')
}

/** Every series on the book when metadata is present. */
export function seriesIdsFromPlay({ mediaType, series }) {
  if (mediaType === 'podcast') return []
  if (!Array.isArray(series)) return []
  const ids = []
  for (const entry of series) {
    if (entry?.id && !ids.includes(entry.id)) ids.push(entry.id)
  }
  return ids
}

export function applySeriesPlay(state, { libraryId, seriesIds, libraryItemId, playedAt = Date.now() }) {
  if (!libraryId || !seriesIds?.length) return state
  const serverItemId = normalizeLibraryItemId(libraryItemId)
  const byLibrary = { ...state.byLibrary }
  const list = [...(byLibrary[libraryId] || [])]
  for (const seriesId of seriesIds) {
    const entry = { seriesId, lastPlayedAt: playedAt, lastLibraryItemId: serverItemId }
    const idx = list.findIndex((row) => row.seriesId === seriesId)
    if (idx >= 0) {
      if (playedAt >= (list[idx].lastPlayedAt || 0)) list[idx] = entry
    } else list.push(entry)
  }
  byLibrary[libraryId] = list
  return { byLibrary }
}

export function parseActivityJson(value) {
  if (!value) return emptyActivity()
  try {
    const parsed = JSON.parse(value)
    if (!parsed || typeof parsed !== 'object' || !parsed.byLibrary) return emptyActivity()
    return parsed
  } catch {
    return emptyActivity()
  }
}

/** @typedef {{ get: (opts: { key: string }) => Promise<{ value?: string }>, set: (opts: { key: string, value: string }) => Promise<void> }} PreferencesLike */

export async function loadContinueSeriesActivity(preferences) {
  const { value } = await preferences.get({ key: STORAGE_KEY })
  return parseActivityJson(value)
}

export async function saveContinueSeriesActivity(preferences, state) {
  await preferences.set({ key: STORAGE_KEY, value: JSON.stringify(state) })
}

export async function recordSeriesPlay(preferences, input) {
  const seriesIds = seriesIdsFromPlay(input)
  if (!input.libraryId || !seriesIds.length) return loadContinueSeriesActivity(preferences)
  const state = await loadContinueSeriesActivity(preferences)
  const next = applySeriesPlay(state, {
    libraryId: input.libraryId,
    seriesIds,
    libraryItemId: input.libraryItemId,
    playedAt: input.playedAt
  })
  await saveContinueSeriesActivity(preferences, next)
  return next
}