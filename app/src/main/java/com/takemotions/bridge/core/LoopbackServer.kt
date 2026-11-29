package com.takemotions.bridge.core

import fi.iki.elonen.NanoHTTPD

/**
 * Base for every port this app serves: bound to the loopback interface only
 * (127.0.0.1 — never reachable from off the phone), with response compression off.
 *
 * Why compression is off: NanoHTTPD 2.3.1 gzips any text / JSON reply when the client
 * sends `Accept-Encoding: gzip` — including the empty 204 that answers a CORS preflight.
 * That 204 then carries ~50 bytes of chunked gzip, which Chromium (the Even app's
 * WebView) reads as the start of the next response on the same keep-alive connection,
 * and the next fetch fails ("Failed to fetch"). Found and fixed in Message Bridge v0.1.5;
 * the old Media / Camera bridges still carry it. The decoded bodies are identical either
 * way, and loopback gains nothing from compression.
 */
abstract class LoopbackServer(port: Int) : NanoHTTPD("127.0.0.1", port) {
    override fun useGzipWhenAccepted(r: Response): Boolean = false
}
