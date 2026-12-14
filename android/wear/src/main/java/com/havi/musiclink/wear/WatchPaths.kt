package com.havi.musiclink.wear

/**
 * The names both apps use over Google's Wearable Data Layer (docs/WATCH-APP.md). The phone app
 * keeps the same names in core/watch/WatchCodec.kt; change both together.
 */
object WatchPaths {
    const val PHONE_CAPABILITY = "musiclink_phone"
    const val NOW = "/musiclink/now"
    const val COVER = "/musiclink/cover"
    const val LYRICS = "/musiclink/lyrics"
    const val QUEUE = "/musiclink/queue"
    const val DISPLAY = "/musiclink/display"
    const val COMMAND_PREFIX = "/musiclink/cmd/"
}
