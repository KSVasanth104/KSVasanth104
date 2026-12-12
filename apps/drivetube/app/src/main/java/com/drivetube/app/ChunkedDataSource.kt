package com.drivetube.app

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener

/**
 * Streams a YouTube audio file in 1 MB pieces instead of one big request.
 *
 * YouTube slows a single large request down to about playback speed, so the player could never get
 * ahead: any dip in signal made the song stutter or stop. Separate range requests come at full speed,
 * so the buffer fills in seconds and the song keeps playing through weak spots.
 */
class ChunkedDataSource(
    private val upstream: HttpDataSource,
    private val chunk: Long = CHUNK,
) : DataSource {

    companion object {
        const val CHUNK = 1L shl 20 // 1 MB
    }

    private var spec: DataSpec? = null
    private var pos = 0L                // next byte to read (absolute)
    private var end = C.LENGTH_UNSET.toLong() // end of what was asked for (absolute, exclusive), or unknown
    private var asked = 0L              // size of the current piece
    private var readInPiece = 0L

    override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        spec = dataSpec
        pos = dataSpec.position
        end = if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.position + dataSpec.length else C.LENGTH_UNSET.toLong()
        openPiece()
        if (end < 0) {
            // "Content-Range: bytes 0-1048575/3456789" tells the full size.
            val total = upstream.responseHeaders.entries
                .firstOrNull { it.key.equals("Content-Range", ignoreCase = true) }
                ?.value?.firstOrNull()?.substringAfter('/')?.trim()?.toLongOrNull()
            if (total != null && total > 0) end = total
        }
        return if (end >= 0) end - dataSpec.position else C.LENGTH_UNSET.toLong()
    }

    private fun openPiece() {
        val s = spec ?: throw IllegalStateException("Not opened")
        asked = if (end >= 0) minOf(chunk, end - pos) else chunk
        readInPiece = 0
        upstream.open(s.buildUpon().setPosition(pos).setLength(asked).build())
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (end >= 0 && pos >= end) return C.RESULT_END_OF_INPUT
        var n = upstream.read(buffer, offset, length)
        if (n == C.RESULT_END_OF_INPUT) {
            // A short piece means the file really ended.
            if (readInPiece < asked) return C.RESULT_END_OF_INPUT
            upstream.close()
            try {
                openPiece()
            } catch (e: HttpDataSource.InvalidResponseCodeException) {
                if (e.responseCode == 416 && end < 0) return C.RESULT_END_OF_INPUT // asked past the end
                throw e
            }
            n = upstream.read(buffer, offset, length)
            if (n == C.RESULT_END_OF_INPUT) return n
        }
        pos += n
        readInPiece += n
        return n
    }

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        spec = null
        upstream.close()
    }
}
