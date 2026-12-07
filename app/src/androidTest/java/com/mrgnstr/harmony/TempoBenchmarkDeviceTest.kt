package com.mrgnstr.harmony

import android.content.ContentUris
import android.provider.MediaStore
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mrgnstr.harmony.core.tempo.AudioFileTempo
import com.mrgnstr.harmony.core.tempo.BeatThis
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Test
import org.junit.runner.RunWith

/**
 * How long the tempo analysis takes on this device (read-only: decodes a few of the device's songs, saves nothing). Logs under
 * "TempoBench". Run alone: `-e class com.mrgnstr.harmony.TempoBenchmarkDeviceTest`.
 */
@RunWith(AndroidJUnit4::class)
class TempoBenchmarkDeviceTest {
    @Test
    fun analyseSomeSongs() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val beatThis = BeatThis(context, CoroutineScope(Dispatchers.Default))
        val uris = context.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.MIME_TYPE, MediaStore.Audio.Media.DURATION),
            "${MediaStore.Audio.Media.DURATION} > 120000", null, null,
        )!!.use { c ->
            val byType = LinkedHashMap<String, MutableList<android.net.Uri>>()
            while (c.moveToNext()) byType.getOrPut(c.getString(1) ?: "?") { ArrayList() } +=
                ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, c.getLong(0))
            byType.mapValues { it.value.take(1) }
        }
        for ((type, list) in uris) {
            for (u in list) {
                val t0 = System.nanoTime()
                val one = withContext(Dispatchers.Default) { AudioFileTempo.analyse(context, u, beatThis, segments = 1) }
                val t1 = System.nanoTime()
                val six = withContext(Dispatchers.Default) { AudioFileTempo.analyse(context, u, beatThis, segments = 6) }
                val t2 = System.nanoTime()
                // Same beats either way: segments are joined sample-exactly.
                val a = one.beatsMs; val b = six.beatsMs
                val matched = a.count { x -> b.any { kotlin.math.abs(it - x) <= 5 } }
                Log.i("TempoBench", "$type: 1 segment ${(t1 - t0) / 1_000_000} ms ($one), 6 segments ${(t2 - t1) / 1_000_000} ms ($six); beats within 5 ms: $matched of ${a.size}")
                val diffs = a.map { x -> b.minBy { kotlin.math.abs(it - x) } - x }
                Log.i("TempoBench", "offsets (6 segments - 1) by sixths: " + diffs.chunked((diffs.size + 5) / 6).joinToString { c -> "%d..%d".format(c.min(), c.max()) })
                org.junit.Assert.assertEquals(one.bpm, six.bpm, 0.2f)
                org.junit.Assert.assertTrue("$type: $matched of ${a.size}", matched >= a.size * 0.9)
            }
        }
    }
}
