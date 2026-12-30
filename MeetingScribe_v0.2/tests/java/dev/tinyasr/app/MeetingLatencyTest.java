package dev.tinyasr.app;

public final class MeetingLatencyTest {
    private static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
    public static void main(String[] args) {
        // Live estimates use a capture-clock anchor, not just queue depth or wall Unix time.
        MeetingLatency m = new MeetingLatency();
        m.capture(2000, 10000);
        m.commit(1600);
        m.endUtterance(11100); // last recorded word ended at ~9600; event at 11100
        check(m.count() == 1 && m.p95Ms() == 1500, "Expected 1500ms end-of-utterance latency");
        m.endUtterance(11500);
        check(m.count() == 1, "Duplicate EOU must not be a second sample");
        // Rejected timestamps and finish flush must not create a zero-latency fake sample.
        m.commit(3000);
        m.endUtterance(12000);
        check(m.count() == 1, "Future word timestamp is invalid");
        m.capture(4000, 12500);
        m.commit(3900);
        m.endUtterance(15000);
        check(m.count() == 2 && m.p95Ms() == 2600, "Include capture stall / delayed engine event");
        for (int i=0; i<18; i++) {
            long pcm=5000+i*1000L, clock=16000+i*1000L;
            m.capture(pcm,clock);
            m.commit(pcm-100);
            m.endUtterance(clock+900);
        }
        check(m.count()==20 && m.p95Ms()==1500, "Nearest rank p95 over twenty samples");
        check(m.validForGate(), "Twenty continuous observed utterances");
        m.markGap();
        check(!m.validForGate(), "Any ASR gap invalidates the measurement for acceptance");
        m.capture(24000, 35000); m.commit(23900); m.endUtterance(35500);
        check(m.count()==20, "No timing samples after discontinuous native input");
        String json=m.toJson();
        check(json.contains("\"validForGate\":false") && !json.contains("text") && !json.contains("user"),"Local report must contain aggregates only");
        System.out.println("PASS monotonic latency anchor, EOU dedupe, timestamp rejection, p95 and gap invalidation");
    }
}
