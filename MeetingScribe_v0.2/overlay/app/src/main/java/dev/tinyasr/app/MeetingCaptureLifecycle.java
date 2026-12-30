package dev.tinyasr.app;

/** Main-thread transition policy; synchronized for observable snapshots and tests. */
final class MeetingCaptureLifecycle {
    enum Phase { STARTING, RECORDING, STOPPING, DONE }
    enum Stop { WAIT_START, STOP_MIC, NONE }
    private Phase phase = Phase.STARTING;
    synchronized Phase phase() { return phase; }
    synchronized boolean beginRecording() {
        if (phase != Phase.STARTING) return false;
        phase = Phase.RECORDING;
        return true;
    }
    synchronized Stop requestStop() {
        if (phase == Phase.STARTING) { phase = Phase.STOPPING; return Stop.WAIT_START; }
        if (phase == Phase.RECORDING) { phase = Phase.STOPPING; return Stop.STOP_MIC; }
        return Stop.NONE;
    }
    synchronized boolean finish() {
        if (phase == Phase.DONE) return false;
        phase = Phase.DONE;
        return true;
    }
}
