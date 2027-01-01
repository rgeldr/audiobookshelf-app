//
//  PlayerTimeUtils.swift
//  Audiobookshelf
//

import Foundation

struct RewindStackState {
    var anchorPositionMs: Double?
    var anchorSetAtElapsedMs: Double?
}

struct ResumeRewindApplyResult {
    var seekBackMs: Double
    var stackState: RewindStackState
}

class PlayerTimeUtils {
    
    private init() {}
    
    static let defaultMinPauseMs: Double = 5_000
    static let defaultFullPauseMs: Double = 60_000
    static let defaultFullRewindMs: Double = 15_000
    static let defaultStackWindowMs: Double = 30_000
    
    static func computeSmartResumeRewindMs(
        pauseDurationMs: Double,
        disableAutoRewind: Bool,
        minPauseMs: Double = defaultMinPauseMs,
        fullPauseMs: Double = defaultFullPauseMs,
        fullRewindMs: Double = defaultFullRewindMs
    ) -> Double {
        if disableAutoRewind { return 0 }
        if pauseDurationMs < minPauseMs { return 0 }
        let effectiveFullPauseMs = max(fullPauseMs, minPauseMs)
        if pauseDurationMs >= effectiveFullPauseMs { return fullRewindMs }
        if effectiveFullPauseMs == minPauseMs { return fullRewindMs }
        let fraction = (pauseDurationMs - minPauseMs) / (effectiveFullPauseMs - minPauseMs)
        return (fullRewindMs * fraction).rounded()
    }
    
    /** Pre smart auto-rewind step table (used in tests documenting stacking). */
    static func computeLegacyResumeRewindForSinceLastPlayed(_ sinceLastPlayed: TimeInterval?) -> TimeInterval {
        if isAutoRewindDisabled() { return 0 }
        guard let sinceLastPlayed = sinceLastPlayed else { return 0 }
        if sinceLastPlayed < 10 { return 0 }
        else if sinceLastPlayed < 60 { return 3 }
        else if sinceLastPlayed < 300 { return 10 }
        else if sinceLastPlayed < 1800 { return 20 }
        else { return 30 }
    }
    
    static func applyResumeRewindWithStacking(
        currentPositionMs: Double,
        requestedRewindMs: Double,
        stackState: RewindStackState,
        nowElapsedMs: Double,
        stackWindowMs: Double = defaultStackWindowMs
    ) -> ResumeRewindApplyResult {
        if requestedRewindMs <= 0 {
            return ResumeRewindApplyResult(seekBackMs: 0, stackState: stackState)
        }
        let rawTargetMs = currentPositionMs - requestedRewindMs
        let effectiveTargetMs: Double
        if let anchor = stackState.anchorPositionMs,
           let anchorAt = stackState.anchorSetAtElapsedMs,
           nowElapsedMs - anchorAt <= stackWindowMs {
            effectiveTargetMs = max(rawTargetMs, anchor)
        } else {
            effectiveTargetMs = rawTargetMs
        }
        let seekBackMs = max(0, currentPositionMs - effectiveTargetMs)
        if seekBackMs <= 0 {
            return ResumeRewindApplyResult(seekBackMs: 0, stackState: stackState)
        }
        return ResumeRewindApplyResult(
            seekBackMs: seekBackMs,
            stackState: RewindStackState(
                anchorPositionMs: effectiveTargetMs,
                anchorSetAtElapsedMs: nowElapsedMs
            )
        )
    }
    
    static func clampRewindMs(
        requestedRewindMs: Double,
        currentTimeMs: Double,
        chapterStartMs: Double?,
        trackStartMs: Double?
    ) -> Double {
        if requestedRewindMs <= 0 { return 0 }
        let floorMs: Double
        if let chapterStartMs = chapterStartMs {
            floorMs = max(0, chapterStartMs)
        } else if let trackStartMs = trackStartMs {
            floorMs = max(0, trackStartMs)
        } else {
            floorMs = 0
        }
        let targetMs = currentTimeMs - requestedRewindMs
        if targetMs >= floorMs { return requestedRewindMs }
        return max(0, currentTimeMs - floorMs)
    }
    
  static internal func isAutoRewindDisabled() -> Bool {
    let deviceSettings = Database.shared.getDeviceSettings()
    return deviceSettings.disableAutoRewind
  }
    
    static func deviceMinPauseMs() -> Double {
        let s = Database.shared.getDeviceSettings()
        return Double(s.autoRewindMinPauseSeconds) * 1000
    }
    
    static func deviceFullPauseMs() -> Double {
        let s = Database.shared.getDeviceSettings()
        return Double(s.autoRewindFullPauseSeconds) * 1000
    }
}