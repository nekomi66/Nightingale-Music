package com.music.nightingale.data.booming

import android.app.PendingIntent
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.kyant.taglib.Metadata
import com.kyant.taglib.Picture
import com.kyant.taglib.TagLib
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class EditableAudioTags(
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val albumArtist: String = "",
    val genre: String = "",
    val year: String = "",
    val trackNumber: String = "",
    val lyrics: String = "",
)

/**
 * Ported from BoomingMusic (GPL-3.0): Native TagLib metadata & cover-art editor for local audio files
 * supporting Android 11+ [MediaStore.createWriteRequest] scoped-storage permissions.
 */
object BoomingTagEditor {

    suspend fun readTags(context: Context, contentUri: Uri): EditableAudioTags? = withContext(Dispatchers.IO) {
        runCatching {
            context.contentResolver.openFileDescriptor(contentUri, "r")?.use { pfd ->
                val meta = TagLib.getMetadata(pfd.detachFd(), readPictures = false) ?: return@use null
                val map = meta.propertyMap
                EditableAudioTags(
                    title = map["TITLE"]?.firstOrNull().orEmpty(),
                    artist = map["ARTIST"]?.firstOrNull().orEmpty(),
                    album = map["ALBUM"]?.firstOrNull().orEmpty(),
                    albumArtist = map["ALBUMARTIST"]?.firstOrNull().orEmpty(),
                    genre = map["GENRE"]?.firstOrNull().orEmpty(),
                    year = map["DATE"]?.firstOrNull() ?: map["YEAR"]?.firstOrNull().orEmpty(),
                    trackNumber = map["TRACKNUMBER"]?.firstOrNull().orEmpty(),
                    lyrics = map["LYRICS"]?.firstOrNull() ?: map["UNSYNCEDLYRICS"]?.firstOrNull().orEmpty(),
                )
            }
        }.getOrNull()
    }

    /** Creates an Android 11+ MediaStore write permission request intent when needed. */
    fun createWriteRequestIntent(context: Context, contentUri: Uri): PendingIntent? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return runCatching {
            MediaStore.createWriteRequest(context.contentResolver, listOf(contentUri))
        }.getOrNull()
    }

    suspend fun writeTags(
        context: Context,
        contentUri: Uri,
        filePath: String?,
        tags: EditableAudioTags,
        newCoverJpeg: ByteArray? = null,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            // Read existing metadata first to preserve technical properties & untouched tags
            val existing = context.contentResolver.openFileDescriptor(contentUri, "r")?.use { pfd ->
                TagLib.getMetadata(pfd.detachFd(), readPictures = newCoverJpeg == null)
            }
            val merged = HashMap<String, Array<String>>().apply {
                existing?.propertyMap?.forEach { (k, v) -> put(k, v) }
                fun setOrRemove(key: String, value: String) {
                    val v = value.trim()
                    if (v.isNotEmpty()) put(key, arrayOf(v)) else remove(key)
                }
                setOrRemove("TITLE", tags.title)
                setOrRemove("ARTIST", tags.artist)
                setOrRemove("ALBUM", tags.album)
                setOrRemove("ALBUMARTIST", tags.albumArtist)
                setOrRemove("GENRE", tags.genre)
                setOrRemove("DATE", tags.year)
                setOrRemove("TRACKNUMBER", tags.trackNumber)
                setOrRemove("LYRICS", tags.lyrics)
            }

            val savedProps = context.contentResolver.openFileDescriptor(contentUri, "rw")?.use { pfd ->
                TagLib.savePropertyMap(pfd.detachFd(), merged)
            } ?: false
            if (!savedProps) error("无法写入音频标签（请先授予文件修改权限）")

            if (newCoverJpeg != null) {
                val picture = Picture(
                    data = newCoverJpeg,
                    description = "Front Cover",
                    pictureType = "Front Cover",
                    mimeType = "image/jpeg",
                )
                context.contentResolver.openFileDescriptor(contentUri, "rw")?.use { pfd ->
                    TagLib.savePictures(pfd.detachFd(), arrayOf(picture))
                }
            }

            if (!filePath.isNullOrBlank()) {
                MediaScannerConnection.scanFile(context, arrayOf(filePath), null, null)
            }
        }
    }
}
