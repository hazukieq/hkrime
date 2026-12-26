package com.hazukieq.hkrime.deploy

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import com.hazukieq.hkrime.core.nativeengine.HkCoreNative
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import timber.log.Timber

/**
 * Pure-Kotlin coalescing build queue (JVM unit-testable).
 *
 * While a build is active for a `(sharedDir, userDir)` key, incoming requests coalesce into
 * a single follow-up job whose `forceRebuild` is the logical OR of every coalesced request,
 * ensuring a forced rebuild intent is never dropped while keeping all callers notified.
 */
internal class CoalescingBuildQueue<R>(
    private val dispatch: (job: CoalescedJob<R>, onDone: () -> Unit) -> Unit,
) {
    data class Key(val sharedDir: String, val userDir: String)

    data class CoalescedJob<R>(
        val key: Key,
        val forceRebuild: Boolean,
        val waiters: List<PendingWaiter<R>>,
    )

    data class PendingWaiter<R>(
        val requestId: Long,
        val configVersion: Long,
        val reply: R,
    )

    private class PendingBucket<R>(
        var forceRebuild: Boolean,
        val waiters: MutableList<PendingWaiter<R>> = ArrayList(),
    )

    private val lock = Any()
    private var running = false
    private val pendingOrder = ArrayDeque<Key>()
    private val pending = LinkedHashMap<Key, PendingBucket<R>>()

    fun enqueue(
        sharedDir: String,
        userDir: String,
        requestId: Long,
        configVersion: Long,
        forceRebuild: Boolean,
        reply: R,
    ) {
        val key = Key(sharedDir, userDir)
        val waiter = PendingWaiter(requestId, configVersion, reply)
        val immediate: CoalescedJob<R>?
        synchronized(lock) {
            if (!running) {
                running = true
                immediate = CoalescedJob(key, forceRebuild, listOf(waiter))
            } else {
                val existing = pending[key]
                if (existing != null) {
                    existing.forceRebuild = existing.forceRebuild || forceRebuild
                    existing.waiters.add(waiter)
                } else {
                    pending[key] = PendingBucket(forceRebuild, mutableListOf(waiter))
                    pendingOrder.addLast(key)
                }
                immediate = null
            }
        }
        if (immediate != null) {
            runJob(immediate)
        }
    }

    private fun runJob(job: CoalescedJob<R>) {
        dispatch(job) {
            val next: CoalescedJob<R>?
            synchronized(lock) {
                val nextKey = pendingOrder.removeFirstOrNull()
                if (nextKey != null) {
                    val bucket = pending.remove(nextKey)
                    if (bucket != null) {
                        next = CoalescedJob(nextKey, bucket.forceRebuild, bucket.waiters.toList())
                    } else {
                        running = false
                        next = null
                    }
                } else {
                    running = false
                    next = null
                }
            }
            if (next != null) {
                runJob(next)
            }
        }
    }
}

/**
 * Isolated `:dict_builder` process service that compiles and validates `.hkdict` files
 * using `hk_prepare_dictionaries`. Never opens user databases, neural caches, or sessions.
 */
class DictionaryBuildService : Service() {

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "hkrime-dict-builder").apply { isDaemon = true }
    }
    private val destroyed = AtomicBoolean(false)

    private val buildQueue = CoalescingBuildQueue<Messenger?> { job, onDone ->
        executor.execute {
            val t0 = System.nanoTime()
            var ok = false
            var errCode = ""
            var errMsg = ""
            try {
                ok = runPreparedBuildWithFileLock(
                    sharedDir = job.key.sharedDir,
                    userDir = job.key.userDir,
                    forceRebuild = job.forceRebuild,
                )
                if (!ok) {
                    errCode = "BUILD_FAILED"
                    errMsg = "hk_prepare_dictionaries returned false"
                }
            } catch (t: Throwable) {
                errCode = "BUILD_EXCEPTION"
                errMsg = t.message ?: t.javaClass.simpleName
                Timber.e(t, "DictionaryBuildService: build failed")
            }
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
            for (waiter in job.waiters) {
                sendReply(
                    replyTo = waiter.reply,
                    requestId = waiter.requestId,
                    configVersion = waiter.configVersion,
                    success = ok,
                    elapsedMs = elapsedMs,
                    errorCode = errCode,
                    errorMsg = errMsg,
                )
            }
            onDone()
        }
    }

    private val incomingHandler = object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            if (msg.what != MSG_PREPARE) {
                super.handleMessage(msg)
                return
            }
            val data = msg.data ?: Bundle.EMPTY
            val requestId = data.getLong(KEY_REQUEST_ID, -1L)
            val sharedDir = data.getString(KEY_SHARED_DIR).orEmpty()
            val userDir = data.getString(KEY_USER_DIR).orEmpty()
            val configVersion = data.getLong(KEY_CONFIG_VERSION, 0L)
            val forceRebuild = data.getBoolean(KEY_FORCE_REBUILD, false)
            val replyTo = msg.replyTo
            if (requestId < 0L || sharedDir.isEmpty() || userDir.isEmpty()) {
                sendReply(
                    replyTo = replyTo,
                    requestId = requestId,
                    configVersion = configVersion,
                    success = false,
                    elapsedMs = 0L,
                    errorCode = "INVALID_REQUEST",
                    errorMsg = "Missing required request parameters",
                )
                return
            }
            buildQueue.enqueue(
                sharedDir = sharedDir,
                userDir = userDir,
                requestId = requestId,
                configVersion = configVersion,
                forceRebuild = forceRebuild,
                reply = replyTo,
            )
        }
    }

    private val messenger = Messenger(incomingHandler)

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onDestroy() {
        destroyed.set(true)
        executor.shutdown()
        super.onDestroy()
    }

    private fun runPreparedBuildWithFileLock(
        sharedDir: String,
        userDir: String,
        forceRebuild: Boolean,
    ): Boolean {
        val dir = File(userDir)
        if (!dir.exists() && !dir.mkdirs()) {
            return false
        }
        val lockFile = File(dir, ".build.lock")
        FileOutputStream(lockFile, true).use { fos ->
            val fileLock = fos.channel.lock()
            try {
                return HkCoreNative.prepareDictionaries(sharedDir, userDir, forceRebuild)
            } finally {
                runCatching { fileLock.release() }
            }
        }
    }

    private fun sendReply(
        replyTo: Messenger?,
        requestId: Long,
        configVersion: Long,
        success: Boolean,
        elapsedMs: Long,
        errorCode: String,
        errorMsg: String,
    ) {
        if (replyTo == null || destroyed.get()) return
        val reply = Message.obtain(null, MSG_RESULT).apply {
            data = Bundle().apply {
                putLong(KEY_REQUEST_ID, requestId)
                putLong(KEY_CONFIG_VERSION, configVersion)
                putBoolean(KEY_SUCCESS, success)
                putLong(KEY_ELAPSED_MS, elapsedMs)
                putString(KEY_ERROR_CODE, errorCode)
                putString(KEY_ERROR_MSG, errorMsg)
            }
        }
        try {
            replyTo.send(reply)
        } catch (e: RemoteException) {
            Timber.w(e, "DictionaryBuildService: failed to deliver reply for req=%d", requestId)
        }
    }

    companion object {
        const val MSG_PREPARE = 1
        const val MSG_RESULT = 2

        const val KEY_REQUEST_ID = "request_id"
        const val KEY_SHARED_DIR = "shared_dir"
        const val KEY_USER_DIR = "user_dir"
        const val KEY_CONFIG_VERSION = "config_version"
        const val KEY_FORCE_REBUILD = "force_rebuild"

        const val KEY_SUCCESS = "success"
        const val KEY_ELAPSED_MS = "elapsed_ms"
        const val KEY_ERROR_CODE = "error_code"
        const val KEY_ERROR_MSG = "error_msg"
    }
}
