package com.perkus.imagoedit.data

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.ColorSpace.Rgb
import android.graphics.Paint
import android.graphics.Shader
import android.util.LruCache
import androidx.core.graphics.createBitmap
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

internal val srgb = ColorSpace.get(ColorSpace.Named.SRGB) as Rgb
internal val Bitmap.rgb get() = colorSpace as? Rgb ?: srgb
internal fun Layer.rgb(base: Bitmap?) = base?.rgb ?: profile ?: srgb
internal val Rgb.stored get() = takeUnless { it == srgb }

// Each candidate lies inside the union, so its overlap is its own CIE xy triangle.
internal val Rgb.gamutArea: Double
    get() {
        val p = primaries
        val [rx, ry, gx, gy] = p
        val bx = p[4].toDouble()
        val by = p[5].toDouble()
        return kotlin.math.abs((rx - bx) * (gy - by) - (gx - bx) * (ry - by)) * 0.5
    }

internal fun Rgb.bitmap(w: Int, h: Int) = createBitmap(w, h, Bitmap.Config.ARGB_8888, true, this)
internal fun Rgb.patchTile() = bitmap(TILE, TILE)

internal fun Rgb.json(): JSONObject {
    val named = ColorSpace.Named.entries.getOrNull(id)
    if (named != null && ColorSpace.get(named) == this) return JSONObject().put("named", named.name)
    val t = checkNotNull(transferParameters)
    return JSONObject().put("name", name).put("primaries", JSONArray(primaries)).put("white", JSONArray(whitePoint))
        .put("curve", JSONArray(doubleArrayOf(t.a, t.b, t.c, t.d, t.e, t.f, t.g)))
}

internal fun JSONObject.readRgb(): Rgb {
    if (has("named")) return ColorSpace.get(ColorSpace.Named.valueOf(getString("named"))) as? Rgb ?: throw JSONException("Expected RGB")
    fun values(key: String, n: Int) = getJSONArray(key).let { a -> FloatArray(n) { a.getDouble(it).toFloat() } }
    val t = getJSONArray("curve")
    return Rgb(getString("name"), values("primaries", 6), values("white", 2),
        Rgb.TransferParameters(t.getDouble(0), t.getDouble(1), t.getDouble(2), t.getDouble(3), t.getDouble(4), t.getDouble(5), t.getDouble(6)))
}

private val connectors = object : LruCache<Pair<Rgb, Rgb>, ColorSpace.Connector>(32) {
    override fun create(key: Pair<Rgb, Rgb>): ColorSpace.Connector = ColorSpace.connect(key.first, key.second)
}

internal fun Rgb.convert(channels: FloatArray, dst: Rgb): FloatArray =
    if (this == dst) channels else connectors.get(this to dst)!!.transform(channels)

/** Opaque straight bytes in [space]. Only the sRGB fast path uses a platform color int. */
data class Ink(val bytes: Int, val space: Rgb) {
    fun inSpace(dst: Rgb): Ink {
        if (space == dst) return this
        val v = space.convert(floatArrayOf(Color.red(bytes) / 255f, Color.green(bytes) / 255f, Color.blue(bytes) / 255f), dst)
        return from(v, dst)
    }

    internal val shader by lazy {
        val b = space.bitmap(1, 1)
        b.copyPixelsFromBuffer(ByteBuffer.wrap(byteArrayOf(Color.red(bytes).toByte(), Color.green(bytes).toByte(), Color.blue(bytes).toByte(), -1)))
        BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    }

    fun applyTo(p: Paint) {
        p.color = if (space.isSrgb) bytes else Color.WHITE
        p.shader = if (space.isSrgb) null else shader
    }

    companion object {
        fun from(v: FloatArray, space: Rgb): Ink {
            fun channel(i: Int) = (v[i] * 255).roundToInt().coerceIn(0, 255)
            return Ink(Color.rgb(channel(0), channel(1), channel(2)), space)
        }
    }
}

private fun Rgb.d65() = ColorSpace.adapt(this, ColorSpace.ILLUMINANT_D65) as Rgb

private fun product(a: FloatArray, b: FloatArray) = FloatArray(9) { i ->
    val r = i % 3
    val c = i - r
    a[r] * b[c] + a[r + 3] * b[c + 1] + a[r + 6] * b[c + 2]
}

private const val ENCODE = 16384

internal class RgbTables(private val space: Rgb) {
    private val d65 = space.d65()
    private val m = d65.transform
    val weights = floatArrayOf(m[1], m[4], m[7])

    // Layout shared with kernels.c. The inverse table has finer spacing near black.
    val native: ByteBuffer by lazy {
        val ref = srgb.d65()
        val buffer = ByteBuffer.allocateDirect((256 + 3 + 18) * 4 + ENCODE).order(ByteOrder.nativeOrder())
        val floats = buffer.asFloatBuffer()
        val decode = space.eotf
        for (i in 0..255) floats.put(decode.applyAsDouble(i / 255.0).toFloat())
        floats.put(weights).put(product(ref.inverseTransform, m)).put(product(d65.inverseTransform, ref.transform))
        buffer.position(floats.position() * 4)
        val encode = space.oetf
        for (i in 0 until ENCODE) {
            val x = i.toDouble() / (ENCODE - 1)
            buffer.put((255 * encode.applyAsDouble(x * x)).roundToInt().coerceIn(0, 255).toByte())
        }
        buffer.rewind()
        buffer.asReadOnlyBuffer()
    }
}

private val profiles = object : LruCache<Rgb, RgbTables>(16) {
    override fun create(key: Rgb) = RgbTables(key)
}

internal val Rgb.tables get() = profiles.get(this)!!
internal val Rgb.colorTables get() = if (isSrgb) null else tables.native
internal val Bitmap.colorTables get() = rgb.colorTables
