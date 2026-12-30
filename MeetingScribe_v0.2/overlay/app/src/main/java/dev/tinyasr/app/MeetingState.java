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
    private final List<Segment> diarizationSource = new ArrayList<>();
    String currentSpeaker = "S1";
    String partial = "";
    String recordingState = "SAVED"; // REC, SAVING, SAVED, INTERRUPTED
    long durationMs;
    String diarizationState = "NOT_RUN"; // NOT_RUN / RUNNING / DONE / FAILED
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

    private static Segment copySegment(Segment s) {
        Segment copy = new Segment(s.speaker, s.fromMs, s.toMs, s.text);
        copy.id = s.id;
        return copy;
    }

    /** Map acoustic turns to approximate word positions. Preserve ambiguous text. */
    synchronized boolean applySpeakerTurns(List<OfflineDiarizer.Turn> turns) {
        if (turns == null || turns.isEmpty() || segments.isEmpty()) return false;
        ArrayList<OfflineDiarizer.Turn> ordered = new ArrayList<>(turns);
        ordered.sort((a,b) -> Long.compare(a.fromMs, b.fromMs));
        LinkedHashMap<Integer,String> ids = new LinkedHashMap<>();
        for (OfflineDiarizer.Turn turn : ordered) {
            if (turn.speaker >= 0) ids.computeIfAbsent(turn.speaker,
                    key -> "S" + (ids.size() + 1));
        }
        if (ids.isEmpty() || (expectedSpeakers > 0 && ids.size() > expectedSpeakers)) return false;
        if (diarizationSource.isEmpty()) {
            for (Segment segment : segments) diarizationSource.add(copySegment(segment));
        }
        ArrayList<Segment> replacement = new ArrayList<>();
        for (Segment original : diarizationSource) {
            if (original.toMs <= original.fromMs || original.text.trim().isEmpty()) {
                Segment copy = copySegment(original);
                copy.speaker = "U";
                replacement.add(copy);
                continue;
            }
            String[] words = original.text.trim().split("\\s+");
            long width = original.toMs - original.fromMs;
            StringBuilder buffer = new StringBuilder();
            String currentId = null;
            int fromIndex = 0;
            for (int i = 0; i < words.length; i++) {
                long position = original.fromMs + width * (2L * i + 1) / (2L * words.length);
                int who = speakerAt(ordered, position);
                String nextId = who == -2 ? "O" : who < 0 ? "U" : ids.get(who);
                if (nextId == null) nextId = "U";
                if (currentId != null && !currentId.equals(nextId)) {
                    long from = original.fromMs + width * fromIndex / words.length;
                    long to = original.fromMs + width * i / words.length;
                    replacement.add(new Segment(currentId, from, Math.max(from, to), buffer.toString()));
                    buffer.setLength(0);
                    fromIndex = i;
                }
                if (buffer.length() != 0) buffer.append(' ');
                buffer.append(words[i]);
                currentId = nextId;
            }
            if (buffer.length() > 0) {
                long from = original.fromMs + width * fromIndex / words.length;
                replacement.add(new Segment(currentId, from, original.toMs, buffer.toString()));
            }
        }
        java.util.HashSet<String> used = new java.util.HashSet<>(ids.values());
        for (Segment segment : replacement) used.add(segment.speaker);
        speakers.entrySet().removeIf(e -> !used.contains(e.getKey())
                && e.getKey().matches("S[0-9]+")
                && e.getValue().equals("گوینده " + e.getKey().substring(1)));
        for (String id : ids.values()) {
            if (!speakers.containsKey(id)) speakers.put(id, "گوینده " + id.substring(1));
        }
        if (used.contains("U")) speakers.put("U", "نامشخص");
        else speakers.remove("U");
        if (used.contains("O")) speakers.put("O", "هم‌زمان / نامشخص");
        else speakers.remove("O");
        nextSpeaker = 2;
        for (String id : speakers.keySet()) {
            if (id.matches("S[0-9]+")) nextSpeaker = Math.max(nextSpeaker, Integer.parseInt(id.substring(1)) + 1);
        }
        currentSpeaker = "S1";
        segments.clear();
        segments.addAll(replacement);
        diarizationState = "DONE";
        return true;
    }

    // A timestamp in two distinct turns is ambiguous. A distant gap has no speaker.
    static int speakerAt(List<OfflineDiarizer.Turn> turns, long atMs) {
        int active = -1, nearest = -1;
        long bestDistance = Long.MAX_VALUE;
        boolean tied = false;
        for (OfflineDiarizer.Turn turn : turns) {
            if (turn.speaker < 0 || turn.toMs <= turn.fromMs) continue;
            if (turn.fromMs <= atMs && atMs < turn.toMs) {
                if (active >= 0 && active != turn.speaker) return -2;
                active = turn.speaker;
            }
            long distance = atMs < turn.fromMs ? turn.fromMs - atMs : atMs - turn.toMs;
            if (distance < bestDistance) {
                bestDistance = distance; nearest = turn.speaker; tied = false;
            } else if (distance == bestDistance && nearest != turn.speaker) {
                tied = true;
            }
        }
        if (active >= 0) return active;
        return !tied && bestDistance <= 300 ? nearest : -1;
    }

    /** Rebuild ASR transcript independently of the saved original so a failed replay can roll back. */
    synchronized void clearTranscriptForReplay() {
        segments.clear();
        diarizationSource.clear();
        partial = "";
        forceNewSegment = true;
        currentSpeaker = "S1";
    }

    synchronized JSONObject snapshot() throws JSONException {
        JSONObject root = new JSONObject();
        root.put("schemaVersion", 1); root.put("title", title);
        root.put("startedAt", startedAt); root.put("currentSpeaker", currentSpeaker);
        root.put("recordingState", recordingState); root.put("durationMs", durationMs);
        root.put("nextSpeaker", nextSpeaker);
        root.put("expectedSpeakers", expectedSpeakers);
        root.put("diarizationState", diarizationState);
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
        JSONArray source = new JSONArray();
        for (Segment s : diarizationSource) {
            JSONObject x = new JSONObject();
            x.put("id", s.id); x.put("speaker", s.speaker);
            x.put("fromMs", s.fromMs); x.put("toMs", s.toMs); x.put("text", s.text);
            source.put(x);
        }
        root.put("diarizationSource", source);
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
        state.diarizationState = root.optString("diarizationState", "NOT_RUN");
        JSONArray body = root.optJSONArray("segments");
        if (body != null) for (int i = 0; i < body.length(); i++) {
            JSONObject x = body.getJSONObject(i);
            Segment s = new Segment(x.optString("speaker", "S1"), x.optLong("fromMs"),
                    x.optLong("toMs"), x.optString("text"));
            s.id = x.optString("id", UUID.randomUUID().toString());
            state.segments.add(s);
        }
        JSONArray source = root.optJSONArray("diarizationSource");
        if (source != null) for (int i = 0; i < source.length(); i++) {
            JSONObject x = source.getJSONObject(i);
            Segment segment = new Segment(x.optString("speaker", "S1"), x.optLong("fromMs"),
                    x.optLong("toMs"), x.optString("text"));
            segment.id = x.optString("id", UUID.randomUUID().toString());
            state.diarizationSource.add(segment);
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
