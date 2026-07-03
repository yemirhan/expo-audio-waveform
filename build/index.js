"use strict";
var __importDefault = (this && this.__importDefault) || function (mod) {
    return (mod && mod.__esModule) ? mod : { "default": mod };
};
Object.defineProperty(exports, "__esModule", { value: true });
exports.extractWaveform = extractWaveform;
const ExpoAudioWaveformModule_1 = __importDefault(require("./ExpoAudioWaveformModule"));
const DEFAULT_SAMPLES = 64;
const DEFAULT_METRIC = "rms";
// Upper bound so an accidental huge value (e.g. passing a duration as the bar
// count) can't trigger a multi-gigabyte native allocation / OOM crash.
const MAX_SAMPLES = 100000;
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
async function extractWaveform(uri, options = {}) {
    if (!uri || typeof uri !== "string") {
        throw new Error("extractWaveform: `uri` must be a non-empty string");
    }
    if (options.samples !== undefined && !Number.isFinite(options.samples)) {
        throw new Error("extractWaveform: `samples` must be a finite number");
    }
    if (options.startMs !== undefined && !Number.isFinite(options.startMs)) {
        throw new Error("extractWaveform: `startMs` must be a finite number");
    }
    if (options.endMs !== undefined && !Number.isFinite(options.endMs)) {
        throw new Error("extractWaveform: `endMs` must be a finite number");
    }
    const metric = options.metric ?? DEFAULT_METRIC;
    if (metric !== "rms" && metric !== "peak") {
        throw new Error("extractWaveform: `metric` must be 'rms' or 'peak'");
    }
    const samples = Math.min(MAX_SAMPLES, Math.max(1, Math.floor(options.samples ?? DEFAULT_SAMPLES)));
    const startMs = Math.max(0, options.startMs ?? 0);
    const endMs = Math.max(0, options.endMs ?? 0);
    if (endMs > 0 && endMs <= startMs) {
        throw new Error("extractWaveform: `endMs` must be greater than `startMs`");
    }
    return ExpoAudioWaveformModule_1.default.extractWaveform(uri, samples, startMs, endMs, metric);
}
exports.default = { extractWaveform };
//# sourceMappingURL=index.js.map