package com.perkus.imagoedit.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException

private val directory get() = File(appDir, "color_correction_templates")
private val templateIO = Dispatchers.IO.limitedParallelism(1)

internal data class CorrectionTemplate(
    val name: String,
    val values: List<List<Int>>,
    val levels: List<ChannelLevels>,
    val hue: Float,
    val saturation: Float,
    val brightness: Float,
    val id: String
) {
    private val file get() = File(directory, "$id.json")

    suspend fun save() = withContext(templateIO) {
        val json = JSONObject().put("name", name).put("hue", hue.toDouble())
            .put("saturation", saturation.toDouble()).put("brightness", brightness.toDouble())
        Correction.entries.forEach { if (it.sliders.isNotEmpty()) json.put(it.name, JSONArray(values[it.ordinal])) }
        json.put(Correction.Levels.name, JSONArray(levels.map { listOf(it.black, it.mid, it.white, it.low, it.high) }))
        directory.mkdirs()
        file.writeAtomic(json.toString())
    }

    suspend fun delete(): Unit = withContext(templateIO) {
        if (!file.delete()) throw IOException(file.path)
    }

    companion object {
        val byName = compareBy(String.CASE_INSENSITIVE_ORDER, CorrectionTemplate::name)

        suspend fun load(): List<CorrectionTemplate> = withContext(templateIO) {
            val dir = directory
            if (!dir.exists()) return@withContext emptyList()
            val files = dir.listFiles { f -> f.extension == "json" && f.isFile } ?: throw IOException(dir.path)
            files.mapNotNull { file ->
                try {
                    val json = JSONObject(file.readText())
                    val values = Correction.entries.map { correction ->
                        val a = json.optJSONArray(correction.name)
                        List(correction.sliders.size) { a?.optInt(it) ?: 0 }
                    }
                    val channels = json.optJSONArray(Correction.Levels.name)
                    val levels = List(ChannelLevels.CHANNELS) { i ->
                        val a = channels?.optJSONArray(i) ?: return@List ChannelLevels.neutral
                        val max = ChannelLevels.MAX
                        val black = a.optInt(0).coerceIn(0, max - 1)
                        val low = a.optInt(3).coerceIn(0, max)
                        ChannelLevels(black, a.optInt(1, max / 2).coerceIn(0, max), a.optInt(2, max).coerceIn(black + 1, max),
                            low, a.optInt(4, max).coerceIn(low, max))
                    }
                    fun channel(key: String) = json.getDouble(key).toFloat().also { if (!it.isFinite()) throw JSONException(key) }
                    CorrectionTemplate(json.getString("name"), values, levels, channel("hue"), channel("saturation"), channel("brightness"), file.nameWithoutExtension)
                } catch (_: JSONException) {
                    null
                }
            }.sortedWith(byName)
        }
    }
}
