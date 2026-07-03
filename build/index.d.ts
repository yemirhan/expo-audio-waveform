import type { ExtractWaveformOptions } from "./ExpoAudioWaveform.types";
export type { ExtractWaveformOptions, WaveformMetric, } from "./ExpoAudioWaveform.types";
/**
 * Extracts a normalized waveform (peak amplitudes) from an audio file.
 *
 * The audio is decoded natively and offline — no playback occurs and no audio
 * session is claimed, so it never interferes with anything else playing.
 *
 * Supported URIs by platform:
 * - **iOS / Android**: `http(s)://`, `file://`, and bare filesystem paths
 *   (Android additionally supports `content://`). Remote URLs are downloaded to
 *   a temp file (iOS) or streamed by the native extractor (Android).
 * - **Web**: any URI reachable by `fetch` (`http(s)://`, `blob:`, `data:`, and
 *   Metro asset URIs). `file://` / `content://` are not supported on web.
 *
 * Supported containers/codecs follow the platform decoders (MP3, AAC/M4A, WAV,
 * FLAC, and more on both iOS and Android).
 *
 * @param uri  Audio file URI (see per-platform support above).
 * @param options.samples  Number of bars to return (array length). Default 64.
 * @param options.startMs  Optional window start, in ms. Default 0.
 * @param options.endMs    Optional window end, in ms. Default: end of file.
 * @param options.metric   `rms` (default) or `peak`. See {@link WaveformMetric}.
 * @returns A promise resolving to an array of `samples` numbers in `0..1`,
 *          where each value is that segment's amplitude (per `metric`) relative
 *          to the loudest segment. Returns all-zeros only for pure silence.
 * @throws If the URI can't be read, has no audio track, or has an unknown
 *         duration (e.g. an open-ended live stream).
 */
export declare function extractWaveform(uri: string, options?: ExtractWaveformOptions): Promise<number[]>;
declare const _default: {
    extractWaveform: typeof extractWaveform;
};
export default _default;
//# sourceMappingURL=index.d.ts.map