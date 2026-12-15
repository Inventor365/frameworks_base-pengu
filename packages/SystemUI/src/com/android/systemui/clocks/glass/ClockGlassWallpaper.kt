/*
 * Copyright (C) 2026 The PenguinOS Project
 * SPDX-FileCopyrightText: Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.clocks.glass

import android.app.WallpaperManager
import android.content.ContentResolver
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.util.Log
import android.util.LruCache
import java.util.concurrent.Executors

object ClockGlassWallpaper {
    // [art] tells the artwork glass from the wallpaper's (0), so either stays cached while the
    // other shows and switching back needs no rebuild.
    private data class Key(val user: Int, val width: Int, val height: Int, val display: Int,
        val which: Int, val art: Int)

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private data class Cached(val generation: Int, val material: ClockGlass)
    private val cache = LruCache<Key, Cached>(4)
    // What each wallpaper last drew with, shown while the glass for a new source is prepared.
    private val shown = mutableMapOf<Int, ClockGlass>()
    private val loading = mutableSetOf<Key>()
    private val attempted = mutableSetOf<Key>()
    private val listeners = mutableSetOf<Runnable>()
    private var generation = 0
    private var manager: WallpaperManager? = null
    // Media artwork drawn over the lock wallpaper: the lock screen glass is made from it instead.
    private var artwork: Bitmap? = null
    private var artId = 0
    private var artCount = 0
    /** The wallpaper & style gallery draws its live wallpapers here as a still picture. */
    private val galleryUri = Uri.parse("content://com.android.wallpaper.clockglass/wallpaper")
    private var galleryResolver: ContentResolver? = null
    private val galleryChanged = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) {
            reset()
            listeners.toList().forEach { it.run() }
        }
    }
    private val changed =
        WallpaperManager.OnColorsChangedListener { _, _ ->
            reset()
            listeners.toList().forEach { it.run() }
        }

    private fun reset() {
        generation++
        attempted.clear()
    }

    fun listen(context: Context, listener: Runnable) {
        val app = context.applicationContext ?: context
        if (manager == null) {
            manager = app.getSystemService(WallpaperManager::class.java)
            runCatching { manager?.addOnColorsChangedListener(changed, main, UserHandle.USER_ALL) }
                .onFailure { Log.w("ClockGlass", "Cannot watch wallpaper changes", it) }
        }
        if (galleryResolver == null) {
            runCatching {
                app.contentResolver.registerContentObserver(galleryUri, true, galleryChanged, UserHandle.USER_ALL)
                galleryResolver = app.contentResolver
            }.onFailure { Log.w("ClockGlass", "Cannot watch gallery wallpaper", it) }
        }
        listeners.add(listener)
    }

    fun unlisten(listener: Runnable) {
        listeners.remove(listener)
    }

    /** Fills the lock screen glass with [bitmap] while media artwork covers the wallpaper. */
    fun setArtwork(bitmap: Bitmap?) {
        if (bitmap === artwork) return
        artwork = bitmap
        artId = if (bitmap == null) 0 else ++artCount
        listeners.toList().forEach { it.run() }
    }

    fun get(context: Context, user: Int, requestedBlurRadii: IntArray,
        which: Int = WallpaperManager.FLAG_LOCK): ClockGlass? {
        val metrics = context.resources.displayMetrics
        val art = artwork.takeIf { which != WallpaperManager.FLAG_SYSTEM }
        val key =
            Key(user, metrics.widthPixels.coerceAtLeast(1), metrics.heightPixels.coerceAtLeast(1),
                runCatching { context.display?.displayId ?: 0 }.getOrDefault(0), which,
                if (art == null) 0 else artId)
        val cached = cache.get(key)
        if (cached?.generation == generation) return cached.material.also { shown[which] = it }
        if (key in loading || !attempted.add(key)) return cached?.material ?: shown[which]
        loading.add(key)
        val version = generation
        val blurRadii = (requestedBlurRadii +
            (cached?.material?.requestedBlurRadii() ?: intArrayOf())).distinct().toIntArray()
        val app = context.applicationContext ?: context
        worker.execute {
            val result =
                runCatching {
                        val userContext = app.createContextAsUser(UserHandle.of(user), 0)
                        val picture =
                            art?.let { glassCropToFill(it, key.width, key.height) }
                                ?: runCatching {
                                        decode(userContext, key.width, key.height, key.display,
                                            key.which)
                                    }
                                    .onFailure { Log.w("ClockGlass", "Cannot read wallpaper", it) }
                                    .getOrNull()
                                ?: glassFallbackPicture(userContext, key.width, key.height,
                                    lock = key.which != WallpaperManager.FLAG_SYSTEM)
                        ClockGlass.prepare(picture, blurRadii, referenceWidth = key.width,
                            referenceHeight = key.height)
                    }
                    .onFailure { Log.w("ClockGlass", "Cannot prepare wallpaper fill", it) }
            main.post {
                loading.remove(key)
                if (result.isSuccess) {
                    val material = result.getOrNull()
                    if (material != null) {
                        cache.put(key, Cached(version, material))
                        attempted.remove(key)
                    } else if (version == generation) cache.remove(key)
                }
                listeners.toList().forEach { it.run() }
            }
        }
        return cached?.material ?: shown[which]
    }

    private fun decode(context: Context, width: Int, height: Int, display: Int,
        requestedWhich: Int): Bitmap? {
        val wm = context.getSystemService(WallpaperManager::class.java) ?: return null
        val which =
            if (requestedWhich == WallpaperManager.FLAG_SYSTEM) {
                WallpaperManager.FLAG_SYSTEM
            } else if (wm.getWallpaperId(WallpaperManager.FLAG_LOCK) >= 0) {
                WallpaperManager.FLAG_LOCK
            } else WallpaperManager.FLAG_SYSTEM
        val live = wm.getWallpaperInfo(which)
        if (live != null) {
            if (live.packageName != "com.android.wallpaper" ||
                (!live.serviceName.endsWith(".GalleryWallpaperService") &&
                    !live.serviceName.endsWith(".GalleryEffectService"))) return null
            val uri = galleryUri.buildUpon().appendQueryParameter("width", width.toString())
                .appendQueryParameter("height", height.toString())
                .appendQueryParameter("display", display.toString())
                .appendQueryParameter("lock", if (which == WallpaperManager.FLAG_LOCK) "1" else "0").build()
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
            val scale = maxOf(width.toFloat() / raw.width, height.toFloat() / raw.height)
            val w = raw.width * scale
            val h = raw.height * scale
            return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                val canvas = Canvas(it)
                canvas.drawColor(Color.BLACK)
                canvas.drawBitmap(
                    raw,
                    null,
                    RectF((width - w) / 2f, (height - h) / 2f, (width + w) / 2f, (height + h) / 2f),
                    Paint(Paint.FILTER_BITMAP_FLAG),
                )
            }
        } finally {
            raw.recycle()
        }
    }
}
