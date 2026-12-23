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
 final ExecutorService worker=Executors.newSingleThreadExecutor();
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
    update(library,id,manual||force,manual,token);
    success=true;
    if(!manual&&!force&&token==generation)scan(library,id,token);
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
 // Persist the last observed catalogue so revisions while offline are detected too.
 // Unknown legacy copies get their first authoritative body on entry, never in bulk.
 void scan(LocalLibrary library,String current,int token)throws Exception{
  SharedPreferences prefs=context.getSharedPreferences("chapter_revisions",0);
  JSONObject prior=new JSONObject(prefs.getString(book,"{}"));
  JSONObject next=new JSONObject();
  List<String> changed=new ArrayList<>();
  int failures=0;
  try(Cursor c=library.getReadableDatabase().rawQuery(
      "SELECT chapter FROM offline_chapters WHERE book=? UNION SELECT chapter FROM chapters WHERE book=?",new String[]{book,book})){
   while(c.moveToNext()){
    String id=c.getString(0),old=prior.optString(id),now=versions.optString(id);
    if(!id.equals(current)&&!old.isEmpty()&&!old.equals(now)&&!now.isEmpty()){
     changed.add(id);next.put(id,old);
    }else next.put(id,now.isEmpty()?old:now);
   }
  }
  try{
   for(String id:changed){
    if(token!=generation)break;
    try{update(library,id,false,false,token);}
    catch(Exception failed){
     if(token!=generation)break;
     if(++failures>=3||!connected.getAsBoolean())throw failed;
     Thread.sleep(2000);
     continue;
    }
    if(token!=generation)break;
    next.put(id,versions.optString(id));
    Thread.sleep(500);
   }
   if(failures>0)throw new IOException("部分章节待重试");
  }finally{prefs.edit().putString(book,next.toString()).apply();}
 }
 void update(LocalLibrary library,String id,boolean force,boolean manual,int token)throws Exception{
  JSONObject old=library.chapter(book,id);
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
     body=remote.load("/api/v1/chapters/revision",new JSONObject().put("book",book).put("chapter",id).put("manual",force));
    }
    if(!OfflineService.valid(body,id)||body.optString("item_version").isEmpty())throw new IOException("章节校验失败");
    if(token!=generation)return;
    if(!replace(library,book,id,old,body))throw new IOException("本地章节已变化");
    if(versions!=null)versions.put(id,body.getString("item_version"));
    if(body.optBoolean("paragraph_mapping"))comments.put(key,body);
    else comments.remove(key);
   }
  }
  JSONObject fresh=body;
  reader.handler.post(()->{
   if(reader.destroyed)return;
   if(force&&token==generation&&reader.chapter!=null&&id.equals(reader.chapter.optString("id"))
       &&reader.chapter.optString("text").equals(fresh.optString("text"))&&reader.comments.layer==null)reader.comments.retry();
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
    if(offline)db.execSQL("UPDATE offline_chapters SET json=? WHERE book=? AND chapter=?",new Object[]{body.toString(),book,id});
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
   for(int pos:new ArrayList<>(a.chapters.keySet())){
    JSONObject prev=a.chapters.get(pos);
    if(prev==null||!id.equals(prev.optString("id")))continue;
    boolean sameText=prev.optString("text").equals(fresh.optString("text"));
    boolean sameLayout=sameText&&prev.optString("title").equals(fresh.optString("title"))
        &&prev.optString("images").equals(fresh.optString("images"));
    if(sameLayout&&prev.optString("item_version").equals(fresh.optString("item_version")))continue;
    if(sameLayout&&pos==a.index){
     a.chapter=fresh;a.chapters.put(pos,fresh);
     if(a.settings.comments&&!a.comments.version.equals(fresh.optString("item_version")))a.comments.retry();
     continue;
    }
    a.comments.snapshots.remove(id);a.comments.chapterCounts.remove(id);
    a.bookPages=null;a.pageIndexKey="";a.pageIndexToken++;
    if(pos!=a.index){
     a.chapters.put(pos,fresh);a.layouts.remove(pos);a.prepare(pos);a.surface.warmPages();
    }else{
     a.comments.pause();
     a.comments.attached="";
     a.finishOpen(pos,a.anchor,fresh,a.loadToken,true);
     if(!waiting.isEmpty())a.handler.postDelayed(retryApply,300);
     return;
    }
   }
  }
 }
}
