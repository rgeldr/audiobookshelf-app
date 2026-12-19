package com.audiobookshelf.app.player

import com.google.android.exoplayer2.C
import com.google.android.exoplayer2.PlaybackParameters
import com.google.android.exoplayer2.Player
import java.lang.reflect.Proxy

/** Minimal [Player] stand-in for JVM unit tests (no Robolectric). */
internal class FakeTimelinePlayer(
        var positionMs: Long = 0L,
        var bufferedMs: Long = 0L,
        var durationMs: Long = C.TIME_UNSET,
        var mediaItemCount: Int = 1,
        var currentMediaItemIndex: Int = 0,
        var speed: Float = 1f
) {
  var lastSeekPositionMs: Long? = null
  var lastSeekMediaItemIndex: Int? = null

  val player: Player =
          Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) {
                  _,
                  method,
                  args ->
            when (method.name) {
              "getCurrentPosition" -> positionMs
              "getBufferedPosition" -> bufferedMs
              "getContentPosition" -> positionMs
              "getContentBufferedPosition" -> bufferedMs
              "getDuration" -> durationMs
              "getMediaItemCount" -> mediaItemCount
              "getCurrentMediaItemIndex" -> currentMediaItemIndex
              "getPlaybackParameters" -> PlaybackParameters(speed)
              "seekTo" -> {
                if (args != null && args.size == 1) {
                  lastSeekMediaItemIndex = null
                  lastSeekPositionMs = args[0] as Long
                } else if (args != null && args.size >= 2) {
                  lastSeekMediaItemIndex = args[0] as Int
                  lastSeekPositionMs = args[1] as Long
                }
                null
              }
              "equals" -> false
              "hashCode" -> System.identityHashCode(this)
              "toString" -> "FakeTimelinePlayer"
              else -> defaultValue(method.returnType)
            }
          } as Player

  private fun defaultValue(type: Class<*>): Any? {
    return when (type) {
      java.lang.Boolean.TYPE -> false
      java.lang.Integer.TYPE -> 0
      java.lang.Long.TYPE -> 0L
      java.lang.Float.TYPE -> 0f
      java.lang.Double.TYPE -> 0.0
      java.lang.Void.TYPE -> null
      else -> null
    }
  }
}