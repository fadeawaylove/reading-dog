package com.example.yuejie;

import android.content.*;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.SystemClock;
import android.widget.Toast;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

/** One background lane per open book. Never waits on the UI or writes a reading event. */
final class ChapterRevisions {
 interface Remote { JSONObject load(String path,JSONObject body)throws Exception; }
 final ReaderActivity reader;
 final Context context;
 final String book;
 final ScheduledExecutorService worker=Executors.newSingleThreadScheduledExecutor();
 long nextDownload;
 final Set<String> failedDownloads=new HashSet<>();
 Remote remote;
 java.util.function.BooleanSupplier connected;
 volatile int generation;
 String watching="";
 long lastCheck;
 JSONObject versions;
 long fetched;
 final Runnable poll=()->check(false,false);
 final Map<String,JSONObject> waiting=new HashMap<>();

 ChapterRevisions(ReaderActivity a){
  reader=a;book=a.bookId;context=a.getApplicationContext();
  connected=()->SyncEngine.online(context);
  remote=(path,body)->BackendClient.request(context,path,body);
 }
 void pause(){
  generation++;watching="";reader.handler.removeCallbacks(retryApply);
  reader.handler.removeCallbacks(poll);
 }
 void close(){pause();worker.shutdownNow();}
 void enter(){
  if(reader.chapter==null||!reader.foreground)return;
  if(!watching.equals(reader.chapter.optString("id")))check(false,false);
 }
 void mismatch(String id){
  if(reader.chapter==null||!id.equals(reader.chapter.optString("id")))return;
  if(id.equals(watching)&&SystemClock.elapsedRealtime()-lastCheck<5000)return;
  check(false,true);
 }
 void check(boolean manual,boolean force){
  if(reader.destroyed||!reader.foreground||reader.chapter==null)return;
  String id=reader.chapter.optString("id");
  watching=id;lastCheck=SystemClock.elapsedRealtime();
  int token=++generation;
  reader.handler.removeCallbacks(poll);
  worker.execute(()->{
   if(token!=generation)return;
   boolean success=false;
   try(LocalLibrary library=new LocalLibrary(context)){
    if(!connected.getAsBoolean()&&!manual)return;
    if(!force&&!manual&&(versions==null||SystemClock.elapsedRealtime()-fetched>=120000)){
     versions=remote.load("/api/v1/books/"+book+"/versions",null);
     fetched=SystemClock.elapsedRealtime();
    }
    if(token!=generation)return;
    try{
     update(library,id,manual||force,manual,token,false);
     success=true;
    }finally{
     // A broken current chapter must not block the rest of the book.
     if(token==generation&&versions!=null)scan(library,id,token,success);
    }
   }catch(Exception ignored){success=false;}
   finally{
    boolean ok=success;
    reader.handler.post(()->{
     if(token!=generation)return;
     if(manual)Toast.makeText(reader,ok?"已核对最新正文":"刷新失败，已保留原正文",Toast.LENGTH_SHORT).show();
     reader.handler.postDelayed(poll,ok?120000:30000);
    });
   }
  });
 }
 // v0.44 catalogue observations do not certify the corresponding offline bodies.
 // A NULL verified_version survives interruptions until we check that exact row.
 void scan(LocalLibrary library,String current,int token,boolean currentOk)throws Exception{
  SharedPreferences prefs=context.getSharedPreferences("chapter_revisions",0);
  JSONObject prior=new JSONObject(prefs.getString(book,"{}")),next=new JSONObject();
  ArrayDeque<String> cached=new ArrayDeque<>(),downloads=new ArrayDeque<>();
  SQLiteDatabase db=library.getReadableDatabase();
  try(Cursor c=db.rawQuery("SELECT chapter FROM chapters WHERE book=?",new String[]{book})){
   while(c.moveToNext()){
    String id=c.getString(0),old=prior.optString(id),now=versions.optString(id);
    boolean changed=!old.isEmpty()&&!now.isEmpty()&&!old.equals(now);
    if(changed&&!id.equals(current))cached.add(id);
    next.put(id,now.isEmpty()||changed&&(!id.equals(current)||!currentOk)?old:now);
   }
  }
  // Don't let a run of unavailable chapters monopolize each periodic check.
  ArrayDeque<String> retries=new ArrayDeque<>();
  try(Cursor c=db.rawQuery("SELECT chapter,verified_version FROM offline_chapters WHERE book=? ORDER BY chapter",new String[]{book})){
   while(c.moveToNext()){
    String id=c.getString(0),now=versions.optString(id);
    if(!current.equals(id)&&!now.isEmpty()&&!now.equals(c.getString(1)))
     (failedDownloads.contains(id)?retries:downloads).add(id);
   }
  }
  downloads.addAll(retries);
  if(!prior.toString().equals(next.toString()))prefs.edit().putString(book,next.toString()).apply();
  class Batch implements Runnable {
   int failures;
   void schedule(long delay){
    if(token==generation&&!worker.isShutdown())worker.schedule(this,delay,TimeUnit.MILLISECONDS);
   }
   public void run(){
    if(token!=generation||!connected.getAsBoolean())return;
    boolean offline=cached.isEmpty();
    if(offline&&downloads.isEmpty())return;
    if(NetworkWork.readingRequests.get()>0){schedule(300);return;}
    if(!OfflineService.jobs.isEmpty()){schedule(2000);return;}
    long delay=nextDownload-SystemClock.elapsedRealtime();
    if(offline&&delay>0){schedule(delay);return;}
    String id=(offline?downloads:cached).remove();
    try(LocalLibrary local=new LocalLibrary(context)){
     update(local,id,false,false,token,offline);
     if(token!=generation)return;
     if(offline)failedDownloads.remove(id);
     else{
      next.put(id,versions.optString(id));
      prefs.edit().putString(book,next.toString()).apply();
     }
     failures=0;
    }catch(Exception failed){
     // Keep its old version for the next pass and let other chapters proceed.
     if(offline)failedDownloads.add(id);
     failures++;
    }
    if(cached.isEmpty()&&downloads.isEmpty())return;
    schedule(failures>=3?30000:failures>0?2000:cached.isEmpty()?0:500);
   }
  }
  if(!cached.isEmpty()||!downloads.isEmpty())new Batch().schedule(cached.isEmpty()?1000:0);
 }
 void update(LocalLibrary library,String id,boolean force,boolean manual,int token,boolean offlineOnly)throws Exception{
  SQLiteDatabase db=library.getWritableDatabase();
  JSONObject old=offlineOnly?OfflineStore.read(db,book,id):library.chapter(book,id);
  if(old==null){if(manual)throw new IOException("本地章节已移除");return;}
  String expected=versions==null?"":versions.optString(id);
  JSONObject body=old;
  if(force||expected.isEmpty()||!expected.equals(old.optString("item_version"))){
   String key=ParagraphCommentApi.key("mapping",book,id,"","","");
   try(CommentStore comments=new CommentStore(context)){
    CommentStore.Entry cached=comments.get(key);
    if(!force&&!expected.isEmpty()&&cached!=null&&!old.optString("text").contains("\ufffc")&&expected.equals(cached.value.optString("item_version"))
        &&old.optString("text").equals(cached.value.optString("text"))){
     body=new JSONObject(old.toString()).put("item_version",expected);
    }else{
     try{
      body=remote.load("/api/v1/chapters/revision",new JSONObject().put("book",book).put("chapter",id).put("manual",force));
     }finally{if(offlineOnly)nextDownload=SystemClock.elapsedRealtime()+2000;}
    }
    if(!OfflineService.valid(body,id)||body.optString("item_version").isEmpty())throw new IOException("章节校验失败");
    if(token!=generation)return;
    if(!replace(library,book,id,old,body))throw new IOException("本地章节已变化");
    if(versions!=null)versions.put(id,body.getString("item_version"));
    if(!offlineOnly||cached!=null){
     if(body.optBoolean("paragraph_mapping"))comments.put(key,body);
     else comments.remove(key);
    }
   }
  }else{
   // Already stamped by v0.44. Backfill the index without fetching or rewriting the body.
   db.execSQL("UPDATE offline_chapters SET verified_version=? WHERE book=? AND chapter=? AND verified_version IS NULL AND json=?",
     new Object[]{expected,book,id,old.toString()});
   if(offlineOnly)return;
  }
  JSONObject fresh=body;
  reader.handler.post(()->{
   if(reader.destroyed)return;
   if(offlineOnly){
    boolean loaded=false;
    for(JSONObject chapter:reader.chapters.values())if(chapter!=null&&id.equals(chapter.optString("id"))){loaded=true;break;}
    if(!loaded)return;
   }
   if(manual)requested.add(id);
   waiting.put(id,fresh);
   apply();
  });
 }
 static boolean replace(LocalLibrary library,String book,String id,JSONObject old,JSONObject body)throws Exception{
  if(!OfflineService.valid(body,id)||body.optString("item_version").isEmpty())throw new IOException("章节无效");
  SQLiteDatabase db=library.getWritableDatabase();
  boolean offline=OfflineStore.read(db,book,id)!=null;
  if(offline){
   for(BodyImages.Image image:BodyImages.parse(body.optString("text"),body.optJSONArray("images")).values())
    if(!image.footnote())OfflineService.saveImage(library.context,book,image.url,()->OfflineStore.read(db,book,id)!=null);
  }
  synchronized(library){
   db.beginTransaction();
   try{
    JSONObject saved=OfflineStore.read(db,book,id);
    if(offline!=(saved!=null))return false;
    JSONObject now=offline?saved:library.chapter(book,id);
    if(now==null||!now.toString().equals(old.toString()))return false;
    JSONObject progress=library.progress(book);
    if(progress!=null&&id.equals(progress.optString("chapter"))){
     int at=progress.optInt("offset");
     int mapped=translate(old.optString("text"),body.optString("text"),displayOffset(old,at));
     if(mapped!=at)body.put("anchor_from",at).put("anchor_to",mapped);
    }
    if(offline)db.execSQL("UPDATE offline_chapters SET json=?,verified_version=? WHERE book=? AND chapter=?",new Object[]{body.toString(),body.getString("item_version"),book,id});
    else library.chapter(book,id,body);
    db.setTransactionSuccessful();
    return true;
   }finally{db.endTransaction();}
  }
 }
 static int displayOffset(JSONObject body,int logical){
  return body.has("anchor_from")&&body.optInt("anchor_from")==logical?body.optInt("anchor_to"):logical;
 }
 static int translate(String before,String after,int at){
  if(at<=0||before.equals(after))return at;
  int point=Math.min(before.length(),at);
  for(int radius:new int[]{40,20,10}){
   int start=Math.max(0,point-radius),end=Math.min(before.length(),point+radius);
   if(end-start<8)continue;
   String piece=before.substring(start,end);
   int found=after.indexOf(piece);
   if(found>=0&&found==after.lastIndexOf(piece))return found+point-start;
  }
  return Math.min(at,Math.max(0,after.length()-1));
 }
 // The on-screen edition is immutable until the reader leaves it or asks for a refresh.
 JSONObject deferred;
 final Set<String> requested=new HashSet<>();
 int savedOffset(JSONObject shown,int logical){
  if(deferred==null||!deferred.optString("id").equals(shown.optString("id")))return logical;
  return translate(shown.optString("text"),deferred.optString("text"),displayOffset(shown,logical));
 }
 void leaveIfNeeded(){
  if(deferred==null||reader.chapter==null)return;
  String id=deferred.optString("id");
  if(id.equals(reader.chapter.optString("id"))){
   if(ReaderActivity.sameEdition(reader.chapter,deferred))deferred=null;
   return;
  }
  for(int pos:new ArrayList<>(reader.chapters.keySet())){
   JSONObject old=reader.chapters.get(pos);
   if(old!=null&&id.equals(old.optString("id"))){
    reader.layouts.remove(pos);reader.chapters.remove(pos);
   }
  }
  reader.comments.forget(id);
  deferred=null;
 }
 final Runnable retryApply=this::apply;
 void apply(){
  ReaderActivity a=reader;
  a.handler.removeCallbacks(retryApply);
  if(a.destroyed||!a.foreground||waiting.isEmpty()||a.chapter==null)return;
  if(a.busy||a.menuVisible||a.surface.animating()||a.surface.dragging||a.comments.layer!=null||a.bodyPreview!=null){
   a.handler.postDelayed(retryApply,300);return;
  }
  for(String id:new ArrayList<>(waiting.keySet())){
   JSONObject fresh=waiting.remove(id);
   boolean explicit=requested.remove(id);
   for(int pos:new ArrayList<>(a.chapters.keySet())){
    JSONObject prev=a.chapters.get(pos);
    if(prev==null||!id.equals(prev.optString("id")))continue;
    boolean sameText=prev.optString("text").equals(fresh.optString("text"));
    boolean sameLayout=sameText&&prev.optString("title").equals(fresh.optString("title"))
        &&prev.optString("images").equals(fresh.optString("images"));
    if(sameLayout&&prev.optString("item_version").equals(fresh.optString("item_version")))continue;
    if(sameLayout&&pos==a.index&&prev.optString("item_version").isEmpty()
        &&(a.comments.current==null||a.comments.current.matches(fresh))&&!a.comments.mappingStale){
     a.chapter=fresh;a.chapters.put(pos,fresh);
     if(a.settings.comments)a.comments.session.remember(fresh,a.comments.current,a.comments.reserved(prev));
     continue;
    }
    if(pos==a.index&&!explicit){
     deferred=fresh;
     a.comments.mappingStale=true;
     a.comments.stopWarm();
     a.comments.forget(id);
     continue;
    }
    a.neighborGeneration++;
    a.comments.forget(id);
    a.bookPages=null;a.pageIndexKey="";a.pageIndexToken++;
    if(pos!=a.index){
     a.chapters.put(pos,fresh);a.layouts.remove(pos);a.prepare(pos);a.surface.warmPages();
    }else{
     deferred=null;
     a.comments.pause();
     a.layoutEntry(pos,a.anchor,fresh,true,null);
     if(!waiting.isEmpty())a.handler.postDelayed(retryApply,300);
     return;
    }
   }
  }
 }
}
