export const AUTO_REWIND_PAUSE_SECONDS_OPTIONS = [5, 10, 15, 30, 60, 120, 300]

export const DEFAULT_AUTO_REWIND_MIN_PAUSE_SECONDS = 5
export const DEFAULT_AUTO_REWIND_FULL_PAUSE_SECONDS = 60

/**
 * Enforce full >= min for resume auto-rewind pause thresholds.
 */
export function normalizeAutoRewindPauseSeconds(minSeconds, fullSeconds) {
  const min =
    minSeconds === undefined || minSeconds === null || Number.isNaN(Number(minSeconds))
      ? DEFAULT_AUTO_REWIND_MIN_PAUSE_SECONDS
      : Number(minSeconds)
  let full =
    fullSeconds === undefined || fullSeconds === null || Number.isNaN(Number(fullSeconds))
      ? DEFAULT_AUTO_REWIND_FULL_PAUSE_SECONDS
      : Number(fullSeconds)
  if (full < min) {
    full = min
  }
  return { autoRewindMinPauseSeconds: min, autoRewindFullPauseSeconds: full }
}

/**
 * Apply defaults for auto-rewind pause settings on a settings object (mutates).
 */
export function applyAutoRewindSettingsDefaults(settings) {
  const normalized = normalizeAutoRewindPauseSeconds(
    settings.autoRewindMinPauseSeconds,
    settings.autoRewindFullPauseSeconds
  )
  settings.autoRewindMinPauseSeconds = normalized.autoRewindMinPauseSeconds
  settings.autoRewindFullPauseSeconds = normalized.autoRewindFullPauseSeconds
  return settings
}