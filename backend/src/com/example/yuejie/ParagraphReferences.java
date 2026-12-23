package com.example.yuejie;

import java.util.*;
import java.util.concurrent.*;
import org.json.*;
import static com.example.yuejie.ParagraphCommentApi.*;

/** Upstream paragraph numbers can refer to an earlier revision of the chapter. */
final class ParagraphReferences {
 private final ParagraphCommentApi api;
 private final Set<String> pending=ConcurrentHashMap.newKeySet();
 private static final ThreadPoolExecutor workers=new ThreadPoolExecutor(2,2,15,TimeUnit.SECONDS,
     new ArrayBlockingQueue<>(96),task->{
       Thread t=new Thread(task,"paragraph-reference");
       t.setDaemon(true);
       return t;
     });
 ParagraphReferences(ParagraphCommentApi api){this.api=api;}

 // Resolve only against the exact text received by the reader, never a nearby index.
 static String target(JSONArray paragraphs,String source,String quote){
  if(quote.isEmpty())return "";
  String found="";
  int matches=0;
  for(int i=0;i<paragraphs.length();i++){
   JSONObject p=paragraphs.getJSONObject(i);
   if(!sameParagraph(quote,p.getString("text")))continue;
   found=p.getString("id");
   if(found.equals(source))return source;
   matches++;
  }
  return matches==1?found:"";
 }

 // Older replies use an inclusive end, newer ones an exclusive end. Never search
 // for a short substring elsewhere: both the paragraph and the range must agree.
 static boolean matches(String paragraph,String original,JSONObject position){
  String text=withoutTerminators(paragraph),part=withoutTerminators(original);
  if(part.isEmpty())return false;
  if(text.equals(part))return true;
  if(position==null)return false;
  int start=position.optInt("start_word_pos",-1),end=position.optInt("end_word_pos",-1);
  if(start<0||end<start||!text.startsWith(part,start))return false;
  return end==start+part.length()||end==start+part.length()-1;
 }

 Stats resolve(String book,String chapter,String version,JSONObject mapping,Stats input){
  JSONObject counts=new JSONObject();
  boolean checking=input.verifying();
  Map<String,String> sources=new HashMap<>();
  for(String id:input.counts().keySet()){
   long count=input.counts().optLong(id);
   if(count<=0||!id.matches("[0-9]{1,9}"))continue;
   String k=key("reference",book,chapter,version,id,"");
   CommentStore.Entry checked=api.cache.get(k,STATS_TTL);
   if(checked==null||checked.stale||checked.value.optLong("count")!=count){
    checking=true;
    boolean retry=checked!=null&&checked.value.optBoolean("retry")&&checked.value.optLong("count")==count;
    schedule(k,book,chapter,version,id,count,mapping,retry);
    continue;
   }
   if(checked.value.optBoolean("retry")){checking=true;continue;}
   String dest=checked.value.optString("dest");
   if(dest.isEmpty())continue;
   // One bubble must open one well-defined upstream thread. Prefer its native ID.
   if(sources.containsKey(dest)&&!id.equals(dest))continue;
   sources.put(dest,id);
   counts.put(dest,checked.value.getLong("visible"));
  }
  for(var route:sources.entrySet()){
   api.cache.put(key("thread",book,chapter,version,route.getKey(),""),
       new JSONObject().put("source",route.getValue()));
  }
  return new Stats(counts,input.status(),checking);
 }

 String source(String book,String chapter,String version,String dest){
  CommentStore.Entry route=api.cache.get(key("thread",book,chapter,version,dest,""));
  return route==null||route.stale?dest:route.value.getString("source");
 }

 private void schedule(String k,String book,String chapter,String version,String id,long count,JSONObject mapping,boolean retry){
  if(!pending.add(k))return;
  try{
   workers.execute(()->{
    try{
     JSONObject page=api.readPage(book,chapter,version,id,"",mapping.getJSONArray("paragraph_meta"));
     int shown=page.getJSONArray("items").length();
     if(shown==0&&!page.optBoolean("rejected")){
      // An empty page contradicts a positive count. Recheck once before cooling down.
      JSONObject uncertain=new JSONObject().put("count",count).put("retry",!retry);
      api.cache.put(k,uncertain,STATS_TTL-(retry?30000:1000));
      return;
     }
     String dest=shown==0?"":target(mapping.getJSONArray("paragraph_meta"),id,page.optString("quote"));
     if(!dest.isEmpty())api.cache.put(key("page",book,chapter,version,id,""),page);
     // Later pages are validated as they are opened.
     long visible=page.optBoolean("more")?count:shown;
     api.cache.put(k,new JSONObject().put("count",count).put("dest",dest).put("visible",visible));
    }catch(Exception error){
     if(error instanceof InterruptedException)Thread.currentThread().interrupt();
     api.cache.put(k,new JSONObject().put("count",count).put("retry",true),STATS_TTL-5000);
     System.err.println("paragraph_reference event=retry reason="+error.getClass().getSimpleName());
    }finally{pending.remove(k);}
   });
  }catch(RejectedExecutionException busy){pending.remove(k);}
 }
}
