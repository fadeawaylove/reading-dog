package com.example.yuejie;

/** Cache freshness is checked at entry, never on the displayed chapter. */
final class BubbleWindow {
 static final long TTL=5*60_000L;
 static final int IDLE_MS=15_000;
 // At most two additional connections. A successful stream needs no timer or poll.
 static int retryDelay(int failures){return failures==1?1000:failures==2?3000:0;}
 static boolean fresh(long saved,long now){return saved>0&&now>=saved&&now-saved<TTL;}
 static boolean nearEnd(int page,int pages){return page>=0&&page<pages&&pages-page<=2;}
 static String tailPosition(String chapter,int offset,int page,int pages){
  return nearEnd(page,pages)?chapter+":"+offset:"";
 }
 static boolean resumeNext(String saved,String chapter,int offset,int index,int size){
  return index>=0&&index+1<size&&!chapter.isEmpty()&&saved.equals(chapter+":"+offset);
 }
 private String attempted="";
 boolean beginPrefetch(String id,int page,int pages){
  if(!nearEnd(page,pages)||id.isEmpty()||id.equals(attempted))return false;
  attempted=id;
  return true;
 }
 void entered(){attempted="";}
}
