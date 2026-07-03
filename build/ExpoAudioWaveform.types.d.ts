/**
 * How each bar's amplitude is computed from its slice of samples.
 * - `rms` — root-mean-square (perceived loudness). Tracks dynamics, so loud
 *   tracks still show variation. Best for waveform visualizations. Default.
 * - `peak` — maximum absolute sample. Punchier, but saturates toward 1.0 on
 *   loud/compressed material (most mastered music), flattening the shape.
 */
export type WaveformMetric = "rms" | "peak";
export interface ExtractWaveformOptions {
    /**
     * Number of amplitude bars to produce. The returned array has exactly this
     * length. Defaults to 64.
     */
    samples?: number;
    /**
     * Optional start of the analysis window, in milliseconds. Defaults to the
     * beginning of the file (0).
     */
    startMs?: number;
    /**
     * Optional end of the analysis window, in milliseconds. Defaults to the end
     * of the file. When omitted (or <= 0) the whole file (from `startMs`) is used.
     */
    endMs?: number;
    /**
     * Metric used to reduce each time-slice to a single bar. Defaults to `rms`.
     */
    metric?: WaveformMetric;
}
/**
 * Native module contract. Consumers should use `extractWaveform` from the
 * package root rather than calling this directly.
 */
export interface ExpoAudioWaveformModuleType {
    extractWaveform(uri: string, samples: number, startMs: number, endMs: number, metric: WaveformMetric): Promise<number[]>;
}
//# sourceMappingURL=ExpoAudioWaveform.types.d.ts.map