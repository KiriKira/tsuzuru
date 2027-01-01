package moe.kirikira.tsuzuru.data

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import moe.kirikira.tsuzuru.core.UploadException
import moe.kirikira.tsuzuru.core.Uploads
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Sends queued pictures. A picture is tried the moment it is inserted; whatever does not get through
 * is left to a job the system runs when there is a network, even after a reboot.
 */
object Uploader {
    private lateinit var app: Context
    private val worker = Executors.newSingleThreadExecutor()
    private val queued = AtomicBoolean()

    /** Main thread. Gets the local reference and its new address. */
    var onUploaded: ((String, String) -> Unit)? = null
    var openDoc: String? = null

    fun init(c: Context) {
        app = c.applicationContext
        worker.execute { Store.pending(true).forEach { badge(it) } }
        kick()
    }

    private fun badge(r: ImageRow) {
        when {
            r.url != null -> Images.badges.remove(r.local)
            r.stuck -> Images.badges[r.local] = Images.Upload.FAILED
            else -> Images.badges[r.local] = Images.Upload.WAITING
        }
        Images.notify(r.local)
    }

    /** Starts now if nothing is running. [retry] also picks up pictures the host had refused. */
    fun kick(retry: Boolean = false, done: ((left: Int) -> Unit)? = null) {
        if (!queued.compareAndSet(false, true) && !retry && done == null) return
        worker.execute {
            queued.set(false)
            if (retry) Store.unstick()
            val left = run()
            if (left > 0) schedule()
            done?.let { f -> Store.main.post { f(Store.pending(true).size) } }
        }
    }

    /** Uploads what it can and returns how many are still worth trying. */
    private fun run(): Int {
        val host = Prefs.imageHost() ?: return 0.also { Store.pending(true).forEach(::badge) }
        val net = app.getSystemService(android.net.ConnectivityManager::class.java)
        if (Prefs.wifiOnly && net.isActiveNetworkMetered) return Store.pending(false).size
        var any = false
        var offline = false
        for (r in Store.pending(false)) {
            if (offline) break
            val f = Store.imageFile(r.hash, r.ext)
            if (!f.exists()) {
                Store.uploadFailed(r.hash, "本地文件不见了", true)
                continue
            }
            try {
                Images.badges[r.local] = Images.Upload.SENDING
                Images.notify(r.local)
                val (req, expected) = Uploads.request(host, f.readBytes(), r.hash, r.ext, Instant.now())
                val (status, body) = send(req.method, req.url, req.headers, req.body)
                val url = Uploads.result(host, expected, status, body)
                Store.uploaded(r.hash, url)
                any = true
                Images.badges.remove(r.local)
                Store.main.post { onUploaded?.invoke(r.local, url) }
            } catch (e: UploadException) {
                Store.uploadFailed(r.hash, e.message.orEmpty(), !e.retry)
                Store.image(r.hash)?.let(::badge)
            } catch (e: IOException) {
                Store.uploadFailed(r.hash, "网络不通", false)
                Store.image(r.hash)?.let(::badge)
                offline = true
            } catch (e: RuntimeException) {
                // A malformed endpoint, for instance.
                Store.uploadFailed(r.hash, e.message ?: "图床设置有误", true)
                Store.image(r.hash)?.let(::badge)
            }
        }
        if (any) Store.settle(openDoc)
        return Store.pending(false).size
    }

    /** Throws with the host's reason when it does not work. */
    fun test(host: moe.kirikira.tsuzuru.core.ImageHost): String {
        val bmp = android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(0xFFE53935.toInt()) }
        val png = java.io.ByteArrayOutputStream().also { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val (req, expected) = Uploads.request(host, png, Uploads.sha256(png), "png", Instant.now())
        val (status, body) = send(req.method, req.url, req.headers, req.body)
        return Uploads.result(host, expected, status, body)
    }

    private fun send(method: String, url: String, headers: Map<String, String>, body: ByteArray): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 15_000
        c.readTimeout = 60_000
        c.doOutput = true
        c.setFixedLengthStreamingMode(body.size)
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        try {
            c.outputStream.use { it.write(body) }
            val s = c.responseCode
            val t = (if (s < 400) c.inputStream else c.errorStream)?.use { String(it.readBytes()) }.orEmpty()
            return s to t
        } finally {
            c.disconnect()
        }
    }

    private fun schedule() {
        val js = app.getSystemService(JobScheduler::class.java)
        if (js.getPendingJob(1) != null) return
        js.schedule(
            JobInfo.Builder(1, ComponentName(app, UploadJob::class.java))
                .setRequiredNetworkType(if (Prefs.wifiOnly) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY)
                .setBackoffCriteria(30_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL).setPersisted(true).build(),
        )
    }

    fun runJob(done: (Boolean) -> Unit) = worker.execute { done(run() > 0) }
}

class UploadJob : JobService() {
    override fun onStartJob(p: JobParameters): Boolean {
        Uploader.runJob { again -> jobFinished(p, again) }
        return true
    }

    override fun onStopJob(p: JobParameters) = true
}
