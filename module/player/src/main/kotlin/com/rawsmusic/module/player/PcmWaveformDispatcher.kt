package com.rawsmusic.module.player

import android.os.SystemClock

/** Forwards decoder PCM blocks to the visualizer ring buffer without touching playback timing. */
internal class PcmWaveformDispatcher(
    private val frameCallback: () -> ((ByteArray, Int, Int, Int, Int, Int) -> Unit)?,
    private val sampleEncoding: (bitsPerSample: Int) -> Int,
) {
    fun dispatch(
        buffer: ByteArray,
        read: Int,
        channels: Int,
        sampleRate: Int,
        bitsPerSample: Int,
    ) {
        if (bitsPerSample <= 1 || read <= 0) return
        val callback = frameCallback() ?: return
        callback(
            buffer,
            read.coerceAtMost(buffer.size),
            channels,
            sampleRate,
            bitsPerSample,
            sampleEncoding(bitsPerSample),
        )
    }
}
