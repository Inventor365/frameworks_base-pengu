/*
 * Copyright (C) 2026 The PenguinOS Project
 * SPDX-FileCopyrightText: Lunaris AOSP (glass shader and wallpaper blur)
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.keyguard.ui.view

import android.app.ActivityManager
import android.app.WallpaperManager
import android.content.Context
import android.database.ContentObserver
import android.graphics.Bitmap
import android.net.Uri
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import android.util.Log
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import java.util.concurrent.Executors
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import com.android.systemui.clocks.glass.ClockGlassWallpaper as CustomClockGlassWallpaper
import com.android.systemui.qs.shared.style.LiquidGlass
import com.android.systemui.clocks.glass.glassFallbackPicture

const val CLOCK_GLASS_SETTING = "lock_screen_clock_glass"

/** With the clock glass on, keep the date, weather and other text out of the glass. */
const val CLOCK_GLASS_CLOCK_ONLY_SETTING = "lock_screen_clock_glass_clock_only"

private const val TAG = "ClockGlass"

/** The wallpaper & style gallery draws its live wallpapers here as a still picture. */
private val GALLERY_URI = Uri.parse("content://com.android.wallpaper.clockglass/wallpaper")

/** Draws a clock [view] as glass for the picker previews. Run the returned handle to stop. */
class ClockGlassViewEffect(private val view: View) : ViewTreeObserver.OnPreDrawListener {
    private val context = view.context
    private val location = IntArray(2)
    private var material: ClockGlassMaterial? = null
    private var shader: RuntimeShader? = null
    private var applied = FloatArray(5) { Float.NaN }
    private var effectSet = false

    private val observer =
        object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) = refresh()
        }
    private val wallpaper = Runnable { refresh() }

    fun attach(): () -> Unit {
        context.contentResolver.registerContentObserver(
            Settings.Secure.getUriFor(CLOCK_GLASS_SETTING),
            false,
            observer,
            UserHandle.USER_ALL,
        )
        ClockGlassWallpaper.listen(context, wallpaper)
        val tree = view.viewTreeObserver
        tree.addOnPreDrawListener(this)
        refresh()
        return {
            context.contentResolver.unregisterContentObserver(observer)
            ClockGlassWallpaper.unlisten(wallpaper)
            (if (tree.isAlive) tree else view.viewTreeObserver).removeOnPreDrawListener(this)
            view.setRenderEffect(null)
            effectSet = false
        }
    }

    private fun refresh() {
        val enabled =
            Settings.Secure.getIntForUser(
                context.contentResolver,
                CLOCK_GLASS_SETTING,
                0,
                ActivityManager.getCurrentUser(),
            ) != 0
        val next = if (enabled) ClockGlassWallpaper.current(context) else null
        if (next !== material) {
            material = next
            shader = next?.newShader()
            applied.fill(Float.NaN)
        }
        update()
        view.invalidate()
    }

    override fun onPreDraw(): Boolean {
        update()
        return true
    }

    private fun update() {
        val material = material
        val shader = shader
        if (material == null || shader == null || view.width <= 0 || view.height <= 0) {
            if (effectSet) {
                view.setRenderEffect(null)
                effectSet = false
            }
            return
        }
        // The glyph is drawn scaled by its own and its parents' scale (the preview fits the
        // large clock); the wallpaper picture is the screen at a smaller size.
        var scale = view.scaleX
        var parent = view.parent
        while (parent is View) {
            scale *= parent.scaleX
            parent = parent.parent
        }
        view.getLocationInWindow(location)
        val x = location[0].toFloat()
        val y = location[1].toFloat()
        val w = view.width.toFloat()
        val h = view.height.toFloat()
        if (applied[0] == x && applied[1] == y && applied[2] == scale && applied[3] == w &&
            applied[4] == h) {
            return
        }
        applied[0] = x
        applied[1] = y
        applied[2] = scale
        applied[3] = w
        applied[4] = h
        val k = material.scale
        shader.setFloatUniform("mapX", k * scale, 0f, k * x)
        shader.setFloatUniform("mapY", 0f, k * scale, k * y)
        shader.setFloatUniform("mapW", 0f, 0f, 1f)
        shader.setFloatUniform("glyphSize", w, h)
        shader.setFloatUniform("glyphOrigin", 0f, 0f)
        shader.setFloatUniform("shadowOffset", 0f, -3f / scale)
        shader.setFloatUniform("shadowRadius", 10f / scale, 10f / scale)
        // Like Lunaris, the glass reads a softened copy of the digits so its edges stay smooth.
        val soften = GLYPH_SOFTEN_DP * view.resources.displayMetrics.density
        view.setRenderEffect(
            RenderEffect.createChainEffect(
                RenderEffect.createRuntimeShaderEffect(shader, "glyph"),
                RenderEffect.createBlurEffect(soften, soften, Shader.TileMode.DECAL),
            )
        )
        effectSet = true
    }
}

/** Blur of the glyph the glass is shaped from (Lunaris glyphBlur 36, at about 3 px per dp). */
private const val GLYPH_SOFTEN_DP = 1.2f

/** The lock wallpaper at a small size, clear and blurred, to fill the clock with. */
class ClockGlassMaterial(
    val clear: Bitmap,
    val blurred: Bitmap,
    val sides: Bitmap,
    val screenWidth: Int,
    val screenHeight: Int,
) {
    /** Screen pixels to [clear] pixels. */
    val scale: Float = clear.width.toFloat() / screenWidth

    fun newShader(): RuntimeShader {
        fun bitmapShader(bitmap: Bitmap) =
            BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                setFilterMode(BitmapShader.FILTER_MODE_LINEAR)
                setLocalMatrix(
                    Matrix().apply {
                        setScale(
                            clear.width.toFloat() / bitmap.width,
                            clear.height.toFloat() / bitmap.height,
                        )
                    }
                )
            }
        val angle = Math.toRadians(RIM_ROTATION)
        return RuntimeShader(SHADER).apply {
            setInputShader("clear", bitmapShader(clear))
            setInputShader("blurred", bitmapShader(blurred))
            setInputShader("blurSides", bitmapShader(sides))
            setFloatUniform("blurAmount", 1f)
            setFloatUniform("refraction", 0.094f)
            setFloatUniform("refractionWidth", 0.030f)
            setFloatUniform("chromatic", 0.014f)
            setFloatUniform("contrast", 1.47f)
            setFloatUniform("rimStrength", 2.6f)
            setFloatUniform("rimTrig", cos(angle).toFloat(), sin(angle).toFloat())
            setFloatUniform("softRim", 1.05f, 0.85f, 0.49f)
            setFloatUniform("borderStrength", 0f)
            setFloatUniform("rimWidth", 0.92f)
            setFloatUniform("dateLens", 0f)
            setFloatUniform("dateFade", 1f)
            setFloatUniform("shadowStrength", 0.35f)
            setFloatUniform("shadowOffset", 0f, -3f)
            setFloatUniform("shadowRadius", 10f, 10f)
            setFloatUniform("outline", 0f)
            setColorUniform("tint", Color.WHITE)
            setFloatUniform("tintOpacity", 0.2f)
            setFloatUniform("wallpaperSize", clear.width.toFloat(), clear.height.toFloat())
            setFloatUniform("mapX", 1f, 0f, 0f)
            setFloatUniform("mapY", 0f, 1f, 0f)
            setFloatUniform("mapW", 0f, 0f, 1f)
            setFloatUniform("glyphSize", 1f, 1f)
            setFloatUniform("glyphOrigin", 0f, 0f)
        }
    }

    companion object {
        private const val RIM_ROTATION = 141.0
        const val BLUR_RADIUS = 120
        private const val MAX_WIDTH = 540f

        fun prepare(
            background: Bitmap,
            screenWidth: Int,
            screenHeight: Int,
            blurRadius: Int = BLUR_RADIUS,
        ): ClockGlassMaterial {
            val scale = minOf(1f, MAX_WIDTH / background.width)
            val width = maxOf(1, (background.width * scale).toInt())
            val height = maxOf(1, (background.height * scale).toInt())
            val clear = Bitmap.createScaledBitmap(background, width, height, true)
            val blurred = blur(clear, blurRadius, maxOf(screenWidth, screenHeight))
            val sides =
                Bitmap.createScaledBitmap(
                    blurred,
                    (width / 2).coerceAtLeast(1),
                    (height / 2).coerceAtLeast(1),
                    true,
                )
            return ClockGlassMaterial(clear, blurred, sides, screenWidth, screenHeight)
        }

        private fun blur(clear: Bitmap, radius: Int, reference: Int): Bitmap {
            val width = clear.width
            val height = clear.height
            val pixels = IntArray(width * height)
            clear.getPixels(pixels, 0, width, 0, 0, width, height)
            val base = maxOf(radius * (height.toFloat() / reference) / 6f, 0.01f)
            val passes = ceil((radius / 6f) * (radius / 6f)).toInt().coerceIn(1, 8)
            val spread = base / sqrt(passes.toFloat())
            var input = pixels
            var output = IntArray(pixels.size)
            repeat(passes) {
                for (horizontal in listOf(true, false)) {
                    blurPass(input, output, width, height, spread, horizontal)
                    val swap = input
                    input = output
                    output = swap
                }
            }
            return Bitmap.createBitmap(input, width, height, Bitmap.Config.ARGB_8888)
        }

        private fun blurPass(
            input: IntArray,
            output: IntArray,
            width: Int,
            height: Int,
            spread: Float,
            horizontal: Boolean,
        ) {
            val offsets =
                floatArrayOf(
                    0f,
                    1.384615f * spread,
                    -1.384615f * spread,
                    3.230769f * spread,
                    -3.230769f * spread,
                )
            val weights = floatArrayOf(0.227027f, 0.316216f, 0.316216f, 0.070270f, 0.070270f)
            val count = if (horizontal) width else height
            val indices = Array(5) { IntArray(count) }
            val next = Array(5) { IntArray(count) }
            val fractions = Array(5) { FloatArray(count) }
            for (tap in 0..4) for (p in 0 until count) {
                val sample = (p + offsets[tap]).coerceIn(0f, (count - 1).toFloat())
                indices[tap][p] = floor(sample).toInt()
                next[tap][p] = (indices[tap][p] + 1).coerceAtMost(count - 1)
                fractions[tap][p] = sample - indices[tap][p]
            }
            for (y in 0 until height) for (x in 0 until width) {
                var red = 0f
                var green = 0f
                var blue = 0f
                var alpha = 0f
                val p = if (horizontal) x else y
                for (tap in 0..4) {
                    val a =
                        input[
                            if (horizontal) y * width + indices[tap][p]
                            else indices[tap][p] * width + x]
                    val b =
                        input[
                            if (horizontal) y * width + next[tap][p] else next[tap][p] * width + x]
                    val t = fractions[tap][p]
                    val weight = weights[tap]
                    red += (((a ushr 16) and 255) * (1f - t) + ((b ushr 16) and 255) * t) * weight
                    green += (((a ushr 8) and 255) * (1f - t) + ((b ushr 8) and 255) * t) * weight
                    blue += ((a and 255) * (1f - t) + (b and 255) * t) * weight
                    alpha += ((a ushr 24) * (1f - t) + (b ushr 24) * t) * weight
                }
                output[y * width + x] =
                    (alpha.roundToInt().coerceIn(0, 255) shl 24) or
                        (red.roundToInt().coerceIn(0, 255) shl 16) or
                        (green.roundToInt().coerceIn(0, 255) shl 8) or
                        blue.roundToInt().coerceIn(0, 255)
            }
        }
    }
}

/** Loads the lock wallpaper for the glass off the main thread, again when it changes. */
object ClockGlassWallpaper {
    private data class Key(val user: Int, val width: Int, val height: Int)

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val listeners = mutableSetOf<Runnable>()
    private var manager: WallpaperManager? = null
    private var appContext: Context? = null
    private var generation = 0
    private var material: ClockGlassMaterial? = null
    private var materialKey: Key? = null
    private var materialGeneration = -1
    private var loading: Key? = null
    // Media artwork drawn over the lock wallpaper, and the glass made from it.
    private var artwork: Bitmap? = null
    private var artworkMaterial: ClockGlassMaterial? = null

    private val changed =
        WallpaperManager.OnColorsChangedListener { _, _ ->
            generation++
            appContext?.let { load(it, keyFor(it)) }
        }
    private val galleryChanged =
        object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean) {
                generation++
                appContext?.let { load(it, keyFor(it)) }
            }
        }

    // Penguin Laboratory's lock screen blur.
    private val blurChanged =
        object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean) {
                generation++
                val app = appContext ?: return
                artwork?.let {
                    artwork = null
                    setArtwork(app, it)
                }
                load(app, keyFor(app))
            }
        }

    private fun blurRadius(context: Context): Int =
        ClockGlassMaterial.BLUR_RADIUS *
            Settings.Secure.getIntForUser(
                    context.contentResolver,
                    LiquidGlass.LOCK_BLUR,
                    100,
                    ActivityManager.getCurrentUser(),
                )
                .coerceIn(0, 200) / 100

    fun listen(context: Context, listener: Runnable) {
        val app = context.applicationContext ?: context
        if (manager == null) {
            appContext = app
            manager = app.getSystemService(WallpaperManager::class.java)
            runCatching { manager?.addOnColorsChangedListener(changed, main, UserHandle.USER_ALL) }
                .onFailure { Log.w(TAG, "Cannot watch wallpaper changes", it) }
            runCatching {
                    app.contentResolver.registerContentObserver(
                        GALLERY_URI,
                        true,
                        galleryChanged,
                        UserHandle.USER_ALL,
                    )
                }
                .onFailure { Log.w(TAG, "Cannot watch the gallery wallpaper", it) }
            app.contentResolver.registerContentObserver(
                Settings.Secure.getUriFor(LiquidGlass.LOCK_BLUR),
                false,
                blurChanged,
                UserHandle.USER_ALL,
            )
        }
        listeners.add(listener)
    }

    fun unlisten(listener: Runnable) {
        listeners.remove(listener)
    }

    /**
     * Fills the glass with [bitmap] while media artwork covers the wallpaper; null returns to the
     * wallpaper.
     */
    fun setArtwork(context: Context, bitmap: Bitmap?) {
        if (bitmap === artwork) return
        artwork = bitmap
        artworkMaterial = null
        CustomClockGlassWallpaper.setArtwork(bitmap)
        if (bitmap == null) {
            listeners.toList().forEach { it.run() }
            return
        }
        val key = keyFor(context)
        worker.execute {
            val result =
                runCatching {
                        ClockGlassMaterial.prepare(
                            centerCrop(bitmap, key.width, key.height),
                            key.width,
                            key.height,
                            blurRadius(context),
                        )
                    }
                    .onFailure { Log.w(TAG, "Cannot prepare the clock glass from artwork", it) }
                    .getOrNull()
            main.post {
                if (artwork !== bitmap) return@post
                artworkMaterial = result
                listeners.toList().forEach { it.run() }
            }
        }
    }

    /** The material for the screen as it is now, or null while it loads or without one. */
    fun current(context: Context): ClockGlassMaterial? {
        if (artwork != null) artworkMaterial?.let { return it }
        val key = keyFor(context)
        if (key != materialKey || materialGeneration != generation) load(context, key)
        return material.takeIf { key == materialKey }
    }

    private fun keyFor(context: Context): Key {
        val bounds =
            context.getSystemService(WindowManager::class.java)?.maximumWindowMetrics?.bounds
        val metrics = context.resources.displayMetrics
        return Key(
            ActivityManager.getCurrentUser(),
            (bounds?.width() ?: metrics.widthPixels).coerceAtLeast(1),
            (bounds?.height() ?: metrics.heightPixels).coerceAtLeast(1),
        )
    }

    private fun load(context: Context, key: Key) {
        if (loading == key) return
        loading = key
        val version = generation
        val app = context.applicationContext ?: context
        val radius = blurRadius(app)
        worker.execute {
            val result =
                runCatching {
                        val userContext = app.createContextAsUser(UserHandle.of(key.user), 0)
                        val picture =
                            runCatching { decode(userContext, key.width, key.height) }
                                .onFailure { Log.w(TAG, "Cannot read the wallpaper", it) }
                                .getOrNull()
                                ?: glassFallbackPicture(userContext, key.width, key.height)
                        ClockGlassMaterial.prepare(picture, key.width, key.height, radius)
                    }
                    .onFailure { Log.w(TAG, "Cannot prepare the clock glass", it) }
                    .getOrNull()
            main.post {
                if (loading == key) loading = null
                material = result
                materialKey = key
                materialGeneration = version
                listeners.toList().forEach { it.run() }
            }
        }
    }

    private fun decode(context: Context, width: Int, height: Int): Bitmap? {
        val wm = context.getSystemService(WallpaperManager::class.java) ?: return null
        val which =
            if (wm.getWallpaperId(WallpaperManager.FLAG_LOCK) >= 0) WallpaperManager.FLAG_LOCK
            else WallpaperManager.FLAG_SYSTEM
        // A live wallpaper has no picture to sample, but the gallery's ones draw one for the glass.
        val live = wm.getWallpaperInfo(which)
        if (live != null) {
            if (live.packageName != "com.android.wallpaper" ||
                (!live.serviceName.endsWith(".GalleryWallpaperService") &&
                    !live.serviceName.endsWith(".GalleryEffectService"))) return null
            val uri = GALLERY_URI.buildUpon()
                .appendQueryParameter("width", width.toString())
                .appendQueryParameter("height", height.toString())
                .appendQueryParameter("lock", if (which == WallpaperManager.FLAG_LOCK) "1" else "0")
                .build()
            return context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
        }
        fun open() = wm.getWallpaperFile(which)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open()?.use { BitmapFactory.decodeFileDescriptor(it.fileDescriptor, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options =
            BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inSampleSize = 1
                while (
                    bounds.outWidth / (inSampleSize * 2) >= width &&
                        bounds.outHeight / (inSampleSize * 2) >= height
                ) inSampleSize *= 2
            }
        val raw =
            open()?.use { BitmapFactory.decodeFileDescriptor(it.fileDescriptor, null, options) }
                ?: return null
        try {
            return centerCrop(raw, width, height)
        } finally {
            raw.recycle()
        }
    }
}

/** The glass fill, from Lunaris AOSP's clock glass, reading its shadow from the clock itself. */
private const val SHADER =
    """
        uniform shader clear;
        uniform shader blurred;
        uniform shader blurSides;
        uniform float blurAmount;
        uniform shader glyph;
        uniform float refraction;
        uniform float refractionWidth;
        uniform float chromatic;
        uniform float contrast;
        uniform float rimStrength;
        uniform float2 rimTrig;
        uniform float3 softRim;
        uniform float borderStrength;
        uniform float rimWidth;
        uniform float dateLens;
        uniform float dateFade;
        uniform float shadowStrength;
        uniform float2 shadowOffset;
        uniform float2 shadowRadius;
        layout(color) uniform half4 tint;
        uniform float tintOpacity;
        uniform float2 wallpaperSize;
        uniform float2 glyphSize;
        uniform float2 glyphOrigin;
        uniform float3 mapX;
        uniform float3 mapY;
        uniform float3 mapW;
        uniform float outline;

        float alphaAt(float2 p) { return glyph.eval(p).a; }
        float shadowAt(float2 p) { return glyph.eval(p).a; }

        half3 backgroundAt(float2 p) {
            if (blurAmount <= 0.0) return clear.eval(p).rgb;
            if (blurAmount >= 1.0) return blurred.eval(p).rgb;
            return mix(clear.eval(p).rgb, blurred.eval(p).rgb, blurAmount);
        }

        half3 sidesAt(float2 p) {
            if (blurAmount <= 0.0) return clear.eval(p).rgb;
            if (blurAmount >= 1.0) return blurSides.eval(p).rgb;
            return mix(clear.eval(p).rgb, blurSides.eval(p).rgb, blurAmount);
        }

        half4 main(float2 p) {
            float spread = 1.5;
            float a = alphaAt(p);
            float2 edge = clamp(min(p - glyphOrigin, glyphSize - p + glyphOrigin) * 0.5, 0.0, 1.0);
            float coverage = smoothstep(0.05, 0.25, a) * edge.x * edge.y;
            float shadow = 0.0;
            if (outline < 0.5 && shadowStrength > 0.0 && blurAmount > 0.0) {
                float2 c = p + shadowOffset;
                float2 ir = shadowRadius * 0.5;
                float2 id = ir * 0.7071;
                shadow = shadowAt(c) * 0.28;
                shadow += (shadowAt(c + float2(ir.x, 0)) + shadowAt(c - float2(ir.x, 0))
                    + shadowAt(c + float2(0, ir.y)) + shadowAt(c - float2(0, ir.y))
                    + shadowAt(c + id) + shadowAt(c - id)
                    + shadowAt(c + float2(id.x, -id.y)) + shadowAt(c + float2(-id.x, id.y))) * 0.09;
                shadow = clamp(shadow, 0.0, 1.0) * (1.0 - a) * 0.5 * shadowStrength * blurAmount;
            }
            float alpha = coverage + shadow * (1.0 - coverage);
            if (outline < 0.5 && alpha <= 0.0) return half4(0);
            float3 pos = float3(p, 1);
            float w = dot(mapW, pos);
            w = abs(w) < 0.0001 ? 0.0001 : w;
            float2 bg = float2(dot(mapX, pos), dot(mapY, pos)) / w;
            float ar = alphaAt(p + float2(spread, 0));
            float al = alphaAt(p - float2(spread, 0));
            float au = alphaAt(p + float2(0, spread));
            float ad = alphaAt(p - float2(0, spread));
            float2 grad = float2(ar - al, au - ad);
            float magnitude = length(grad);
            float2 normal = magnitude > 0.001 ? grad / magnitude : float2(0, 1);
            float rs = max(1.0, refractionWidth * mix(35.0, 70.0, dateLens));
            float softAlpha = (a + alphaAt(p + float2(rs, 0)) + alphaAt(p - float2(rs, 0))
                + alphaAt(p + float2(0, rs)) + ad) / 5.0;
            float bulge = 1.0 - clamp(softAlpha, 0.0, 1.0);
            float dw = dot(mapW.xy, normal);
            float2 n = float2(dot(mapX.xy, normal) * w - dot(mapX, pos) * dw,
                dot(mapY.xy, normal) * w - dot(mapY, pos) * dw) / (w * w);
            n = length(n) > 0.0001 ? normalize(n) : float2(0, 1);
            float fade = mix(1.0, dateFade, dateLens);
            float2 offset = n * bulge * refraction * blurAmount * fade * 0.7 * wallpaperSize;
            float2 split = n * chromatic * blurAmount * bulge * 2.0 * wallpaperSize.y;
            half3 color = backgroundAt(bg + offset);
            if (dateLens < 0.5 && chromatic * blurAmount > 0.0001) {
                color.r = sidesAt(bg + offset + split).r;
                color.b = sidesAt(bg + offset - split).b;
            }
            color = mix(color, tint.rgb, tintOpacity);
            color = clamp((color - 0.5) * contrast + 0.5, 0.0, 1.0);
            float2 rotated = float2(normal.x * rimTrig.x + normal.y * rimTrig.y,
                normal.x * rimTrig.y - normal.y * rimTrig.x);
            float light = sqrt(max(0.0, -rotated.x * rotated.y));
            float dark = sqrt(max(0.0, rotated.x * rotated.y));
            float rimAlpha = pow(clamp(a, 0.0, 1.0), 1.0 / max(rimWidth, 0.25));
            float rimMask = smoothstep(0.02, 0.08, rimAlpha) * (1.0 - smoothstep(0.3, 0.4, rimAlpha));
            float sharp = rimMask * smoothstep(0.0, 2.5, light) * 1.05;
            float glowSpread = max(spread, softRim.y * 6.0);
            float glowAlpha = (alphaAt(p + float2(glowSpread, 0)) + alphaAt(p - float2(glowSpread, 0))
                + alphaAt(p + float2(0, glowSpread)) + alphaAt(p - float2(0, glowSpread))) * 0.25;
            float glowFall = clamp(a - glowAlpha, 0.0, 1.0);
            float glow = glowFall * glowFall * glowFall * smoothstep(0.3, 1.6, light) * 0.125 * softRim.x;
            half3 surround = color / max(max(color.r, max(color.g, color.b)), 0.05);
            half3 glowColor = mix(half3(1), clamp(surround, 0.0, 1.0), softRim.z);
            float border = rimMask * smoothstep(0.0, 0.7, dark) * borderStrength * blurAmount * 0.7;
            color = mix(color, half3(0), border);
            color += (half3(sharp) + glowColor * glow * (1.0 - sharp)) * rimStrength * blurAmount * fade;
            return half4(clamp(color, 0.0, 1.0) * coverage, alpha);
        }
    """

/** [source] cropped to fill [width] x [height] around its centre, as the wallpaper is shown. */
private fun centerCrop(source: Bitmap, width: Int, height: Int): Bitmap {
    val raw =
        if (source.config == Bitmap.Config.HARDWARE) source.copy(Bitmap.Config.ARGB_8888, false)
        else source
    val scale = maxOf(width.toFloat() / raw.width, height.toFloat() / raw.height)
    val w = raw.width * scale
    val h = raw.height * scale
    return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
        Canvas(it).apply {
            drawColor(Color.BLACK)
            drawBitmap(
                raw,
                null,
                RectF((width - w) / 2f, (height - h) / 2f, (width + w) / 2f, (height + h) / 2f),
                Paint(Paint.FILTER_BITMAP_FLAG),
            )
        }
        if (raw !== source) raw.recycle()
    }
}
