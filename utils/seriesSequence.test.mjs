import test from 'node:test'
import assert from 'node:assert/strict'
import { compareSeriesSequence, sortBooksBySeriesSequence } from './seriesSequence.js'

const book = (id, sequence) => ({
  id,
  media: { metadata: { series: [{ id: 's1', name: 'S', sequence }] }, numTracks: 1 }
})

test('sequence sort orders decimals and integers numerically', () => {
  const sorted = sortBooksBySeriesSequence([book('c', '2'), book('a', '1'), book('b', '1.5'), book('d', '10')], 's1').map((b) => b.id)
  assert.deepEqual(sorted, ['a', 'b', 'c', 'd'])
})

test('missing sequence sorts after numbered entries', () => {
  const sorted = sortBooksBySeriesSequence([book('missing', ''), book('one', '1'), book('none', null)], 's1').map((b) => b.id)
  assert.deepEqual(sorted, ['one', 'missing', 'none'])
})

test('compareSeriesSequence treats empty as null last', () => {
  assert.ok(compareSeriesSequence('1', '') < 0)
  assert.equal(compareSeriesSequence('', ''), 0)
})