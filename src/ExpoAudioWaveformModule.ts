import { requireNativeModule } from "expo-modules-core";

import type { ExpoAudioWaveformModuleType } from "./ExpoAudioWaveform.types";

// Binds to the native module registered as "ExpoAudioWaveform" on iOS/Android.
// The `.web.ts` sibling provides a pure-JS implementation for web bundles.
export default requireNativeModule<ExpoAudioWaveformModuleType>(
  "ExpoAudioWaveform",
);
