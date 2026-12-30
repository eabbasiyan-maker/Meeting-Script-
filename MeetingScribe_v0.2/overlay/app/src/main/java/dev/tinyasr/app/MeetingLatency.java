package dev.tinyasr.app;

import java.util.ArrayList;
import java.util.Collections;

/**
 * Diagnostic only: estimated live end-of-utterance processing delay, using
 * native word timestamps and a monotonic PCM callback clock.
 * No text, audio, identifiers or wall-clock times are retained or exported.
 * This is not proof of display latency or annotated ground-truth speech end.
 */
final class MeetingLatency {
    private static final int MAX_SAMPLES = 4096;
    private final ArrayList<Long> samples = new ArrayList<>();
    private long pcmEndMs = -1, callbackMs = -1, lastWordEndMs = -1;
    private boolean gap, overflow;

    synchronized void capture(long recordedMs, long monotonicMs) {
        if (recordedMs < pcmEndMs || monotonicMs < callbackMs) { markGap(); return; }
        pcmEndMs = recordedMs;
        callbackMs = monotonicMs;
    }

    synchronized void commit(long lastEndMs) {
        // Missing/fallback, future, non-monotone last-word positions are not samples.
        if (gap || lastEndMs <= 0 || lastEndMs > pcmEndMs ||
                (lastWordEndMs >= 0 && lastEndMs < lastWordEndMs)) {
            lastWordEndMs = -1;
            return;
        }
        lastWordEndMs = lastEndMs;
    }
    synchronized void endUtterance(long eventMonotonicMs) {
        final long end = lastWordEndMs;
        lastWordEndMs = -1; // EOU duplicates or silence-only EOU cannot add samples.
        if (gap || end <= 0 || callbackMs < 0 || end > pcmEndMs ||
                eventMonotonicMs < callbackMs) return;
        long estimate = eventMonotonicMs - callbackMs + pcmEndMs - end;
        if (estimate < 0) return;
        if (samples.size() >= MAX_SAMPLES) { overflow = true; return; }
        samples.add(estimate);
    }

    synchronized void markGap() { gap = true; lastWordEndMs = -1; }
    synchronized int count() { return samples.size(); }
    synchronized long p95Ms() {
        if (samples.isEmpty()) return -1;
        ArrayList<Long> sorted = new ArrayList<>(samples);
        Collections.sort(sorted);
        return sorted.get((int)Math.ceil(sorted.size() * 0.95) - 1);
    }
    synchronized boolean validForGate() { return !gap && !overflow && samples.size() >= 20; }
    synchronized String toJson() {
        return "{\"metric\":\"estimated_live_asr_eou_delay_ms\","
                + "\"count\":" + count() + ",\"p95Ms\":" + (count()==0 ? "null" : p95Ms())
                + ",\"gap\":" + gap + ",\"overflow\":" + overflow
                + ",\"validForGate\":" + validForGate()
                + ",\"deviceGroundTruthRequired\":true}";
    }
}
