package chat.estuary.platform

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress

/**
 * The browser's way back from a sign-in page on the desktop: a one-shot HTTP listener on a free
 * loopback port (RFC 8252 §7.3; Matrix Authentication Service accepts `http://127.0.0.1` redirects
 * for native apps). Only this computer can reach it, and the core checks the redirect's `state`.
 */
internal class LoopbackSignIn {
    private var server: HttpServer? = null

    /**
     * Listens on a new port (replacing an earlier listener) and returns the redirect URI. The
     * first return to it goes to [deliver], the browser tab shows [donePage], and [onReturn] runs
     * (to bring the window forward).
     */
    @Synchronized
    fun start(donePage: String, deliver: (String) -> Unit, onReturn: () -> Unit): String {
        stop()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getByName(HOST), 0), 0)
        val redirect = "http://$HOST:${server.address.port}$PATH"
        server.createContext(PATH) { exchange ->
            exchange.use {
                val query = it.requestURI.rawQuery
                if (it.requestMethod != "GET" || it.requestURI.path != PATH || query.isNullOrEmpty()) {
                    it.respond(404, "")
                    return@use
                }
                it.respond(200, donePage)
                deliver("$redirect?$query")
                onReturn()
                // One return per sign-in; stop() waits for this exchange, so not on its thread.
                Thread({ stop(server) }, "sign-in listener stop").start()
            }
        }
        server.start()
        this.server = server
        return redirect
    }

    @Synchronized
    fun stop() {
        server?.let { stop(it) }
    }

    @Synchronized
    private fun stop(which: HttpServer) {
        which.stop(0)
        if (server === which) server = null
    }

    private fun HttpExchange.respond(status: Int, html: String) {
        val body = html.toByteArray()
        responseHeaders.add("Content-Type", "text/html; charset=utf-8")
        responseHeaders.add("Cache-Control", "no-store")
        sendResponseHeaders(status, if (body.isEmpty()) -1 else body.size.toLong())
        if (body.isNotEmpty()) responseBody.use { out -> out.write(body) }
    }

    companion object {
        private const val HOST = "127.0.0.1"
        private const val PATH = "/oauth/callback"

        /** A plain page saying the sign-in went back to the app. */
        fun page(title: String, text: String): String =
            """<!DOCTYPE html><html><head><meta charset="utf-8"><title>${title.escapeHtml()}</title>""" +
                """<style>body{font-family:system-ui,sans-serif;display:flex;align-items:center;""" +
                """justify-content:center;height:90vh;margin:0}p{font-size:1.2em}</style></head>""" +
                """<body><p>${text.escapeHtml()}</p></body></html>"""

        private fun String.escapeHtml(): String =
            replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    }
}
