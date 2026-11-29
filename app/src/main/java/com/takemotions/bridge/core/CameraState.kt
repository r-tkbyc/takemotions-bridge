package com.takemotions.bridge.core

/**
 * The camera feature's live state, readable on every Android version (the camera
 * classes themselves are Android 10+ only). Written by CameraService; read by the
 * notification and the main screen.
 */
object CameraState {
    /** CameraService is up (foreground, camera type). */
    @Volatile
    var running = false

    /** Its port, as for the other features. */
    @Volatile
    var serve: ServeState = ServeState.OFF

    /** Why the last start failed outside a port clash, for the tab. */
    @Volatile
    var error: String? = null
}
