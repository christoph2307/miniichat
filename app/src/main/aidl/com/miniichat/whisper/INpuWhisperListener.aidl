package com.miniichat.whisper;

oneway interface INpuWhisperListener {
    void onProgress(int percent);
    void onSegment(String text);
}
