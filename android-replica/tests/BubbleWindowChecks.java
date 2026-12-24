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
  check(BubbleWindow.inTime(now,now+4999),"within deadline");
  check(!BubbleWindow.inTime(now,now+5000),"deadline cannot be extended");
  BubbleWindow window=new BubbleWindow();
  check(!window.beginPrefetch("next",7,10),"no early fetch");
  check(window.beginPrefetch("next",8,10),"penultimate page");
  check(!window.beginPrefetch("next",9,10),"no duplicate on last page");
  check(!window.beginPrefetch("next",8,10),"no duplicate on backtrack");
  window.entered();
  check(window.beginPrefetch("next",0,1),"one-page chapter");
  JSONObject body=new JSONObject().put("id","book-chapter").put("text","body").put("item_version","a")
    .put("paragraph_meta",new JSONArray().put(new JSONObject().put("id","0").put("start",0)));
  long time=System.currentTimeMillis();
  ParagraphSnapshot saved=new ParagraphSnapshot(body,new JSONObject().put("0",9),time-300001);
  check(!saved.fresh(body)&&Long.valueOf(9).equals(saved.counts.get(0)),"expiry preserves displayed counts");
  ParagraphSnapshot empty=new ParagraphSnapshot(body,new JSONObject(),time);
  check(empty.fresh(body)&&empty.counts.isEmpty(),"verified zero is a cache hit");
  JSONObject changed=new JSONObject(body.toString());
  check(!empty.fresh(changed.put("item_version","b")),"same text, different version");
  check(!empty.fresh(changed.put("item_version","a").put("text","new")),"new text, same version");
  check(!empty.fresh(changed.put("text","body").put("id","other")),"different chapter");
  System.out.println("PASS "+n+" chapter bubble policy checks");
 }
}
