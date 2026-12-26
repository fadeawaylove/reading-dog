package com.example.yuejie;
import android.content.*;import org.json.*;import java.io.*;
/** Paragraph comments are fetched from the self-hosted backend. */
final class ParagraphCommentApi {
 interface Remote{
  Object call(String method,JSONObject body)throws Exception;
  default void stream(JSONObject body,BackendClient.BubbleCall active,
     java.util.function.Consumer<JSONObject> receive)throws Exception{
   receive.accept((JSONObject)call("comments/confirmed",body));
  }
 }
 Remote remote;final Context context;final LocalLibrary library;final CommentStore cache;
 ParagraphCommentApi(Context c,LocalLibrary l){context=c.getApplicationContext();library=l;cache=new CommentStore(c);remote=new Remote(){
  public Object call(String method,JSONObject body)throws Exception{
   String path="/api/v1/comments/"+(method.startsWith("comments/")?method.substring(9):method);
   return BackendClient.request(context,path,body);
  }
  public void stream(JSONObject body,BackendClient.BubbleCall active,
      java.util.function.Consumer<JSONObject> receive)throws Exception{
   BackendClient.bubbles(context,body,active,receive);
  }
 };}
 ParagraphCommentApi(Context c,LocalLibrary l,NovelApi.Transport ignored){this(c,l);}
 static String key(String kind,String book,String chapter,String version,String para,String cursor){return (kind.equals("page")?"page-v2":kind.equals("stats")?"stats-v3":kind)+":"+book+":"+chapter+":"+version+":"+para+":"+cursor;}
 static String secure(String url){return url;}
 static boolean sameParagraph(String left,String right){return withoutTerminators(left).equals(withoutTerminators(right));}
 static String withoutTerminators(String text){int end=text.length();while(end>0&&(text.charAt(end-1)=='\n'||text.charAt(end-1)=='\r'))end--;return text.substring(0,end);}
 JSONObject metadata(String book,String chapter)throws Exception{return metadata(book,chapter,()->true);}
 JSONObject metadata(String book,String chapter,java.util.function.BooleanSupplier active)throws Exception{
   if(!active.getAsBoolean())throw new IOException("Cancelled");JSONObject existing=library.chapter(book,chapter);if(existing==null)throw new IOException("正文尚未加载");
   if(chapter.equals(existing.optString("id"))&&existing.optBoolean("paragraph_mapping")
       &&!existing.optString("item_version").isEmpty()&&existing.optJSONArray("paragraph_meta")!=null
       &&existing.optString("item_version").equals(existing.optString("entry_mapping_version"))){
    cache.put(key("mapping",book,chapter,"","",""),existing);
    return existing;
   }
   CommentStore.Entry cached=cache.get(key("mapping",book,chapter,"","",""));if(cached!=null&&!cached.stale&&(existing.optString("item_version").isEmpty()||existing.optString("item_version").equals(cached.value.optString("item_version")))&&cached.value.optString("text").equals(existing.optString("text")))return cached.value;
   JSONObject fresh=(JSONObject)remote.call("comments/metadata",new JSONObject().put("book",book).put("chapter",chapter));if(!active.getAsBoolean())throw new IOException("Cancelled");if(!existing.optString("text").equals(fresh.optString("text")))throw new IOException("正文已更新，请重新打开章节后查看段评");cache.put(key("mapping",book,chapter,"","",""),fresh);return fresh;
 }
 static final class Stats {
  final JSONObject counts;final boolean verifying;
  Stats(JSONObject counts,boolean verifying){this.counts=counts;this.verifying=verifying;}
 }
 JSONObject stats(String book,String chapter,String version)throws Exception{
  return readStats(book,chapter,version,()->true).counts;
 }
 Stats readStats(String book,String chapter,String version,java.util.function.BooleanSupplier active)throws Exception{
  JSONObject response=(JSONObject)remote.call("comments/confirmed",new JSONObject().put("book",book)
      .put("chapter",chapter).put("version",version).put("include_verification",true));
  // Older servers return just the numeric paragraph IDs. Only counts belong in the offline cache.
  boolean wrapped=response.has("counts");
  JSONObject counts=wrapped?response.getJSONObject("counts"):response;
  if(active.getAsBoolean()&&!(wrapped&&(response.optBoolean("verifying")||response.optBoolean("partial"))))cache.put(key("stats",book,chapter,version,"",""),counts);
  return new Stats(counts,wrapped&&response.optBoolean("verifying"));
 }
 void streamStats(String book,JSONObject meta,int offset,BackendClient.BubbleCall active,ParagraphSnapshot previous,
     java.util.function.Consumer<ParagraphSnapshot> receive)throws Exception{
  String chapter=meta.getString("id"),version=meta.getString("item_version");
  JSONObject request=new JSONObject().put("book",book).put("chapter",chapter).put("version",version)
      .put("stream",true).put("include_verification",true).put("offset",offset).put("idle_ms",BubbleWindow.IDLE_MS);
  // Reconnection may replay a smaller prefix. Never drop an already displayed slot
  // or write a regressed result to the complete cache.
  java.util.Set<Integer> shown=new java.util.HashSet<>();
  if(previous!=null)shown.addAll(previous.counts.keySet());
  remote.stream(request,active,response->{
   if(!active.getAsBoolean()||response.optBoolean("verifying"))return;
   JSONObject counts=response.has("counts")?response.optJSONObject("counts"):response;
   if(counts==null)return;
   boolean partial=response.optBoolean("partial");
   ParagraphSnapshot next=new ParagraphSnapshot(meta,counts,System.currentTimeMillis(),partial);
   if(!active.getAsBoolean()||!next.counts.keySet().containsAll(shown))return;
   if(partial&&shown.size()==next.counts.size())return;
   shown.addAll(next.counts.keySet());
   if(!partial)try{cache.put(key("stats",book,chapter,version,"",""),counts);}
   catch(Exception ignored){/* A disk error must not hide an already verified screen. */}
   receive.accept(next);
  });
 }
 JSONObject comments(String book,String chapter,String version,String para,String cursor,String expected)throws Exception{JSONObject out=(JSONObject)remote.call("comments/page",new JSONObject().put("book",book).put("chapter",chapter).put("version",version).put("paragraph",para).put("cursor",cursor).put("expected",expected));cache.put(key("page",book,chapter,version,para,cursor),out);return out;}
}
