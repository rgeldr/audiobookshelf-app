package com.audiobookshelf.app.player

/** Series auto-advance must completion-sync the ending book before preparing the next one. */
fun scheduleAutoAdvanceAfterCompletion(
        onFinishedSync: (() -> Unit) -> Unit,
        onAdvance: () -> Unit
) {
  onFinishedSync(onAdvance)
}