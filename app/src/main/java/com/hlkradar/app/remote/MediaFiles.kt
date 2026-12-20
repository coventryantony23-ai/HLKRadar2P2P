package com.hlkradar.app.remote

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Photos and videos kept by the app, with a small index. Also copied to the gallery. */
class MediaFiles(private val context: Context) {
    val dir: File = File(context.getExternalFilesDir(null) ?: context.filesDir, "media").apply { mkdirs() }
    private val indexFile = File(dir, "index.json")
    val items = MutableStateFlow(load())

    private fun load(): List<MediaItem> = try {
        val arr = JSONArray(indexFile.readText())
        (0 until arr.length()).map { MediaItem.fromJson(arr.getJSONObject(it)) }.filter { File(dir, it.name).exists() }
    } catch (e: Exception) {
        emptyList()
    }

    @Synchronized
    private fun save(list: List<MediaItem>) {
        items.value = list.sortedByDescending { it.ts }
        try {
            indexFile.writeText(JSONArray(items.value.map { it.toJson() }).toString())
        } catch (_: Exception) {
        }
    }

    fun newFile(kind: String): File {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        return File(dir, if (kind == "video") "VID_$stamp.mp4" else "IMG_$stamp.jpg")
    }

    fun file(name: String) = File(dir, name)

    @Synchronized
    fun add(file: File, kind: String, label: String, onPhoneA: Boolean, ts: Long = System.currentTimeMillis()) {
        val item = MediaItem(file.name, kind, ts, label, file.length(), onThisPhone = true, onPhoneA = onPhoneA)
        save(items.value.filter { it.name != file.name } + item)
        exportToGallery(file, kind)
    }

    @Synchronized
    fun remove(name: String) {
        File(dir, name).delete()
        save(items.value.filter { it.name != name })
    }

    fun prune(days: Int) {
        val cutoff = System.currentTimeMillis() - days * 86_400_000L
        items.value.filter { it.ts < cutoff }.forEach { remove(it.name) }
    }

    private fun exportToGallery(file: File, kind: String) {
        if (Build.VERSION.SDK_INT < 29) return
        try {
            val video = kind == "video"
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
                put(MediaStore.MediaColumns.MIME_TYPE, if (video) "video/mp4" else "image/jpeg")
                put(MediaStore.MediaColumns.RELATIVE_PATH, if (video) "Movies/HLK Radar" else "Pictures/HLK Radar")
            }
            val uri = context.contentResolver.insert(
                if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                values,
            ) ?: return
            context.contentResolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
        } catch (_: Exception) {
        }
    }
}
