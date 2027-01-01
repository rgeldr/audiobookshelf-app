import test from 'node:test'
import assert from 'node:assert/strict'
import {
  normalizeAutoRewindPauseSeconds,
  applyAutoRewindSettingsDefaults,
  DEFAULT_AUTO_REWIND_MIN_PAUSE_SECONDS,
  DEFAULT_AUTO_REWIND_FULL_PAUSE_SECONDS
} from './autoRewindSettings.js'

test('normalizeAutoRewindPauseSeconds uses defaults when missing', () => {
  assert.deepEqual(normalizeAutoRewindPauseSeconds(undefined, undefined), {
    autoRewindMinPauseSeconds: DEFAULT_AUTO_REWIND_MIN_PAUSE_SECONDS,
    autoRewindFullPauseSeconds: DEFAULT_AUTO_REWIND_FULL_PAUSE_SECONDS
  })
})

test('normalizeAutoRewindPauseSeconds raises full to min when inverted', () => {
  assert.deepEqual(normalizeAutoRewindPauseSeconds(60, 5), {
    autoRewindMinPauseSeconds: 60,
    autoRewindFullPauseSeconds: 60
  })
})

test('applyAutoRewindSettingsDefaults mutates settings', () => {
  const settings = { autoRewindMinPauseSeconds: 30, autoRewindFullPauseSeconds: 10 }
  applyAutoRewindSettingsDefaults(settings)
  assert.equal(settings.autoRewindMinPauseSeconds, 30)
  assert.equal(settings.autoRewindFullPauseSeconds, 30)
})