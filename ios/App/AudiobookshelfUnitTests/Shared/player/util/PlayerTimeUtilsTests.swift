//
//  PlayerTimeUtilsTests.swift
//  AudiobookshelfUnitTests
//

import XCTest
@testable import Audiobookshelf

final class PlayerTimeUtilsTests: XCTestCase {
    
    func testComputeSmartResumeRewindMs_minPauseIsZeroRewind() {
        XCTAssertEqual(PlayerTimeUtils.computeSmartResumeRewindMs(pauseDurationMs: 5_000, disableAutoRewind: false), 0)
        XCTAssertEqual(PlayerTimeUtils.computeSmartResumeRewindMs(pauseDurationMs: 4_999, disableAutoRewind: false), 0)
    }
    
    func testComputeSmartResumeRewindMs_fullPauseUsesFifteenSeconds() {
        XCTAssertEqual(PlayerTimeUtils.computeSmartResumeRewindMs(pauseDurationMs: 60_000, disableAutoRewind: false), 15_000)
    }
    
    func testComputeSmartResumeRewindMs_midpoint() {
        XCTAssertEqual(PlayerTimeUtils.computeSmartResumeRewindMs(pauseDurationMs: 32_500, disableAutoRewind: false), 7_500)
    }
    
    func testLegacyIos_staleUpdatedAtLooksLikeLongPause() {
        // User tapped pause/resume quickly but progress sync had not refreshed updatedAt.
        let sinceLastPlayed = TimeInterval(65)
        let legacyRewind = PlayerTimeUtils.computeLegacyResumeRewindForSinceLastPlayed(sinceLastPlayed)
        XCTAssertEqual(legacyRewind, 10)
        let truePauseMs = 2_000.0
        let smartRewind = PlayerTimeUtils.computeSmartResumeRewindMs(pauseDurationMs: truePauseMs, disableAutoRewind: false)
        XCTAssertEqual(smartRewind, 0)
    }
    
    func testStacking_clampsInsideWindow() {
        let first = PlayerTimeUtils.applyResumeRewindWithStacking(
            currentPositionMs: 100_000,
            requestedRewindMs: 15_000,
            stackState: RewindStackState(),
            nowElapsedMs: 1_000
        )
        let second = PlayerTimeUtils.applyResumeRewindWithStacking(
            currentPositionMs: 85_000,
            requestedRewindMs: 15_000,
            stackState: first.stackState,
            nowElapsedMs: 2_000
        )
        XCTAssertEqual(second.seekBackMs, 0)
        XCTAssertEqual(second.stackState.anchorSetAtElapsedMs, 1_000)
    }
    
    func testClampRewindMs_respectsChapterStart() {
        XCTAssertEqual(
            PlayerTimeUtils.clampRewindMs(requestedRewindMs: 15_000, currentTimeMs: 100_000, chapterStartMs: 90_000, trackStartMs: nil),
            10_000
        )
    }
    
    func testResumeSeekBackSeconds_fullPauseRewindsFifteenSecondsNotMilliseconds() {
        let result = PlayerTimeUtils.applyResumeRewindSeconds(
            pauseDurationMs: 60_000,
            disableAutoRewind: false,
            minPauseSeconds: 5,
            fullPauseSeconds: 60,
            currentTimeSeconds: 100,
            chapterStartSeconds: nil,
            trackStartSeconds: nil,
            stackState: RewindStackState(),
            nowElapsedMs: 1_000
        )
        XCTAssertEqual(result.seekBackSeconds, 15, accuracy: 0.001)
        XCTAssertEqual(result.landingSeconds, 85, accuracy: 0.001)
    }
    
    func testNormalizeAutoRewindPauseSeconds_zeroFromStorageUsesDefaults() {
        let normalized = PlayerTimeUtils.normalizeAutoRewindPauseSeconds(minSeconds: 0, fullSeconds: 0)
        XCTAssertEqual(normalized.minSeconds, 5)
        XCTAssertEqual(normalized.fullSeconds, 60)
    }
}