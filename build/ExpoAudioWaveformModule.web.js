"use strict";
Object.defineProperty(exports, "__esModule", { value: true });
// Some legacy browsers only expose the callback form of decodeAudioData.
// This resolves against both the promise and callback signatures.
function decodeAudioData(context, data) {
    return new Promise((resolve, reject) => {
        const maybePromise = context.decodeAudioData(data, resolve, reject);
        if (maybePromise && typeof maybePromise.then === "function") {
            maybePromise.then(resolve, reject);
        }
    });
}
// Web implementation using the Web Audio API. `decodeAudioData` decodes the
// whole file offline (faster-than-realtime, no playback), mirroring the native
// behaviour so consumers get the same normalized peak array on every platform —
// including taking the per-frame peak across ALL channels.
async function extractWaveform(uri, samples, startMs, endMs, metric) {
    const useRms = metric !== "peak";
    const AudioContextImpl = typeof window !== "undefined"
        ? (window.AudioContext ??
            window
                .webkitAudioContext)
        : undefined;
    if (!AudioContextImpl) {
        throw new Error("extractWaveform: Web Audio API is not available");
    }
    const response = await fetch(uri);
    if (!response.ok) {
        throw new Error(`extractWaveform: failed to fetch audio (${response.status})`);
    }
    const arrayBuffer = await response.arrayBuffer();
    const context = new AudioContextImpl();
    try {
        const audioBuffer = await decodeAudioData(context, arrayBuffer);
        const sampleRate = audioBuffer.sampleRate;
        const numberOfChannels = Math.max(1, audioBuffer.numberOfChannels);
        const channels = [];
        for (let c = 0; c < numberOfChannels; c++) {
            channels.push(audioBuffer.getChannelData(c));
        }
        const frameCount = channels[0]?.length ?? 0;
        const startFrame = startMs > 0 ? Math.floor((startMs / 1000) * sampleRate) : 0;
        const endFrame = endMs > 0
            ? Math.min(frameCount, Math.floor((endMs / 1000) * sampleRate))
            : frameCount;
        const span = Math.max(1, endFrame - startFrame);
        const buckets = new Array(samples).fill(0);
        const counts = new Array(samples).fill(0);
        for (let i = startFrame; i < endFrame; i++) {
            const rel = (i - startFrame) / span;
            let bucket = Math.floor(rel * samples);
            if (bucket < 0)
                bucket = 0;
            if (bucket >= samples)
                bucket = samples - 1;
            let amp = 0;
            for (let c = 0; c < numberOfChannels; c++) {
                const v = Math.abs(channels[c]?.[i] ?? 0);
                if (v > amp)
                    amp = v;
            }
            if (useRms) {
                buckets[bucket] = (buckets[bucket] ?? 0) + amp * amp;
                counts[bucket] = (counts[bucket] ?? 0) + 1;
            }
            else if (amp > (buckets[bucket] ?? 0)) {
                buckets[bucket] = amp;
            }
        }
        if (useRms) {
            for (let b = 0; b < samples; b++) {
                const count = counts[b] ?? 0;
                if (count > 0)
                    buckets[b] = Math.sqrt((buckets[b] ?? 0) / count);
            }
        }
        let max = 0;
        for (const v of buckets)
            if (v > max)
                max = v;
        return max > 0 ? buckets.map((v) => v / max) : buckets;
    }
    finally {
        // Release the decoding context; not all browsers implement close().
        void context.close?.();
    }
}
const ExpoAudioWaveformModule = { extractWaveform };
exports.default = ExpoAudioWaveformModule;
//# sourceMappingURL=ExpoAudioWaveformModule.web.js.map