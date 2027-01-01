package moe.kirikira.tsuzuru.core

/**
 * Cloud sync contract. Nothing implements [RemoteStore] yet; docs/SYNC.md describes how R2, a Worker
 * or the blog's GitHub repository would. The rules that decide what happens to each document live
 * here, free of any platform or network code, so the desktop and web versions can share them.
 */
interface RemoteStore {
    /** Everything that changed after [cursor]; null means from the start. */
    fun changes(cursor: String?): Page
    fun fetch(id: String): ByteArray

    /** Must fail with [Conflict] when the remote version is no longer [ifMatch] (null: must not exist). */
    fun store(id: String, content: ByteArray, ifMatch: String?): String
    fun delete(id: String, ifMatch: String)

    class Page(val entries: List<RemoteEntry>, val cursor: String)
    class Conflict : Exception()
}

/** [version] is opaque (ETag, git blob sha); [hash] is the SHA-256 of the content, null when deleted. */
data class RemoteEntry(val id: String, val version: String, val hash: String?)

/** [hash] is null for a local deletion. [baseHash]/[baseVersion] are from the last successful sync. */
data class LocalEntry(val id: String, val hash: String?, val baseHash: String?, val baseVersion: String?)

enum class SyncAction { NONE, UPLOAD, DOWNLOAD, DELETE_REMOTE, DELETE_LOCAL, MARK_SYNCED, FORGET, KEEP_BOTH }

object SyncPlanner {
    /** [remote] is null when the store has never heard of the document. */
    fun decide(local: LocalEntry?, remote: RemoteEntry?): SyncAction {
        if (local == null) return if (remote?.hash != null) SyncAction.DOWNLOAD else SyncAction.NONE
        val remoteHash = remote?.hash
        val localChanged = local.hash != local.baseHash
        val remoteChanged = remoteHash != local.baseHash
        return when {
            local.hash == null && remoteHash == null -> SyncAction.FORGET
            local.hash == remoteHash -> if (localChanged || local.baseVersion != remote?.version) SyncAction.MARK_SYNCED else SyncAction.NONE
            !localChanged -> if (remoteHash == null) SyncAction.DELETE_LOCAL else SyncAction.DOWNLOAD
            !remoteChanged -> if (local.hash == null) SyncAction.DELETE_REMOTE else SyncAction.UPLOAD
            // Edited on one side and deleted on the other: the text wins.
            local.hash == null -> SyncAction.DOWNLOAD
            remoteHash == null -> SyncAction.UPLOAD
            else -> SyncAction.KEEP_BOTH
        }
    }
}
