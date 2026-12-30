package com.hazukieq.hkrime.ime.handwriting

import com.hazukieq.hkrime.BuildConfig
import com.hazukieq.hkrime.data.AppPrefs
import java.io.File
import java.io.FileWriter
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * 手寫軌跡與識別診斷日誌（寫入 `<userDataDir>/logs/hw-diag.jsonl`，僅在後台線程呼叫，零主線程 I/O）。
 * 記錄每次真實觸屏軌跡、C++ 原始 Top-10 候選、過濾後候選、耗時、選詞與退格動作，
 * 便於離線重放真實手指軌跡精準定位識別問題。
 */
object HandwritingDiagLog {
    private const val FILE_NAME = "hw-diag.jsonl"
    private const val MAX_BYTES = 2L * 1024L * 1024L
    private val ENABLED: Boolean = BuildConfig.DEBUG

    private fun logFile(): File? {
        if (!ENABLED) return null
        val base = runCatching { AppPrefs.defaultInstance().conf.userDataDir }.getOrNull()
            ?: return null
        val dir = File(base, "logs")
        runCatching { dir.mkdirs() }
        return File(dir, FILE_NAME)
    }

    @Synchronized
    private fun appendJson(obj: JSONObject) {
        if (!ENABLED) return
        val file = logFile() ?: return
        runCatching {
            if (file.isFile && file.length() > MAX_BYTES) {
                val backup = File(file.parentFile, "$FILE_NAME.1")
                backup.delete()
                file.renameTo(backup)
            }
            FileWriter(file, true).use { fw ->
                fw.write(obj.toString())
                fw.write('\n'.code)
            }
        }
    }

    fun logRecognize(
        modelBytes: Long,
        elapsedMs: Long,
        strokes: List<List<Pair<Float, Float>>>,
        rawTexts: List<String>,
        finalTexts: List<String>,
    ) {
        if (!ENABLED) return
        runCatching {
            var xMin = Float.MAX_VALUE
            var yMin = Float.MAX_VALUE
            var xMax = -Float.MAX_VALUE
            var yMax = -Float.MAX_VALUE
            var nPts = 0
            val strokesJson = JSONArray()
            for (s in strokes) {
                val sArr = JSONArray()
                for ((x, y) in s) {
                    if (x < xMin) xMin = x
                    if (y < yMin) yMin = y
                    if (x > xMax) xMax = x
                    if (y > yMax) yMax = y
                    nPts++
                    val pt = JSONArray()
                    pt.put(x.roundToInt())
                    pt.put(y.roundToInt())
                    sArr.put(pt)
                }
                strokesJson.put(sArr)
            }
            val obj = JSONObject()
            obj.put("ev", "recog")
            obj.put("ts", System.currentTimeMillis())
            obj.put("modelBytes", modelBytes)
            obj.put("ms", elapsedMs)
            obj.put("nStrokes", strokes.size)
            obj.put("nPts", nPts)
            if (nPts > 0) {
                obj.put("bbox", JSONArray(listOf(xMin.roundToInt(), yMin.roundToInt(), xMax.roundToInt(), yMax.roundToInt())))
            }
            obj.put("raw", JSONArray(rawTexts.take(10)))
            obj.put("final", JSONArray(finalTexts.take(10)))
            obj.put("strokes", strokesJson)
            appendJson(obj)
        }
    }

    fun logPick(index: Int, text: String, totalSlots: Int) {
        runCatching {
            val obj = JSONObject()
            obj.put("ev", "pick")
            obj.put("ts", System.currentTimeMillis())
            obj.put("idx", index)
            obj.put("text", text)
            obj.put("slots", totalSlots)
            appendJson(obj)
        }
    }

    fun logBackspace(reason: String, remainingSlots: Int) {
        runCatching {
            val obj = JSONObject()
            obj.put("ev", "bs")
            obj.put("ts", System.currentTimeMillis())
            obj.put("reason", reason)
            obj.put("slots", remainingSlots)
            appendJson(obj)
        }
    }
}
