package dev.tinyasr.app;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Single-meeting transcript + intentionally user-confirmed speaker labels. */
final class MeetingState {
    static final class Segment {
        String id = UUID.randomUUID().toString();
        String speaker;
        long fromMs;
        long toMs;
        String text;
        Segment(String speaker, long from, long to, String text) {
            this.speaker = speaker; fromMs = from; toMs = to; this.text = text;
        }
    }

    final LinkedHashMap<String, String> speakers = new LinkedHashMap<>();
    final List<Segment> segments = new ArrayList<>();
    String currentSpeaker = "S1";
    String partial = "";
    String recordingState = "SAVED"; // REC, SAVING, SAVED, INTERRUPTED
    long durationMs;
    int expectedSpeakers = 0; // 0 = auto, otherwise expected count supplied by user
    String title = "جلسه جدید";
    long startedAt = System.currentTimeMillis();
    private int nextSpeaker = 2;
    private boolean forceNewSegment = true;

    MeetingState() { speakers.put("S1", "گوینده ۱"); }

    synchronized String newSpeaker() {
        String id = "S" + nextSpeaker++;
        speakers.put(id, "گوینده " + (nextSpeaker - 1));
        currentSpeaker = id;
        forceNewSegment = true;
        return id;
    }

    synchronized void useSpeaker(String id) {
        if (!speakers.containsKey(id)) return;
        currentSpeaker = id;
        forceNewSegment = true;
    }

    synchronized void renameSpeaker(String id, String name) {
        if (speakers.containsKey(id) && name != null && !name.trim().isEmpty()) {
            speakers.put(id, name.trim());
        }
    }

    synchronized void reassign(int segmentIndex, String speaker) {
        if (segmentIndex >= 0 && segmentIndex < segments.size() && speakers.containsKey(speaker)) {
            segments.get(segmentIndex).speaker = speaker;
        }
    }

    synchronized String speakerName(String id) {
        String name = speakers.get(id);
        return name == null ? id : name;
    }

    /** TinyASR emits word timestamps as seconds since stream start. */
    synchronized boolean consume(String json, long fallbackMs) throws JSONException {
        if (json == null || json.length() < 3) return false;
        boolean changed = false;
        JSONArray events = new JSONArray(json);
        for (int i = 0; i < events.length(); i++) {
            JSONObject e = events.optJSONObject(i);
            if (e == null) continue;
            String kind = e.optString("type");
            if ("commit".equals(kind)) {
                JSONArray words = e.optJSONArray("words");
                String text = Transcript.join(words);
                if (text.trim().isEmpty()) continue;
                long from = fallbackMs, to = fallbackMs;
                if (words != null && words.length() > 0) {
                    JSONObject first = words.optJSONObject(0);
                    JSONObject last = words.optJSONObject(words.length() - 1);
                    if (first != null && first.has("start")) from = Math.max(0, (long) (first.optDouble("start", 0) * 1000));
                    if (last != null && last.has("end")) to = Math.max(from, (long) (last.optDouble("end", 0) * 1000));
                }
                // Merge neighboring commits for readability; keep speaker edits intact.
                Segment previous = segments.isEmpty() ? null : segments.get(segments.size() - 1);
                if (!forceNewSegment && previous != null && previous.speaker.equals(currentSpeaker)
                        && from - previous.toMs <= 1200 && to - previous.fromMs <= 15000) {
                    previous.text += text.startsWith("،") || text.startsWith(".") ? text : " " + text;
                    previous.toMs = Math.max(previous.toMs, to);
                } else {
                    segments.add(new Segment(currentSpeaker, from, to, text));
                }
                forceNewSegment = false;
                changed = true;
            } else if ("partial".equals(kind)) {
                String open = Transcript.join(e.optJSONArray("open"));
                String tail = Transcript.join(e.optJSONArray("tail"));
                partial = (open + " " + tail).trim();
                changed = true;
            } else if ("eou".equals(kind)) {
                forceNewSegment = true;
            }
        }
        return changed;
    }

    synchronized JSONObject snapshot() throws JSONException {
        JSONObject root = new JSONObject();
        root.put("schemaVersion", 1); root.put("title", title);
        root.put("startedAt", startedAt); root.put("currentSpeaker", currentSpeaker);
        root.put("recordingState", recordingState); root.put("durationMs", durationMs);
        root.put("nextSpeaker", nextSpeaker);
        root.put("expectedSpeakers", expectedSpeakers);
        JSONObject people = new JSONObject();
        for (Map.Entry<String,String> e : speakers.entrySet()) people.put(e.getKey(), e.getValue());
        root.put("speakers", people);
        JSONArray body = new JSONArray();
        for (Segment s : segments) {
            JSONObject x = new JSONObject();
            x.put("id", s.id); x.put("speaker", s.speaker);
            x.put("fromMs", s.fromMs); x.put("toMs", s.toMs); x.put("text", s.text);
            body.put(x);
        }
        root.put("segments", body);
        return root;
    }

    static MeetingState read(JSONObject root) throws JSONException {
        MeetingState state = new MeetingState();
        state.title = root.optString("title", "جلسه");
        state.startedAt = root.optLong("startedAt", System.currentTimeMillis());
        state.recordingState = root.optString("recordingState", "SAVED");
        state.durationMs = root.optLong("durationMs", 0);
        state.speakers.clear();
        JSONObject p = root.optJSONObject("speakers");
        if (p != null) {
            java.util.Iterator<String> keys = p.keys();
            while (keys.hasNext()) {
                String id = keys.next(); state.speakers.put(id, p.optString(id));
            }
        }
        if (state.speakers.isEmpty()) state.speakers.put("S1", "گوینده ۱");
        state.currentSpeaker = root.optString("currentSpeaker", "S1");
        state.nextSpeaker = Math.max(2, root.optInt("nextSpeaker", 2));
        state.expectedSpeakers = Math.max(0, Math.min(20, root.optInt("expectedSpeakers", 0)));
        JSONArray body = root.optJSONArray("segments");
        if (body != null) for (int i = 0; i < body.length(); i++) {
            JSONObject x = body.getJSONObject(i);
            Segment s = new Segment(x.optString("speaker", "S1"), x.optLong("fromMs"),
                    x.optLong("toMs"), x.optString("text"));
            s.id = x.optString("id", UUID.randomUUID().toString());
            state.segments.add(s);
        }
        return state;
    }

    synchronized String plainText() {
        StringBuilder sb = new StringBuilder(title).append("\n\n");
        for (Segment s : segments) {
            long seconds = s.fromMs / 1000;
            sb.append(String.format(java.util.Locale.US, "[%02d:%02d:%02d] ",
                    seconds / 3600, (seconds % 3600) / 60, seconds % 60));
            sb.append(speakerName(s.speaker)).append(": ").append(s.text).append('\n');
        }
        return sb.toString();
    }
}
