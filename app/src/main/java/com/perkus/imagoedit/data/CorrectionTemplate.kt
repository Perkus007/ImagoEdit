package com.perkus.imagoedit.data

import android.graphics.ColorSpace.Rgb
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal data class CorrectionTemplate(
    val name: String,
    val values: List<List<Int>>,
    val levels: List<ChannelLevels>,
    val hue: Float,
    val saturation: Float,
    val brightness: Float,
    val id: String,
    val space: Rgb
) {
    private val filename get() = "$id.json".also { require(childName(id)) }

    suspend fun save(previous: CorrectionTemplate?) = withContext(ProjectTree.io) {
        val dir = ProjectTree.templates
        val existing = dir.file(filename)
        if (previous == null) check(existing == null) else check(existing != null && parse(id, existing.text()) == previous)
        val json = JSONObject().put("name", name).put("rgb", space.json()).put("hue", hue.toDouble())
            .put("saturation", saturation.toDouble()).put("brightness", brightness.toDouble())
        Correction.entries.forEach { if (it.sliders.isNotEmpty()) json.put(it.name, JSONArray(values[it.ordinal])) }
        json.put(Correction.Levels.name, JSONArray(levels.map { listOf(it.black, it.mid, it.white, it.low, it.high) }))
        dir.replace(filename, json.toString()) { parse(id, it) != null }
    }

    suspend fun delete() = withContext(ProjectTree.io) {
        val dir = ProjectTree.templates
        val entry = checkNotNull(dir.file(filename))
        check(parse(id, entry.text()) == this@CorrectionTemplate)
        dir.delete(entry)
    }

    companion object {
        val byName = compareBy(String.CASE_INSENSITIVE_ORDER, CorrectionTemplate::name)

        fun repair() = ProjectTree.templates.repair({ it.endsWith(".json") && childName(it.dropLast(5)) }) { name, text ->
            parse(name.dropLast(5), text) != null
        }

        suspend fun load(): List<CorrectionTemplate> = withContext(ProjectTree.io) {
            ProjectTree.templates.all.mapNotNull { file ->
                if (file.directory || !file.name.endsWith(".json") || file.name.startsWith(".ie-")) return@mapNotNull null
                val id = file.name.dropLast(5)
                if (childName(id)) parse(id, file.text()) else null
            }.sortedWith(byName)
        }

        private fun parse(id: String, text: String): CorrectionTemplate? = try {
            val json = JSONObject(text)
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
            CorrectionTemplate(json.getString("name"), values, levels, channel("hue"), channel("saturation"), channel("brightness"), id, json.optJSONObject("rgb")?.readRgb() ?: srgb)
        } catch (_: JSONException) { null } catch (_: IllegalArgumentException) { null }
    }
}
