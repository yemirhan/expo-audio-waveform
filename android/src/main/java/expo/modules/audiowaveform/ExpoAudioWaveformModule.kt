package expo.modules.audiowaveform

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import expo.modules.kotlin.exception.CodedException
import expo.modules.kotlin.functions.Coroutine
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.min

private const val DEQUEUE_TIMEOUT_US = 10_000L

// Wall-clock ceiling: guarantees the decode loop terminates on a stalled or
// malformed stream instead of spinning. A real file finishes long before this.
private const val DECODE_DEADLINE_NS = 60_000_000_000L // 60s

// Secondary backstop against a pathological infinite loop.
private const val MAX_ITERATIONS = 5_000_000

// Guards against an accidental huge value (e.g. passing a duration as the bar
// count) allocating gigabytes.
private const val MAX_SAMPLES = 100_000

class WaveformException(message: String) : CodedException(message)

class ExpoAudioWaveformModule : Module() {
  override fun definition() = ModuleDefinition {
    Name("ExpoAudioWaveform")

    // Runs on the module coroutine scope; the blocking decode is pushed to the
    // IO dispatcher so it never occupies the single shared AsyncFunction queue
    // thread (which every Expo module uses).
    AsyncFunction("extractWaveform") Coroutine {
        uri: String, samples: Int, startMs: Double, endMs: Double, metric: String ->
      withContext(Dispatchers.IO) {
        extract(uri, samples, startMs, endMs, metric)
      }
    }
  }

  private fun extract(
    uri: String,
    samples: Int,
    startMs: Double,
    endMs: Double,
    metric: String,
  ): List<Double> {
    if (samples <= 0) throw WaveformException("samples must be greater than 0")
    if (samples > MAX_SAMPLES) throw WaveformException("samples must be <= $MAX_SAMPLES")
    val useRms = metric != "peak"

    val extractor = MediaExtractor()
    var codec: MediaCodec? = null
    try {
      setDataSource(extractor, uri)

      val trackIndex = selectAudioTrack(extractor)
      if (trackIndex < 0) throw WaveformException("No audio track found in: $uri")
      extractor.selectTrack(trackIndex)

      val inputFormat = extractor.getTrackFormat(trackIndex)
      val mime =
        inputFormat.getString(MediaFormat.KEY_MIME)
          ?: throw WaveformException("Unknown audio MIME type")

      var sampleRate =
        if (inputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE))
          inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        else 44100
      var channelCount =
        if (inputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT))
          inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        else 1
      if (channelCount < 1) channelCount = 1
      if (sampleRate <= 0) sampleRate = 44100

      val durationUs =
        if (inputFormat.containsKey(MediaFormat.KEY_DURATION))
          inputFormat.getLong(MediaFormat.KEY_DURATION)
        else 0L
      val totalDurationSec = durationUs / 1_000_000.0

      if (totalDurationSec <= 0 && endMs <= 0) {
        throw WaveformException("The audio source has an unknown or zero duration.")
      }

      val startSec = if (startMs > 0) startMs / 1000.0 else 0.0
      val endSec = if (endMs > 0) endMs / 1000.0 else totalDurationSec
      if (endSec <= startSec) {
        throw WaveformException("endMs must be greater than startMs")
      }
      val rangeSec = endSec - startSec

      if (startMs > 0) {
        extractor.seekTo((startMs * 1000).toLong(), MediaExtractor.SEEK_TO_CLOSEST_SYNC)
      }

      codec = MediaCodec.createDecoderByType(mime)
      codec.configure(inputFormat, null, null, 0)
      codec.start()

      val buckets = DoubleArray(samples)
      val counts = IntArray(samples)
      val info = MediaCodec.BufferInfo()
      var sawInputEOS = false
      var sawOutputEOS = false
      var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
      var iterations = 0
      val deadline = System.nanoTime() + DECODE_DEADLINE_NS

      while (!sawOutputEOS && iterations++ < MAX_ITERATIONS) {
        if (System.nanoTime() > deadline) {
          throw WaveformException("Timed out decoding audio")
        }

        if (!sawInputEOS) {
          val inIndex = codec.dequeueInputBuffer(DEQUEUE_TIMEOUT_US)
          if (inIndex >= 0) {
            val sampleTime = extractor.sampleTime
            if (sampleTime < 0 || (endMs > 0 && sampleTime > endMs * 1000)) {
              codec.queueInputBuffer(
                inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
              sawInputEOS = true
            } else {
              val inputBuffer = codec.getInputBuffer(inIndex)
              val sampleSize =
                if (inputBuffer != null) extractor.readSampleData(inputBuffer, 0)
                else -1
              if (sampleSize < 0) {
                codec.queueInputBuffer(
                  inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                sawInputEOS = true
              } else {
                codec.queueInputBuffer(inIndex, 0, sampleSize, sampleTime, 0)
                extractor.advance()
              }
            }
          }
        }

        val outIndex = codec.dequeueOutputBuffer(info, DEQUEUE_TIMEOUT_US)
        when {
          outIndex >= 0 -> {
            if (info.size > 0) {
              val outputBuffer = codec.getOutputBuffer(outIndex)
              if (outputBuffer != null) {
                outputBuffer.position(info.offset)
                outputBuffer.limit(info.offset + info.size)
                processPcm(
                  outputBuffer,
                  pcmEncoding,
                  channelCount,
                  sampleRate,
                  info.presentationTimeUs / 1_000_000.0,
                  startSec,
                  rangeSec,
                  samples,
                  useRms,
                  buckets,
                  counts,
                )
              }
            }
            codec.releaseOutputBuffer(outIndex, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
              sawOutputEOS = true
            }
          }
          outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
            val outFormat = codec.outputFormat
            if (outFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
              sampleRate = outFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
              if (sampleRate <= 0) sampleRate = 44100
            }
            if (outFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
              channelCount =
                outFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            }
            if (outFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
              pcmEncoding = outFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
            }
          }
          else -> {
            // INFO_TRY_AGAIN_LATER / INFO_OUTPUT_BUFFERS_CHANGED — keep looping.
          }
        }
      }

      if (useRms) {
        for (i in 0 until samples) {
          if (counts[i] > 0) buckets[i] = Math.sqrt(buckets[i] / counts[i])
        }
      }

      var maxValue = 0.0
      for (value in buckets) if (value > maxValue) maxValue = value
      return if (maxValue > 0) buckets.map { it / maxValue } else buckets.toList()
    } catch (error: WaveformException) {
      throw error
    } catch (error: Throwable) {
      // Widen to Throwable so an allocation failure (OutOfMemoryError) rejects the
      // promise instead of crashing the process.
      throw WaveformException(error.message ?: "Failed to extract waveform")
    } finally {
      try {
        codec?.stop()
      } catch (_: Throwable) {}
      try {
        codec?.release()
      } catch (_: Throwable) {}
      try {
        extractor.release()
      } catch (_: Throwable) {}
    }
  }

  private fun processPcm(
    buffer: ByteBuffer,
    pcmEncoding: Int,
    channelCount: Int,
    sampleRate: Int,
    baseTimeSec: Double,
    startSec: Double,
    rangeSec: Double,
    samples: Int,
    useRms: Boolean,
    buckets: DoubleArray,
    counts: IntArray,
  ) {
    buffer.order(ByteOrder.LITTLE_ENDIAN)
    val effectiveRange = if (rangeSec > 0) rangeSec else 1.0

    if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
      val floats = buffer.asFloatBuffer()
      val count = floats.remaining()
      var i = 0
      var localFrame = 0
      while (i + channelCount <= count) {
        var peak = 0.0
        var c = 0
        while (c < channelCount) {
          val value = abs(floats.get(i + c).toDouble())
          if (value > peak) peak = value
          c++
        }
        bucketize(
          baseTimeSec, localFrame, sampleRate, startSec, effectiveRange, samples,
          min(peak, 1.0), useRms, buckets, counts)
        i += channelCount
        localFrame++
      }
    } else {
      // Default / ENCODING_PCM_16BIT
      val shorts = buffer.asShortBuffer()
      val count = shorts.remaining()
      var i = 0
      var localFrame = 0
      while (i + channelCount <= count) {
        var peak = 0
        var c = 0
        while (c < channelCount) {
          val value = abs(shorts.get(i + c).toInt())
          if (value > peak) peak = value
          c++
        }
        bucketize(
          baseTimeSec, localFrame, sampleRate, startSec, effectiveRange, samples,
          peak / 32768.0, useRms, buckets, counts)
        i += channelCount
        localFrame++
      }
    }
  }

  private fun bucketize(
    baseTimeSec: Double,
    localFrame: Int,
    sampleRate: Int,
    startSec: Double,
    rangeSec: Double,
    samples: Int,
    amplitude: Double,
    useRms: Boolean,
    buckets: DoubleArray,
    counts: IntArray,
  ) {
    val time = baseTimeSec + localFrame.toDouble() / sampleRate
    var rel = (time - startSec) / rangeSec
    if (rel < 0) rel = 0.0
    if (rel > 0.999999) rel = 0.999999
    val bucket = min(samples - 1, (rel * samples).toInt().coerceAtLeast(0))
    if (useRms) {
      buckets[bucket] += amplitude * amplitude
      counts[bucket] += 1
    } else if (amplitude > buckets[bucket]) {
      buckets[bucket] = amplitude
    }
  }

  private fun selectAudioTrack(extractor: MediaExtractor): Int {
    for (i in 0 until extractor.trackCount) {
      val format = extractor.getTrackFormat(i)
      val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
      if (mime.startsWith("audio/")) return i
    }
    return -1
  }

  private fun setDataSource(extractor: MediaExtractor, uri: String) {
    when {
      uri.startsWith("http://") || uri.startsWith("https://") ->
        extractor.setDataSource(uri, HashMap<String, String>())
      uri.startsWith("content://") -> {
        val context =
          appContext.reactContext
            ?: throw WaveformException("Android context is unavailable")
        extractor.setDataSource(context, Uri.parse(uri), null)
      }
      uri.startsWith("file://") -> extractor.setDataSource(Uri.parse(uri).path ?: uri)
      else -> extractor.setDataSource(uri)
    }
  }
}
