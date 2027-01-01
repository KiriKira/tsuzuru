package moe.kirikira.tsuzuru.core

import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class HttpRequest(val method: String, val url: String, val headers: Map<String, String>, val body: ByteArray)

/** What the app is configured to upload to. */
sealed interface ImageHost {
    /** Any S3-compatible store: Cloudflare R2, AWS S3, MinIO, B2… */
    data class S3(
        val endpoint: String,
        val region: String,
        val bucket: String,
        val accessKey: String,
        val secretKey: String,
        /** Public address the objects are served from, e.g. https://media.kirikira.moe */
        val publicBase: String,
        val pathTemplate: String = DEFAULT_PATH,
    ) : ImageHost

    /** S.EE, and SM.MS before it: same multipart shape, token in the Authorization header. */
    data class Smms(val token: String, val endpoint: String = SEE) : ImageHost

    companion object {
        const val SEE = "https://s.ee/api/v1/file/upload"
        const val SMMS = "https://sm.ms/api/v2/upload"
        const val DEFAULT_PATH = "{yyyy}/{MM}/{hash}.{ext}"
        fun r2(account: String) = "https://${account.trim()}.r2.cloudflarestorage.com"
    }
}

class UploadException(message: String, val retry: Boolean) : Exception(message)

object Uploads {
    fun sha256(b: ByteArray) = hex(MessageDigest.getInstance("SHA-256").digest(b))
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    fun key(template: String, hash: String, ext: String, now: Instant): String {
        val t = now.atOffset(ZoneOffset.UTC)
        return template.ifBlank { ImageHost.DEFAULT_PATH }.trim('/')
            .replace("{yyyy}", "%04d".format(t.year)).replace("{MM}", "%02d".format(t.monthValue))
            .replace("{dd}", "%02d".format(t.dayOfMonth)).replace("{hash}", hash.take(16)).replace("{ext}", ext)
    }

    fun mime(ext: String) = when (ext) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "avif" -> "image/avif"
        "svg" -> "image/svg+xml"
        else -> "application/octet-stream"
    }

    /** The request, and for S3 the address the image will have. */
    fun request(host: ImageHost, bytes: ByteArray, hash: String, ext: String, now: Instant): Pair<HttpRequest, String?> = when (host) {
        is ImageHost.S3 -> {
            val key = key(host.pathTemplate, hash, ext, now)
            val base = host.endpoint.trim().trimEnd('/')
            val path = "/" + host.bucket.trim() + "/" + key
            val headers = linkedMapOf(
                "content-type" to mime(ext),
                "cache-control" to "public, max-age=31536000, immutable",
            )
            val signed = SigV4.sign("PUT", base, path, headers, sha256(bytes), host.region.ifBlank { "auto" }, host.accessKey.trim(), host.secretKey.trim(), now)
            HttpRequest("PUT", base + SigV4.encodePath(path), signed, bytes) to host.publicBase.trim().trimEnd('/') + SigV4.encodePath("/$key")
        }
        is ImageHost.Smms -> {
            val boundary = "tsuzuru" + hash.take(24)
            val head = "--$boundary\r\nContent-Disposition: form-data; name=\"smfile\"; filename=\"${hash.take(16)}.$ext\"\r\nContent-Type: ${mime(ext)}\r\n\r\n"
            val body = head.toByteArray() + bytes + "\r\n--$boundary--\r\n".toByteArray()
            val headers = mapOf(
                "Authorization" to host.token.trim(), "Accept" to "application/json",
                "Content-Type" to "multipart/form-data; boundary=$boundary",
            )
            HttpRequest("POST", host.endpoint, headers, body) to null
        }
    }

    private fun field(json: String, name: String): String? =
        Regex("\"$name\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(json)?.groupValues?.get(1)
            ?.replace("\\/", "/")?.replace("\\\"", "\"")
            ?.replace(Regex("\\\\u([0-9a-fA-F]{4})")) { it.groupValues[1].toInt(16).toChar().toString() }

    /** The final address, or an [UploadException] that says whether trying again can help. */
    fun result(host: ImageHost, expected: String?, status: Int, body: String): String {
        val retry = status == 408 || status == 429 || status >= 500
        if (host is ImageHost.S3) {
            if (status in 200..299) return expected!!
            val why = Regex("<Code>([^<]+)</Code>").find(body)?.groupValues?.get(1)
            throw UploadException(why ?: "HTTP $status", retry)
        }
        val url = if (status in 200..299) field(body, "url") else null
        if (url != null && url.startsWith("https://")) return url
        // SM.MS answers a duplicate with the address of the copy it already has.
        if (body.contains("image_repeated")) field(body, "images")?.takeIf { it.startsWith("https://") }?.let { return it }
        throw UploadException(field(body, "message")?.take(200) ?: "HTTP $status", retry)
    }
}

object SigV4 {
    private val stamp = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)

    fun encodePath(p: String): String {
        val sb = StringBuilder()
        for (b in p.toByteArray()) {
            val c = (b.toInt() and 0xff).toChar()
            if (c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c in "-._~/") sb.append(c) else sb.append("%%%02X".format(b))
        }
        return sb.toString()
    }

    private fun hmac(key: ByteArray, s: String): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(s.toByteArray())
        }

    fun sign(
        method: String, base: String, path: String, headers: Map<String, String>, payloadHash: String,
        region: String, accessKey: String, secretKey: String, now: Instant,
    ): Map<String, String> {
        val time = stamp.format(now)
        val day = time.take(8)
        val all = java.util.TreeMap<String, String>()
        headers.forEach { (k, v) -> all[k.lowercase()] = v.trim() }
        all["host"] = base.substringAfter("://").substringBefore('/')
        all["x-amz-content-sha256"] = payloadHash
        all["x-amz-date"] = time
        val names = all.keys.joinToString(";")
        val canonical = method + "\n" + encodePath(path) + "\n\n" + all.entries.joinToString("") { "${it.key}:${it.value}\n" } + "\n" + names + "\n" + payloadHash
        val scope = "$day/$region/s3/aws4_request"
        val toSign = "AWS4-HMAC-SHA256\n$time\n$scope\n" + Uploads.sha256(canonical.toByteArray())
        val key = hmac(hmac(hmac(hmac("AWS4$secretKey".toByteArray(), day), region), "s3"), "aws4_request")
        val sig = hmac(key, toSign).joinToString("") { "%02x".format(it) }
        all["authorization"] = "AWS4-HMAC-SHA256 Credential=$accessKey/$scope,SignedHeaders=$names,Signature=$sig"
        all.remove("host")
        return all
    }
}
