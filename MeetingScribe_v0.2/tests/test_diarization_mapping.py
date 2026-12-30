import json
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

STUBS = {
    "OfflineDiarizer.java": "package dev.tinyasr.app; final class OfflineDiarizer { static final class Turn {\nfinal long fromMs,toMs; final int speaker; final float confidence;\nTurn(long a,long b,int s,float c){fromMs=a;toMs=b;speaker=s;confidence=c;} } }\n",
    "Transcript.java": "package dev.tinyasr.app; class Transcript { static String join(org.json.JSONArray a){return \"\";} }\n",
    "JSONObject.java": "package org.json; public class JSONObject {\npublic JSONObject(){} public JSONObject put(String k,Object v) throws JSONException{return this;}\npublic String optString(String k,String d){return d;} public long optLong(String k,long d){return d;}\npublic long optLong(String k){return 0;} public int optInt(String k,int d){return d;}\npublic boolean has(String k){return false;} public double optDouble(String k,double d){return d;}\npublic JSONObject optJSONObject(String k){return null;} public JSONArray optJSONArray(String k){return null;}\npublic java.util.Iterator<String> keys(){return java.util.Collections.emptyIterator();}\npublic String optString(String k){return \"\";} }\n",
    "JSONArray.java": "package org.json; public class JSONArray {\npublic JSONArray(){} public JSONArray(String s) throws JSONException {} public int length(){return 0;} public JSONObject optJSONObject(int i){return null;}\npublic JSONObject getJSONObject(int i) throws JSONException{return null;}\npublic JSONArray put(Object v){return this;} }\n",
    "JSONException.java": "package org.json; public class JSONException extends Exception {}\n"
}
TEST = "package dev.tinyasr.app;\nimport java.util.*;\npublic class MeetingStateDiarizationTest {\n    static void check(boolean ok) { if (!ok) throw new AssertionError(); }\n    static OfflineDiarizer.Turn turn(long a,long b,int s) { return new OfflineDiarizer.Turn(a,b,s,1); }\n    public static void main(String[] args) {\n        List<OfflineDiarizer.Turn> turns = Arrays.asList(turn(0,1000,4),turn(800,1600,9),turn(2000,2600,4));\n        check(MeetingState.speakerAt(turns, 300)==4);\n        check(MeetingState.speakerAt(turns, 900)==-2);\n        check(MeetingState.speakerAt(turns, 1200)==9);\n        check(MeetingState.speakerAt(turns, 2300)==4);\n        check(MeetingState.speakerAt(turns, 4000)==-1);\n        MeetingState state = new MeetingState();\n        state.expectedSpeakers=2;\n        state.segments.add(new MeetingState.Segment(\"S1\",0,2600,\"one two three four five six seven eight nine\"));\n        check(state.applySpeakerTurns(turns));\n        check(!state.speakers.containsKey(\"S3\"));\n        StringBuilder first=new StringBuilder();\n        for (MeetingState.Segment s:state.segments) first.append(s.text).append(' ');\n        check(state.applySpeakerTurns(turns));\n        StringBuilder second=new StringBuilder();\n        for (MeetingState.Segment s:state.segments) second.append(s.text).append(' ');\n        check(first.toString().equals(second.toString()));\n        check(!state.applySpeakerTurns(Arrays.asList(turn(0,500,1),turn(500,1000,2),turn(1000,1500,3))));\n        System.out.println(\"Diarization mapping tests passed\");\n    }\n}"

class DiarizationMappingTest(unittest.TestCase):
    @unittest.skipUnless(shutil.which("javac") and shutil.which("java"), "JDK required")
    def test_mapping(self):
        root = Path(__file__).resolve().parents[1]
        source = root / "overlay/app/src/main/java/dev/tinyasr/app/MeetingState.java"
        with tempfile.TemporaryDirectory() as tmp:
            work = Path(tmp)
            for name, content in STUBS.items():
                (work / name).write_text(content, encoding="utf-8")
            shutil.copy(source, work / "MeetingState.java")
            (work / "MeetingStateDiarizationTest.java").write_text(TEST, encoding="utf-8")
            subprocess.run(["javac", "-encoding", "UTF-8", "-d", str(work / "classes"),
                            *map(str, work.glob("*.java"))], check=True)
            subprocess.run(["java", "-cp", str(work / "classes"),
                            "dev.tinyasr.app.MeetingStateDiarizationTest"], check=True)

if __name__ == "__main__":
    unittest.main()
