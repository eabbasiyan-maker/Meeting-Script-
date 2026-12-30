"""Host fault injection on actual closeWriter and completeSaving Activity methods.
Stubs stand in for Android widget, state and storage boundaries only.
"""
from pathlib import Path
import re, shutil, subprocess, tempfile, unittest
ROOT=Path(__file__).resolve().parents[1]
SOURCE=ROOT/"overlay/app/src/main/java/dev/tinyasr/app/MeetingActivity.java"
SHELL=r'''
class Harness {
  private final Object audioLock=new Object();
  private boolean busy=true,saveError=false,autoStopped=false,exitAfterSave=false;
  __AUDIO_ERROR_FIELD__
  FakeWriter writer;
  State state=new State();
  Widget startStop=new Widget(),soundMeter=new Widget(),status=new Widget();
  int diarizationStarts=0;
  static class State { String recordingState="SAVING",partial="partial";}
  static class Widget {String value="";void setText(String s){value=s;}void setEnabled(boolean b){}}
  static class FakeWriter {boolean failure;FakeWriter(boolean f){failure=f;}void close() throws java.io.IOException {if(failure)throw new java.io.IOException("simulated disk error at final WAV header");}}
  void toast(String s){}
  void saveState(){saveError=false;}
  void render(){}
  void startDiarization(){diarizationStarts++;}
  void finish(){}
  __CLOSE_METHOD__
  __COMPLETE_METHOD__
  static void check(boolean condition,String message){if(!condition)throw new AssertionError(message);}
  public static void main(String[] args){
    Harness fail = new Harness();
    fail.writer=new FakeWriter(true);fail.closeWriter();fail.completeSaving(null);
    System.out.println("WAV close failure status="+fail.state.recordingState+" diarizationStarts="+fail.diarizationStarts);
    check("INTERRUPTED".equals(fail.state.recordingState),"WAV finalization failure was falsely marked SAVED");
    check(!fail.soundMeter.value.startsWith("✓"),"UI falsely claimed successful recording");
    check(fail.diarizationStarts==0,"Automatic diarization ran on corrupt WAV");
    Harness ok = new Harness();ok.writer=new FakeWriter(false);ok.closeWriter();ok.completeSaving(null);
    check("SAVED".equals(ok.state.recordingState)&&ok.soundMeter.value.startsWith("✓")&&ok.diarizationStarts==1,"Normal successful save regressed");
    System.out.println("PASS failed final WAV write retains interrupted status; successful capture remains saved");
  }
}
'''
def extract(source,start,end):
    a=source.index(start);return source[a:source.index(end,a)]
class AudioErrorStatusTest(unittest.TestCase):
    @unittest.skipUnless(shutil.which("javac") and shutil.which("java"),"JDK required")
    def test_close_failure_cannot_be_reported_as_success(self):
        s=SOURCE.read_text()
        field=re.search(r"private\s+(?:volatile\s+)?boolean\s+audioError(?:\s*=\s*false)?;",s)
        with tempfile.TemporaryDirectory() as tmp:
            p=Path(tmp)
            text=SHELL.replace("__AUDIO_ERROR_FIELD__",field.group() if field else "").replace("__CLOSE_METHOD__",extract(s,"    private void closeWriter(","    private void render(")).replace("__COMPLETE_METHOD__",extract(s,"    private void completeSaving(","    private void startDiarization("))
            (p/"Harness.java").write_text(text)
            subprocess.run(["javac","-encoding","UTF-8","-d",tmp,str(p/"Harness.java")],check=True)
            subprocess.run(["java","-cp",tmp,"Harness"],check=True)
