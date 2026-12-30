"""Host fault-injection on the actual service-owned MeetingCaptureSession.onMicChunk source.
The Engine boundary stub models its pinned upstream contract: ensure() may fail
before Job.run, but Callback.done(error) still runs. No Android microphone/native
model is executed. The source method and counters, not reimplemented policy,
are compiled verbatim in a small Java test shell.
"""
from pathlib import Path
import re, shutil, subprocess, tempfile, unittest
ROOT=Path(__file__).resolve().parents[1]
ACTIVITY=ROOT/"overlay/app/src/main/java/dev/tinyasr/app/MeetingCaptureSession.java"
SHELL=r'''
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
class Harness {
  static final int MAX_QUEUED=12;
  private final AtomicInteger queued=new AtomicInteger();
  private final AtomicLong recordedBytes=new AtomicLong();
  private final LatencyStub latency=new LatencyStub();
  static class LatencyStub {void capture(long a,long b){} void markGap(){}}
  static class SystemClock {static long elapsedRealtime(){return 0;}}
  long durationMs(){return recordedBytes.get()*1000L/32000L;}
  __LOSS_FIELD__
  private volatile boolean capturing=true;
  private volatile boolean audioError;
  private volatile long asrSession=1;
  private volatile float liveMicLevel;
  private final Object audioLock=new Object();
  private String packPath="fake";
  FakeWriter writer=new FakeWriter();
  FakeUi ui=new FakeUi();
  static class FakeWriter {int bytes;void append(byte[] b,int n){bytes+=n;}}
  static class FakeUi {void post(Runnable r){r.run();}}
  private void toast(String message) {}
  private void stopMeeting(){capturing=false;}
  private void acceptEvents(String s){}
  __ACTUAL_METHOD__
  private int losses() throws Exception {
    Object x=Harness.class.getDeclaredField("droppedAsrChunks").get(this);
    return x instanceof AtomicInteger?((AtomicInteger)x).get():(Integer)x;
  }
  static void check(boolean v,String message){if(!v)throw new AssertionError(message);}
  public static void main(String[] args)throws Exception{
    Harness h=new Harness();
    Engine.instance.mode="ensure_error"; h.onMicChunk(new byte[3200],3200,.25f);
    System.out.println("ensure_error pending="+h.queued.get()+" loss="+h.losses()+" bytes="+h.writer.bytes);
    check(h.queued.get()==0,"A failed model load leaked the pending slot");
    check(h.losses()==1,"A failed model load did not mark replay-required loss");
    check(h.writer.bytes==3200,"Original PCM was not retained");
    Engine.instance.mode="job_error"; h.onMicChunk(new byte[3200],3200,.25f);
    check(h.queued.get()==0,"Failed native ASR job leaked the pending slot");
    check(h.losses()==2,"Failed native ASR job was not marked as loss");
    Engine.instance.mode="ok"; h.onMicChunk(new byte[3200],3200,.25f);
    check(h.queued.get()==0,"Normal completion leaked a slot");
    check(h.losses()==2,"Successful ASR job spuriously marked loss");
    check(h.writer.bytes==9600,"WAV did not preserve all three chunks");
    h.asrSession=0; h.onMicChunk(new byte[3200],3200,.25f);
    check(h.losses()==3,"No active ASR session did not mark recoverable loss");
    check(h.writer.bytes==12800,"No-session PCM was not preserved");
    h.asrSession=1; h.queued.set(12);h.onMicChunk(new byte[3200],3200,.25f);
    check(h.queued.get()==12 && h.losses()==4,"Backpressure should preserve slots and mark a recoverable drop");
    check(h.writer.bytes==16000,"Backpressure dropped original PCM");
    System.out.println("PASS pre-job loading failure, native job failure, success, missing session, saturation; original PCM retained");
  }
}
class Engine {
  static final Engine instance=new Engine();String mode="ok";
  static Engine get(){return instance;}
  interface Job {void run(Object h)throws Exception;}
  interface Callback {void done(String error);}
  static float[] pcm16ToFloat(byte[] b,int n){return new float[n/2];}
  void submit(String path,Job job,Callback callback){
    if(mode.equals("ensure_error")){callback.done("model load error");return;}
    try{job.run(new Object());callback.done(null);}
    catch(Exception e){callback.done(e.getMessage());}
  }
}
class TinyAsr {
  static String nativeSessionPush(long id,float[] samples,int n){
    if(Engine.instance.mode.equals("job_error"))throw new IllegalStateException("native push error");
    return "[]";
  }
}
'''
class LiveAsrQueueTest(unittest.TestCase):
    @unittest.skipUnless(shutil.which("javac") and shutil.which("java"),"JDK required")
    def test_engine_callback_error_releases_slot_marks_replay_and_preserves_pcm(self):
        source=ACTIVITY.read_text()
        start=source.index("    private void onMicChunk(")
        end=source.index("    private void acceptEvents(",start)
        field=re.search(r"private\s+(?:final\s+|volatile\s+)*(?:AtomicInteger|int)\s+droppedAsrChunks(?:\s*=\s*new AtomicInteger\(\))?;",source)
        self.assertIsNotNone(field)
        with tempfile.TemporaryDirectory() as tmp:
            p=Path(tmp)
            (p/"Harness.java").write_text(SHELL.replace("__LOSS_FIELD__",field.group()).replace("__ACTUAL_METHOD__",source[start:end]))
            (p/"Log.java").write_text("package android.util; public class Log { public static int e(String a,String b){return 0;} }")
            subprocess.run(["javac","-encoding","UTF-8","-d",tmp,str(p/"Harness.java"),str(p/"Log.java")],check=True)
            subprocess.run(["java","-cp",tmp,"Harness"],check=True)
