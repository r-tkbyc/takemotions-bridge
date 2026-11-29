package com.takemotions.bridge.core

/** What one feature's port is doing right now, as shown on its tab and in the notification. */
enum class ServeState {
    /** Switched off: no port open. */
    OFF,

    /** Switched on and listening on its port. */
    SERVING,

    /**
     * Switched on, but another app holds the port (typically the old single-feature
     * bridge). The feature rests and retries by itself until the port is free.
     */
    PORT_BUSY,

    /** Switched on, but the server failed for another reason (see the error text). */
    ERROR,
}
