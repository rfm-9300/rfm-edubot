package com.rfm.edubot.dashboard

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.header
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPOutputStream

/**
 * `/app/vendor/{file}`: the third-party libraries the project Drawings viewer loads when someone opens a drawing
 * (three.js, dxf-viewer, web-ifc and its WebAssembly, pdf.js, a font), built into `resources/vendor/` by
 * `scripts/drawing-vendor`. They weigh megabytes, so each is read once, kept with a gzipped copy and an ETag, and a
 * browser that has it gets 304. One path segment and a fixed list of extensions, like the dashboard's own assets.
 */
internal object VendorAssets {
    private class Asset(val bytes: ByteArray, val gzipped: ByteArray?, val etag: String, val type: ContentType)

    private val types = mapOf(
        "js" to ContentType.Application.JavaScript,
        "mjs" to ContentType.Application.JavaScript,
        "wasm" to ContentType("application", "wasm"),
        "woff" to ContentType("font", "woff"),
    )
    private val cache = ConcurrentHashMap<String, Asset>()

    private fun load(name: String): Asset? {
        cache[name]?.let { return it }
        val type = types[name.substringAfterLast('.', "")] ?: return null
        if (name.startsWith('.') || name.contains('/') || name.contains('\\')) return null
        val bytes = javaClass.classLoader.getResource("vendor/$name")?.readBytes() ?: return null
        // A font is compressed already; the rest shrinks to a fraction.
        val gzipped = if (type.contentSubtype == "woff") null else ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(bytes) } }.toByteArray()
        val etag = "\"" + MessageDigest.getInstance("SHA-256").digest(bytes).take(12).joinToString("") { "%02x".format(it) } + "\""
        return Asset(bytes, gzipped, etag, type).also { cache[name] = it }
    }

    fun Route.vendorRoutes() {
        get("/app/vendor/{asset}") {
            val asset = call.parameters["asset"]?.let(::load) ?: return@get call.respond(HttpStatusCode.NotFound)
            call.response.header(HttpHeaders.ETag, asset.etag)
            call.response.header(HttpHeaders.CacheControl, "public, no-cache")
            call.response.header(HttpHeaders.Vary, HttpHeaders.AcceptEncoding)
            if (call.request.header(HttpHeaders.IfNoneMatch)?.split(',')?.any { it.trim() == asset.etag } == true) {
                return@get call.respond(HttpStatusCode.NotModified)
            }
            val gzip = asset.gzipped != null && call.request.header(HttpHeaders.AcceptEncoding)?.contains("gzip") == true
            if (gzip) call.response.header(HttpHeaders.ContentEncoding, "gzip")
            call.respondBytes(if (gzip) asset.gzipped!! else asset.bytes, asset.type)
        }
    }
}
