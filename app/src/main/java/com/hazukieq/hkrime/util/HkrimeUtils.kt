package com.hazukieq.hkrime.util

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import com.blankj.utilcode.util.ToastUtils
import com.hazukieq.hkrime.R
import com.hazukieq.hkrime.core.Hkrime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.system.exitProcess
import timber.log.Timber

/**
 * Wrapper of often-used native methods in [Hkrime].
 **/
object HkrimeUtils {
    private const val DEPLOY_CHANNEL_ID = "hkrime_deploy"
    private const val DEPLOY_NOTIFICATION_ID = 1001

    private fun ensureDeployChannel(nm: NotificationManager) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (nm.getNotificationChannel(DEPLOY_CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    DEPLOY_CHANNEL_ID,
                    "方案与词库部署",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "显示输入方案与词典编译进度"
                    setShowBadge(false)
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    private fun postDeployNotification(
        context: Context,
        title: String,
        text: String,
        ongoing: Boolean,
    ) {
        runCatching {
            val appCtx = context.applicationContext
            val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return
            ensureDeployChannel(nm)
            val builder = NotificationCompat.Builder(appCtx, DEPLOY_CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_app_icon)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(ongoing)
                .setAutoCancel(!ongoing)
                .setOnlyAlertOnce(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
            if (ongoing) {
                builder.setProgress(0, 0, true)
            } else {
                builder.setProgress(0, 0, false)
            }
            nm.notify(DEPLOY_NOTIFICATION_ID, builder.build())
        }.onFailure { Timber.w(it, "postDeployNotification failed") }
    }

    internal fun showColdInitNotification(context: Context, done: Boolean, ok: Boolean = true) {
        if (!done) {
            postDeployNotification(
                context,
                title = "客语输入法 · 首次初始化词库",
                text = "正在编译内置词典索引，完成后即可输入…",
                ongoing = true,
            )
        } else {
            postDeployNotification(
                context,
                title = if (ok) "客语输入法 · 词库已就绪" else "客语输入法 · 初始化失败",
                text = if (ok) "方案与词库准备完成" else "请查看 logs/hkrime-deploy.log",
                ongoing = false,
            )
        }
    }

    /** Check Hkrime backend health. **/
    fun check() {
        Hkrime.check(true)
        exitProcess(0) // Clear the memory
    }

    /**
     * 重新初始化並部署 Hkrime，默認 full=false 增量檢測變更；full=true 強制完整重建。
     * 在 IO 線程「鎖外」完成原生存量/全量構建，主線程全程零阻塞（杜絕部署 ANR），
     * 並通過系統通知欄實時展示部署進度與結果。
     */
    suspend fun deploy(context: Context, full: Boolean = false) = withContext(Dispatchers.IO) {
        val session = DeployLog.begin(context, full)
        var failure: Throwable? = null
        var ok = false
        val t0 = System.nanoTime()
        postDeployNotification(
            context,
            title = "客语输入法 · 正在部署",
            text = if (full) "正在全量编译方案与词库，请稍候…" else "正在增量更新方案与词库…",
            ongoing = true,
        )
        try {
            ok = Hkrime.deployOffLock(full = full, context = context.applicationContext)
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000
            Timber.i("deployOffLock: full=%b ok=%b total=%dms", full, ok, elapsedMs)
            val secStr = String.format("%.1fs", elapsedMs / 1000.0)
            if (ok) {
                postDeployNotification(
                    context,
                    title = "客语输入法 · 部署完成",
                    text = "方案与词库已就绪（耗时 $secStr）",
                    ongoing = false,
                )
            } else {
                postDeployNotification(
                    context,
                    title = "客语输入法 · 部署失败",
                    text = "请检查方案配置或 logs/hkrime-deploy.log",
                    ongoing = false,
                )
            }
        } catch (t: Throwable) {
            failure = t
            postDeployNotification(
                context,
                title = "客语输入法 · 部署异常",
                text = t.message ?: "请查看 logs/hkrime-deploy.log",
                ongoing = false,
            )
            throw t
        } finally {
            DeployLog.end(context, session, failure, ok)
            Timber.i("deploy log: %s", session.file?.path ?: "(unavailable)")
        }
        ToastUtils.showLong(if (ok) R.string.deploy_finish else R.string.deploy_finish)
    }

    /**
     * 初始化 Hkrime 後排本地同步任務，等待維護寫盤完成再銷毀並重新初始化。
     * 只在 IO 線程 join；同步導出不代表上傳至網絡。
     * @return 同步任務是否成功排隊執行
     */
    suspend fun sync(context: Context): Boolean = withContext(Dispatchers.IO) {
        com.hazukieq.hkrime.deploy.AndroidDeployCoordinator.withSyncInFlight {
            Hkrime.get(context, false)          // 冷啟動時先按 App 的 shared/user dir 初始化
            val scheduled = Hkrime.sync_user_data()
            val syncDir = runCatching { Hkrime.get_sync_dir() }.getOrNull()
            Timber.i("sync: scheduled=%b syncDir=%s", scheduled, syncDir ?: "(null)")
            // 無論 scheduled 真假都 join：可能是別的 maintenance 正在跑，等它收尾；
            // 沒有線程時 join 是 no-op。
            Hkrime.join_maintenance_thread()
            val files = syncDir?.let { dir ->
                runCatching {
                    File(dir).walkTopDown().filter { it.isFile }.take(20).map { it.name }.toList()
                }.getOrNull()
            } ?: emptyList()
            Timber.i(
                "sync: finished dir=%s exists=%b files(%d)=%s",
                syncDir ?: "(null)", syncDir?.let { File(it).isDirectory } == true, files.size, files,
            )
            Hkrime.deployOffLock(full = false, context = context.applicationContext)
            scheduled
        }
    }
}
