package com.example.yuejie;

import org.json.*;

/** JVM checks. Use the app classes with the backend JSON dependency, no Android runtime. */
public final class BubbleWindowChecks {
 static int n;
 static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);n++;}
 public static void main(String[] args)throws Exception{
  long now=1_000_000L;
  check(BubbleWindow.fresh(now,now+299999),"fresh until five minutes");
  check(!BubbleWindow.fresh(now,now+300000),"expires at five minutes");
  check(!BubbleWindow.fresh(now,now-1),"clock rollback");
  check(!BubbleWindow.fresh(0,now),"missing timestamp");
  check(BubbleWindow.IDLE_MS>5000,"allow a quiet period beyond five seconds");
  check(BubbleWindow.retryDelay(1)>0&&BubbleWindow.retryDelay(2)>BubbleWindow.retryDelay(1)
      &&BubbleWindow.retryDelay(3)==0,"two retries with increasing delay");
  String tail=BubbleWindow.tailPosition("old",4820,11,12);
  check(!BubbleWindow.resumeNext(tail,"old",4820,7,8),"no new chapter yet");
  check(BubbleWindow.resumeNext(tail,"old",4820,7,9),"continue at yesterday's last page with a new chapter");
  check(!BubbleWindow.resumeNext(tail,"old",300,7,9),"different offset");
  check(!BubbleWindow.resumeNext(tail,"other",4820,7,9),"different chapter");
  check(BubbleWindow.tailPosition("old",300,1,12).isEmpty(),"middle pages never mark imminent entry");
  BubbleWindow window=new BubbleWindow();
  check(!window.beginPrefetch("next",7,10),"no early fetch");
  check(window.beginPrefetch("next",8,10),"penultimate page");
  check(!window.beginPrefetch("next",9,10),"no duplicate on last page");
  check(!window.beginPrefetch("next",8,10),"no duplicate on backtrack");
  window.entered();
  check(window.beginPrefetch("next",0,1),"one-page chapter");
  JSONObject body=new JSONObject().put("id","book-chapter").put("text","body").put("item_version","a")
    .put("paragraph_meta",new JSONArray().put(new JSONObject().put("id","0").put("start",0).put("end",4).put("text","body")));
  long time=System.currentTimeMillis();
  ParagraphSnapshot saved=new ParagraphSnapshot(body,new JSONObject().put("0",9),time-300001);
  check(!saved.fresh(body)&&Long.valueOf(9).equals(saved.counts.get(0)),"expiry preserves displayed counts");
  ParagraphSnapshot empty=new ParagraphSnapshot(body,new JSONObject(),time);
  check(empty.fresh(body)&&empty.counts.isEmpty(),"verified zero is a cache hit");
  JSONObject changed=new JSONObject(body.toString());
  check(!empty.fresh(changed.put("item_version","b")),"same text, different version");
  check(!empty.fresh(changed.put("item_version","a").put("text","new")),"new text, same version");
  check(!empty.fresh(changed.put("text","body").put("id","other")),"different chapter");
  JSONObject malformed=new JSONObject(body.toString());
  JSONObject row=malformed.getJSONArray("paragraph_meta").getJSONObject(0);
  row.put("text","else");
  check(new ParagraphSnapshot(malformed,saved.stats).counts.isEmpty(),"a matching chapter alone cannot authorize a wrong quote");
  row.put("text","body").put("start",1);
  check(new ParagraphSnapshot(malformed,saved.stats).counts.isEmpty(),"wrong paragraph offset rejected");
  row.put("start",0);
  malformed.put("text","body\n\nbody").getJSONArray("paragraph_meta").put(new JSONObject(row.toString()).put("start",6).put("end",10));
  check(new ParagraphSnapshot(malformed,saved.stats).counts.isEmpty(),"duplicate paragraph identifiers rejected");
  CommentExecutor worker=new CommentExecutor();
  NetworkWork.readingRequests.incrementAndGet();
  try{
   java.util.concurrent.atomic.AtomicInteger calls=new java.util.concurrent.atomic.AtomicInteger();
   worker.enqueue(CommentExecutor.BUBBLE,()->true,calls::incrementAndGet).get(2,java.util.concurrent.TimeUnit.SECONDS);
   check(calls.get()==1,"next bubbles start while other chapters are downloading");
   worker.enqueue(CommentExecutor.BUBBLE,()->false,calls::incrementAndGet);
   worker.shutdown();
   check(worker.awaitTermination(2,java.util.concurrent.TimeUnit.SECONDS)&&calls.get()==1,"abandoned prefetch stays cancelled");
  }finally{NetworkWork.readingRequests.decrementAndGet();worker.shutdownNow();}
  System.out.println("PASS "+n+" chapter bubble policy checks");
 }
}
