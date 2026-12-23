package com.miniichat.whisper;

import com.miniichat.whisper.INpuWhisperListener;

/** Speech recognition on the NPU, in a process of its own. Errors arrive as IllegalStateException. */
interface INpuWhisper {
    int pid();
    /** Loads the model unless it is loaded already, and forgets an earlier abort(). */
    void prepare(String model);
    /** Part of a 16 kHz recording; returns the text and the language. */
    String[] transcribe(String wav, long start, int count, String language, int threads, boolean translate,
        String prompt, int beamSize, String vadModel, INpuWhisperListener listener);
    void abort();
}
