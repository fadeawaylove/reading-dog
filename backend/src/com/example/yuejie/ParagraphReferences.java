package com.example.yuejie;

import java.util.*;
import java.util.concurrent.*;
import org.json.*;
import static com.example.yuejie.ParagraphCommentApi.*;

/** Upstream paragraph numbers can refer to an earlier revision of the chapter. */
final class ParagraphReferences {
 private final ParagraphCommentApi api;
 private final Set<String> pending=ConcurrentHashMap.newKeySet();
 private static final ThreadPoolExecutor workers=new ThreadPoolExecutor(12,12,15,TimeUnit.SECONDS,
     new ArrayBlockingQueue<>(96),task->{
       Thread t=new Thread(task,"paragraph-reference");
       t.setDaemon(true);
       return t;
     });
 final MovedParagraphs moves;
 ParagraphReferences(ParagraphCommentApi api){this.api=api;moves=new MovedParagraphs(api.api.context);}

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

 // Start exact-quote checks as soon as the verified body and first sample are both ready.
 void prime(String book,String chapter,String version,JSONObject mapping,Stats input){
  // Until the client supplies its reading offset, leave capacity for a mid-chapter resume.
  scheduleInOrder(book,chapter,version,mapping,input,0,8);
 }
 void prioritize(String book,String chapter,String version,JSONObject mapping,Stats input,int offset){
  scheduleInOrder(book,chapter,version,mapping,input,offset,Integer.MAX_VALUE);
 }
 private void scheduleInOrder(String book,String chapter,String version,JSONObject mapping,Stats input,int offset,int limit){
  JSONArray paragraphs=mapping.optJSONArray("paragraph_meta");
  if(paragraphs==null)return;
  int focus=0;
  while(focus+1<paragraphs.length()&&paragraphs.getJSONObject(focus).optInt("end")<=offset)focus++;
  // Start next to the requested character, then expand towards both ends.
  for(int step=0;step<2*paragraphs.length()&&limit>0;step++){
   int at=focus+(step%2==0?step/2:-(step+1)/2);
   if(at<0||at>=paragraphs.length())continue;
   String id=paragraphs.getJSONObject(at).optString("id");
   long count=input.counts().optLong(id);
   if(count<=0||!id.matches("[0-9]{1,9}"))continue;
   limit--;
   String k=key("reference",book,chapter,version,id,"");
   CommentStore.Entry prior=api.cache.get(k,STATS_TTL);
   if(prior==null||prior.stale||prior.value.optLong("count")!=count)
    schedule(k,book,chapter,version,id,count,mapping,prior!=null&&prior.value.optBoolean("retry")&&prior.value.optLong("count")==count);
  }
 }
 boolean checking(String book,String chapter,String version){
  String suffix=":"+book+":"+chapter+":"+version+":";
  for(String k:pending)if(k.startsWith("reference"+suffix)||k.startsWith("moved"+suffix))return true;
  return false;
 }
 Stats resolve(String book,String chapter,String version,JSONObject mapping,Stats input){
  return resolve(book,chapter,version,mapping,input,false);
 }
 Stats resolve(String book,String chapter,String version,JSONObject mapping,Stats input,boolean allowPartial){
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
  for(var candidate:moves.find(book,chapter,version,mapping.optJSONArray("paragraph_meta")).entrySet()){
   String dest=candidate.getKey();
   if(sources.containsKey(dest))continue;
   MovedParagraphs.Link link=candidate.getValue();
   String pageKey=movedKey(book,chapter,version,dest,"",link);
   CommentStore.Entry entry=api.cache.get(pageKey,STATS_TTL);
   if(entry==null||entry.stale){
    checking=true;
    verifyMoved(book,chapter,version,dest,mapping.getJSONArray("paragraph_meta"),link,pageKey);
    continue;
   }
   int shown=entry.value.getJSONArray("items").length();
   if(shown==0||!sameParagraph(entry.value.optString("quote"),link.text()))continue;
   counts.put(dest,shown);
   api.cache.put(key("thread",book,chapter,version,dest,""),new JSONObject().put("moved",link.key()));
  }
  // An outstanding native thread may supersede a moved route. Use only native
  // counts from this exact resolution pass, after both statistics and quotes passed.
  if(allowPartial&&checking&&!input.verifying()){
   JSONObject ready=new JSONObject();
   for(var route:sources.entrySet()){
    String id=route.getKey();
    if(id.equals(route.getValue())&&counts.optLong(id)>0)ready.put(id,counts.getLong(id));
   }
   if(!ready.isEmpty())return new Stats(ready,"PARTIAL");
  }
  return new Stats(counts,input.status(),checking);
 }

 private static String movedKey(String book,String chapter,String version,String dest,String cursor,MovedParagraphs.Link link){
  return key("moved",book,chapter,version,dest,link.key()+":"+cursor);
 }
 private void verifyMoved(String book,String chapter,String version,String dest,JSONArray paragraphs,MovedParagraphs.Link link,String pageKey){
  if(!pending.add(pageKey))return;
  try{
   workers.execute(()->{
    try{open(book,chapter,version,dest,"",paragraphs,link);}
    catch(Exception failure){
     if(failure instanceof InterruptedException)Thread.currentThread().interrupt();
     api.cache.put(pageKey,new JSONObject().put("items",new JSONArray()),STATS_TTL-5000);
    }finally{pending.remove(pageKey);api.signalStats();}
   });
  }catch(RejectedExecutionException busy){pending.remove(pageKey);}
 }
 MovedParagraphs.Link route(String book,String chapter,String version,String dest,JSONArray paragraphs)throws java.io.IOException{
  CommentStore.Entry route=api.cache.get(key("thread",book,chapter,version,dest,""));
  // A phone can still hold a verified bubble after this process lost its page cache.
  if(route==null||route.stale)return moves.find(book,chapter,version,paragraphs).get(dest);
  if(!route.value.has("moved"))return null;
  MovedParagraphs.Link link=moves.find(book,chapter,version,paragraphs).get(dest);
  if(link==null||!link.key().equals(route.value.optString("moved")))throw new java.io.IOException("段评原文已变化或不唯一");
  return link;
 }
 JSONObject open(String book,String chapter,String version,String dest,String cursor,JSONArray paragraphs,MovedParagraphs.Link link)throws Exception{
  String k=movedKey(book,chapter,version,dest,cursor,link);
  CommentStore.Entry cached=api.cache.get(k,STATS_TTL);
  JSONObject page=cached!=null&&!cached.stale?cached.value:
    api.readPage(book,link.chapter(),link.version(),link.para(),cursor,paragraphs,link);
  if(page.optBoolean("rejected")||!sameParagraph(link.text(),page.optString("quote")))
   throw new java.io.IOException("无法确认跨章段评原文");
  if(cached==null||cached.stale)api.cache.put(k,page);
  page.remove("quote");
  return page;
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
     JSONArray paragraphs=mapping.getJSONArray("paragraph_meta");
     // A short page can prove a native match. Never cache it as the normal 20-item page.
     JSONObject page=api.readPage(book,chapter,version,id,"",paragraphs,null,2);
     if(page.optBoolean("more")){
      if(page.getJSONArray("items").length()>0&&page.optLong("total")==count
          &&id.equals(target(paragraphs,id,page.optString("quote")))){
       api.cache.put(k,new JSONObject().put("count",count).put("dest",id).put("visible",count));
       return;
      }
      page=api.readPage(book,chapter,version,id,"",paragraphs);
     }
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
    }finally{pending.remove(k);api.signalStats();}
   });
  }catch(RejectedExecutionException busy){pending.remove(k);}
 }
}
