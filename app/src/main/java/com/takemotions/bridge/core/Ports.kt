package com.takemotions.bridge.core

/**
 * The ports are the contract with the glasses apps and never change. They are the same
 * as the single-feature bridges this app replaces, so NowPlaying / SelfieFinder /
 * MyMessageHub work without any change on their side.
 */
object Ports {
    const val MEDIA = 8766    // was Media Bridge
    const val CAPTION = 8767  // was Media Bridge (captions)
    const val CAMERA = 8768   // was Camera Bridge
    const val MESSAGE = 8769  // was Message Bridge

    /** The single-feature bridge that used each port — named in the "port busy" hint. */
    const val OLD_MEDIA_PACKAGE = "com.takemotions.mediabridge"
    const val OLD_MEDIA_NAME = "Media Bridge"
    const val OLD_CAMERA_PACKAGE = "com.takemotions.camerabridge"
    const val OLD_CAMERA_NAME = "Camera Bridge"
    const val OLD_MESSAGE_PACKAGE = "com.takemotions.messagebridge"
    const val OLD_MESSAGE_NAME = "Message Bridge"
}
