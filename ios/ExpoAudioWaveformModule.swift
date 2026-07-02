import AVFoundation
import ExpoModulesCore
import Foundation

public class ExpoAudioWaveformModule: Module {
  public func definition() -> ModuleDefinition {
    Name("ExpoAudioWaveform")

    AsyncFunction("extractWaveform") {
      (uri: String, samples: Int, startMs: Double, endMs: Double, metric: String, promise: Promise) in
      // Decode off the JS thread and off the module queue so a long file (or a
      // remote download) never blocks anything else.
      DispatchQueue.global(qos: .userInitiated).async {
        do {
          let bars = try ExpoAudioWaveformModule.extract(
            uri: uri, samples: samples, startMs: startMs, endMs: endMs, metric: metric)
          promise.resolve(bars)
        } catch let error as WaveformError {
          promise.reject("ERR_AUDIO_WAVEFORM", error.message)
        } catch {
          promise.reject("ERR_AUDIO_WAVEFORM", error.localizedDescription)
        }
      }
    }
  }

  // Upper bound guards against an accidental huge value (e.g. passing a duration
  // as the bar count) allocating gigabytes.
  private static let maxSamples = 100_000
  private static let loadTimeoutSeconds = 30.0
  private static let downloadTimeoutSeconds = 60.0

  private enum WaveformError: Error {
    case invalidArgument(String)
    case invalidURI
    case noAudioTrack
    case unreadable
    case invalidDuration
    case timeout

    var message: String {
      switch self {
      case .invalidArgument(let detail): return detail
      case .invalidURI: return "The provided URI could not be parsed."
      case .noAudioTrack: return "No audio track was found in the source."
      case .unreadable: return "The audio source could not be read."
      case .invalidDuration:
        return "The audio source has an unknown or zero duration."
      case .timeout: return "Timed out while loading the audio source."
      }
    }
  }

  /// Resolves the input URI to a **local** file URL. AVAssetReader only supports
  /// file-based assets, so remote http(s) sources are downloaded to a temp file
  /// first. Returns the URL plus a cleanup closure to remove any temp file.
  private static func localFileURL(for uri: String) throws -> (
    url: URL, cleanup: () -> Void
  ) {
    if uri.hasPrefix("http://") || uri.hasPrefix("https://") {
      guard let remote = URL(string: uri) else { throw WaveformError.invalidURI }
      let ext = remote.pathExtension.isEmpty ? "tmp" : remote.pathExtension
      let destination = URL(fileURLWithPath: NSTemporaryDirectory())
        .appendingPathComponent("expo-audio-waveform-\(UUID().uuidString).\(ext)")

      let semaphore = DispatchSemaphore(value: 0)
      var downloadError: Error?
      let task = URLSession.shared.downloadTask(with: remote) {
        tempURL, _, error in
        defer { semaphore.signal() }
        if let error = error {
          downloadError = error
          return
        }
        guard let tempURL = tempURL else {
          downloadError = WaveformError.unreadable
          return
        }
        do {
          try FileManager.default.moveItem(at: tempURL, to: destination)
        } catch {
          downloadError = error
        }
      }
      task.resume()
      if semaphore.wait(timeout: .now() + downloadTimeoutSeconds) == .timedOut {
        task.cancel()
        throw WaveformError.timeout
      }
      if let downloadError = downloadError { throw downloadError }
      return (destination, { try? FileManager.default.removeItem(at: destination) })
    }

    let url: URL
    if uri.hasPrefix("file://") || uri.hasPrefix("content://") {
      guard let parsed = URL(string: uri) else { throw WaveformError.invalidURI }
      url = parsed
    } else {
      url = URL(fileURLWithPath: uri)
    }
    return (url, {})
  }

  private static func extract(
    uri: String, samples: Int, startMs: Double, endMs: Double, metric: String
  ) throws -> [Double] {
    guard samples > 0 else {
      throw WaveformError.invalidArgument("samples must be greater than 0")
    }
    let useRms = metric != "peak"
    guard samples <= maxSamples else {
      throw WaveformError.invalidArgument("samples must be <= \(maxSamples)")
    }

    let (fileURL, cleanup) = try localFileURL(for: uri)
    defer { cleanup() }

    let asset = AVURLAsset(
      url: fileURL, options: [AVURLAssetPreferPreciseDurationAndTimingKey: true])

    // Load tracks + duration synchronously, with a timeout so a bad source can't
    // wedge the worker thread forever.
    let semaphore = DispatchSemaphore(value: 0)
    var loadError: Error?
    asset.loadValuesAsynchronously(forKeys: ["tracks", "duration"]) {
      var err: NSError?
      if asset.statusOfValue(forKey: "tracks", error: &err) == .failed {
        loadError = err
      } else if asset.statusOfValue(forKey: "duration", error: &err) == .failed {
        loadError = err
      }
      semaphore.signal()
    }
    if semaphore.wait(timeout: .now() + loadTimeoutSeconds) == .timedOut {
      asset.cancelLoading()
      throw WaveformError.timeout
    }
    if let loadError = loadError { throw loadError }

    guard let track = asset.tracks(withMediaType: .audio).first else {
      throw WaveformError.noAudioTrack
    }

    let totalDurationSec = CMTimeGetSeconds(asset.duration)
    guard totalDurationSec.isFinite, totalDurationSec > 0 else {
      throw WaveformError.invalidDuration
    }

    let startSec = startMs > 0 ? max(0, startMs / 1000.0) : 0
    let endSec = endMs > 0 ? min(endMs / 1000.0, totalDurationSec) : totalDurationSec
    guard startSec < totalDurationSec else {
      throw WaveformError.invalidArgument("startMs is beyond the audio duration")
    }
    guard endSec > startSec else {
      throw WaveformError.invalidArgument("endMs must be greater than startMs")
    }
    let rangeSec = endSec - startSec

    let reader = try AVAssetReader(asset: asset)
    if startMs > 0 || endMs > 0 {
      let startTime = CMTime(seconds: startSec, preferredTimescale: 1000)
      let durationTime = CMTime(seconds: rangeSec, preferredTimescale: 1000)
      reader.timeRange = CMTimeRange(start: startTime, duration: durationTime)
    }

    let outputSettings: [String: Any] = [
      AVFormatIDKey: kAudioFormatLinearPCM,
      AVLinearPCMBitDepthKey: 16,
      AVLinearPCMIsFloatKey: false,
      AVLinearPCMIsBigEndianKey: false,
      AVLinearPCMIsNonInterleaved: false,
    ]
    let output = AVAssetReaderTrackOutput(
      track: track, outputSettings: outputSettings)
    output.alwaysCopiesSampleData = false
    guard reader.canAdd(output) else { throw WaveformError.unreadable }
    reader.add(output)
    guard reader.startReading() else {
      throw reader.error ?? WaveformError.unreadable
    }

    var channelCount = 1
    var sampleRate = 44100.0
    if let description = track.formatDescriptions.first {
      // Force-cast is safe: an audio track's format description is a
      // CMAudioFormatDescription.
      let audioDescription = description as! CMAudioFormatDescription
      if let asbd = CMAudioFormatDescriptionGetStreamBasicDescription(
        audioDescription)?.pointee
      {
        if asbd.mChannelsPerFrame > 0 { channelCount = Int(asbd.mChannelsPerFrame) }
        if asbd.mSampleRate > 0 { sampleRate = asbd.mSampleRate }
      }
    }
    if channelCount < 1 { channelCount = 1 }
    if sampleRate <= 0 { sampleRate = 44100.0 }

    var buckets = [Double](repeating: 0, count: samples)
    var counts = [Int](repeating: 0, count: samples)
    var globalFrame = 0

    while reader.status == .reading {
      guard let sampleBuffer = output.copyNextSampleBuffer() else { break }
      defer { CMSampleBufferInvalidate(sampleBuffer) }
      guard let blockBuffer = CMSampleBufferGetDataBuffer(sampleBuffer) else {
        continue
      }

      let pts = CMSampleBufferGetPresentationTimeStamp(sampleBuffer)
      let ptsValid = pts.isNumeric
      let ptsSec = ptsValid ? CMTimeGetSeconds(pts) : 0

      let totalLength = CMBlockBufferGetDataLength(blockBuffer)
      if totalLength < MemoryLayout<Int16>.size { continue }
      let sampleCount = totalLength / MemoryLayout<Int16>.size
      if sampleCount < channelCount { continue }

      // Copy into a contiguous, correctly-aligned buffer. CMBlockBufferCopyDataBytes
      // handles non-contiguous block buffers safely (a raw data pointer would only
      // be valid for the first segment).
      var pcm = [Int16](repeating: 0, count: sampleCount)
      let copyStatus = pcm.withUnsafeMutableBytes {
        (rawBuffer: UnsafeMutableRawBufferPointer) -> OSStatus in
        guard let baseAddress = rawBuffer.baseAddress else { return -1 }
        return CMBlockBufferCopyDataBytes(
          blockBuffer, atOffset: 0, dataLength: totalLength,
          destination: baseAddress)
      }
      guard copyStatus == kCMBlockBufferNoErr else { continue }

      var i = 0
      var localFrame = 0
      while i + channelCount <= sampleCount {
        var peak: Int32 = 0
        var c = 0
        while c < channelCount {
          let value = abs(Int32(pcm[i + c]))
          if value > peak { peak = value }
          c += 1
        }

        let timeSec =
          ptsValid
          ? ptsSec + Double(localFrame) / sampleRate
          : startSec + Double(globalFrame) / sampleRate
        var rel = (timeSec - startSec) / rangeSec
        if rel < 0 { rel = 0 }
        if rel > 0.999999 { rel = 0.999999 }
        let bucket = min(samples - 1, max(0, Int(rel * Double(samples))))

        let amplitude = Double(peak) / 32768.0
        if useRms {
          buckets[bucket] += amplitude * amplitude
          counts[bucket] += 1
        } else if amplitude > buckets[bucket] {
          buckets[bucket] = amplitude
        }

        i += channelCount
        localFrame += 1
        globalFrame += 1
      }
    }

    if reader.status == .failed {
      throw reader.error ?? WaveformError.unreadable
    }

    if useRms {
      for index in 0..<samples where counts[index] > 0 {
        buckets[index] = (buckets[index] / Double(counts[index])).squareRoot()
      }
    }

    let maxValue = buckets.max() ?? 0
    if maxValue > 0 {
      for index in 0..<samples { buckets[index] /= maxValue }
    }
    return buckets
  }
}
