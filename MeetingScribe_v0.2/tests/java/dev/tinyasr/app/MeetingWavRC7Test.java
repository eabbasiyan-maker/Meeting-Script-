package dev.tinyasr.app;
import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.Arrays;
public final class MeetingWavRC7Test {
  static void check(boolean c,String msg){if(!c)throw new AssertionError(msg);}
  static long uint32(byte[] h,int p){return Integer.toUnsignedLong((h[p]&255)|((h[p+1]&255)<<8)|((h[p+2]&255)<<16)|((h[p+3]&255)<<24));}
  static void assertFormat(File f,int bytes) throws Exception {
    try(RandomAccessFile r=new RandomAccessFile(f,"r")){
      byte[] h=new byte[44];r.readFully(h);
      check(r.length()==44L+bytes,"recovered WAV length: expected "+(44L+bytes)+" got "+r.length());
      check(uint32(h,4)==36L+bytes,"RIFF size mismatch");
      check(uint32(h,40)==bytes,"data size mismatch");
      check(bytes%2==0,"PCM16 incomplete frame");
      check(uint32(h,24)==16000L,"sample rate mismatch");
    }
  }
  public static void main(String[] args)throws Exception {
    Path d=Files.createTempDirectory("ms-rc7");try{
      File f=d.resolve("15min.wav").toFile();
      byte[] pcm=new byte[32000];for(int i=0;i<pcm.length;i++)pcm[i]=(byte)(i*31);
      MessageDigest ref=MessageDigest.getInstance("SHA-256");
      try(MeetingWav w=new MeetingWav(f)){
        for(int i=0;i<900;i++){w.append(pcm,pcm.length);ref.update(pcm);}
      }
      assertFormat(f,900*32000);
      MessageDigest actual=MessageDigest.getInstance("SHA-256");
      try(InputStream in=new FileInputStream(f)){in.skipNBytes(44);byte[] b=new byte[4096];int k;while((k=in.read(b))!=-1)actual.update(b,0,k);}
      check(Arrays.equals(ref.digest(),actual.digest()),"15min PCM sample hash differs");
      System.out.println("PASS 15-minute PCM writer preserves all original bytes (host, not microphone)");
      File interrupted=d.resolve("interrupted.wav").toFile();
      // Simulate an interrupted write after 2 complete PCM16 frames + one dangling byte.
      byte[] complete={1,2,3,4};
      try(RandomAccessFile rf=new RandomAccessFile(interrupted,"rw")){
        rf.write(new byte[44]);rf.write(complete);rf.write(5);
      }
      MeetingWav.repair(interrupted);
      assertFormat(interrupted,complete.length);
      byte[] content=Files.readAllBytes(interrupted.toPath());
      check(Arrays.equals(complete,Arrays.copyOfRange(content,44,content.length)),"repair modified valid PCM frames");
      MeetingWav.repair(interrupted);assertFormat(interrupted,complete.length);
      System.out.println("PASS recovery ignores only incomplete trailing PCM16 byte; complete samples preserved; repeat safe");
    }finally{try(var s=Files.walk(d)){s.sorted(java.util.Comparator.reverseOrder()).forEach(p->{try{Files.delete(p);}catch(Exception e){throw new RuntimeException(e);}});}}
  }
}
