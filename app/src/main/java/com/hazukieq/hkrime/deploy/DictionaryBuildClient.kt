package com.hazukieq.hkrime.deploy

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import timber.log.Timber

data class DictBuildRequest(
    val requestId: Long,
    val sharedDataDir: String,
    val userDataDir: String,
    val configVersion: Long,
    val forceRebuild: Boolean,
)

data class DictBuildResult(
    val requestId: Long,
    val configVersion: Long,
    val success: Boolean,
    val elapsedMs: Long,
    val errorCode: String,
    val errorMessage: String = "",
)

interface DictBuilderGateway {
    fun build(request: DictBuildRequest, timeoutMs: Long = 120_000L): DictBuildResult
}

/**
 * Bound IPC client for [DictionaryBuildService] running in `:dict_builder`.
 * Converges bind failure, disconnect, binding death, null binding, RemoteException, and timeout
 * to a single terminal [DictBuildResult] per request ID and discards late replies.
 * Automatically unbinds once active in-flight calls drop to 0.
 */
class DictionaryBuildClient(
    context: Context,
) : DictBuilderGateway {

    private val appContext = context.applicationContext
    private val lock = Any()
    private val inFlight = ConcurrentHashMap<Long, CompletableFuture<DictBuildResult>>()
    private val activeClients = AtomicInteger(0)

    private var bound = false
    private var serviceMessenger: Messenger? = null
    private var pendingConnect: CompletableFuture<Messenger>? = null
    private var activeConnection: ServiceConnection? = null

    private val replyThread = HandlerThread("hkrime-dict-build-reply").apply {
        isDaemon = true
        start()
    }
    private val replyHandler = object : Handler(replyThread.looper) {
        override fun handleMessage(msg: Message) {
            if (msg.what != DictionaryBuildService.MSG_RESULT) {
                super.handleMessage(msg)
                return
            }
            val data = msg.data ?: return
            val reqId = data.getLong(DictionaryBuildService.KEY_REQUEST_ID, -1L)
            val future = inFlight.remove(reqId) ?: return // discard late/expired replies
            future.complete(
                DictBuildResult(
                    requestId = reqId,
                    configVersion = data.getLong(DictionaryBuildService.KEY_CONFIG_VERSION, 0L),
                    success = data.getBoolean(DictionaryBuildService.KEY_SUCCESS, false),
                    elapsedMs = data.getLong(DictionaryBuildService.KEY_ELAPSED_MS, 0L),
                    errorCode = data.getString(DictionaryBuildService.KEY_ERROR_CODE).orEmpty(),
                    errorMessage = data.getString(DictionaryBuildService.KEY_ERROR_MSG).orEmpty(),
                ),
            )
        }
    }
    private val replyMessenger = Messenger(replyHandler)

    override fun build(request: DictBuildRequest, timeoutMs: Long): DictBuildResult {
        val future = CompletableFuture<DictBuildResult>()
        inFlight[request.requestId] = future
        activeClients.incrementAndGet()
        try {
            val remote = try {
                acquireMessenger(timeoutMs)
            } catch (t: Throwable) {
                return failRequest(request, "BIND_FAILED", t.message ?: t.javaClass.simpleName)
            }
            val msg = Message.obtain(null, DictionaryBuildService.MSG_PREPARE).apply {
                replyTo = replyMessenger
                data = Bundle().apply {
                    putLong(DictionaryBuildService.KEY_REQUEST_ID, request.requestId)
                    putString(DictionaryBuildService.KEY_SHARED_DIR, request.sharedDataDir)
                    putString(DictionaryBuildService.KEY_USER_DIR, request.userDataDir)
                    putLong(DictionaryBuildService.KEY_CONFIG_VERSION, request.configVersion)
                    putBoolean(DictionaryBuildService.KEY_FORCE_REBUILD, request.forceRebuild)
                }
            }
            try {
                remote.send(msg)
            } catch (e: RemoteException) {
                return failRequest(request, "REMOTE_EXCEPTION", e.message ?: "Remote send failed")
            }
            return try {
                future.get(timeoutMs, TimeUnit.MILLISECONDS)
            } catch (_: TimeoutException) {
                failRequest(request, "TIMEOUT", "Dictionary build timed out after ${timeoutMs}ms")
            } catch (t: Throwable) {
                failRequest(request, "WAIT_ERROR", t.message ?: t.javaClass.simpleName)
            }
        } finally {
            inFlight.remove(request.requestId)
            if (activeClients.decrementAndGet() == 0) {
                unbindLocked()
            }
        }
    }

    private fun failRequest(
        request: DictBuildRequest,
        code: String,
        message: String,
    ): DictBuildResult {
        inFlight.remove(request.requestId)
        return DictBuildResult(
            requestId = request.requestId,
            configVersion = request.configVersion,
            success = false,
            elapsedMs = 0L,
            errorCode = code,
            errorMessage = message,
        )
    }

    private fun failAllInFlight(code: String, message: String) {
        val iterator = inFlight.entries.iterator()
        while (iterator.hasNext()) {
            val (reqId, future) = iterator.next()
            iterator.remove()
            future.complete(
                DictBuildResult(
                    requestId = reqId,
                    configVersion = 0L,
                    success = false,
                    elapsedMs = 0L,
                    errorCode = code,
                    errorMessage = message,
                ),
            )
        }
    }

    private fun acquireMessenger(timeoutMs: Long): Messenger {
        val connectFuture: CompletableFuture<Messenger>
        synchronized(lock) {
            serviceMessenger?.let { return it }
            val existing = pendingConnect
            if (existing != null && !existing.isDone) {
                connectFuture = existing
            } else {
                connectFuture = CompletableFuture()
                pendingConnect = connectFuture
                val conn = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                        if (service == null) {
                            onDisconnect("NULL_BINDER", "Null binder from DictionaryBuildService")
                            return
                        }
                        val msgr = Messenger(service)
                        synchronized(lock) {
                            serviceMessenger = msgr
                            pendingConnect?.complete(msgr)
                            pendingConnect = null
                        }
                    }

                    override fun onServiceDisconnected(name: ComponentName?) {
                        onDisconnect("SERVICE_DISCONNECTED", "DictionaryBuildService disconnected")
                    }

                    override fun onBindingDied(name: ComponentName?) {
                        onDisconnect("BINDING_DIED", "DictionaryBuildService binding died")
                    }

                    override fun onNullBinding(name: ComponentName?) {
                        onDisconnect("NULL_BINDING", "DictionaryBuildService returned null binding")
                    }
                }
                activeConnection = conn
                val intent = Intent(appContext, DictionaryBuildService::class.java)
                val ok = try {
                    appContext.bindService(intent, conn, Context.BIND_AUTO_CREATE)
                } catch (t: Throwable) {
                    Timber.e(t, "DictionaryBuildClient: bindService threw")
                    false
                }
                if (!ok) {
                    bound = false
                    activeConnection = null
                    pendingConnect = null
                    connectFuture.completeExceptionally(IllegalStateException("bindService returned false"))
                } else {
                    bound = true
                }
            }
        }
        return connectFuture.get(timeoutMs.coerceAtMost(15_000L), TimeUnit.MILLISECONDS)
    }

    private fun onDisconnect(code: String, message: String) {
        synchronized(lock) {
            serviceMessenger = null
            val pending = pendingConnect
            pendingConnect = null
            pending?.completeExceptionally(IllegalStateException("$code: $message"))
        }
        failAllInFlight(code, message)
    }

    private fun unbindLocked() {
        val connToUnbind: ServiceConnection?
        synchronized(lock) {
            if (!bound) return
            bound = false
            serviceMessenger = null
            pendingConnect = null
            connToUnbind = activeConnection
            activeConnection = null
        }
        if (connToUnbind != null) {
            runCatching { appContext.unbindService(connToUnbind) }
                .onFailure { Timber.w(it, "DictionaryBuildClient: unbindService failed") }
        }
    }
}
