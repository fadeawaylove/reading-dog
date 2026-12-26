package com.example.yuejie;

import android.app.*;
import android.content.*;
import android.os.*;
import org.json.*;
import java.util.concurrent.*;

/** Read an uncached chapter on the private service. Only use a fresh disposable emulator.
 * Sync transport stays disabled until instrumentation exits. Clear app data after each run. */
public final class ColdOpenChecks extends Instrumentation {
 String BOOK="7383244104223689790", CHAPTER="7383333629616718398";
 final CountDownLatch loaded=new CountDownLatch(1);
 volatile long start,body,first,counts,complete;
 volatile int firstSize;
 ReaderSurface.Frame page;
 int anchor;
 public void onCreate(Bundle args){super.onCreate(args);BOOK=args.getString("book",BOOK);CHAPTER=args.getString("id",CHAPTER);start();}
 long elapsed(){return SystemClock.elapsedRealtime()-start;}
 @Override public void callActivityOnCreate(Activity activity,Bundle state){
  super.callActivityOnCreate(activity,state);
  if(!(activity instanceof ReaderActivity))return;
  ReaderActivity reader=(ReaderActivity)activity;
  ReaderActivity.ChapterSource source=reader.source;
  reader.source=new ReaderActivity.ChapterSource(){
   public JSONObject fetch(String book,String id)throws Exception{return source.fetch(book,id);}
   public JSONObject entry(String book,String id)throws Exception{
    JSONObject value=source.entry(book,id);
    if(CHAPTER.equals(id))body=elapsed();
    return value;
   }
  };
  reader.surface.getViewTreeObserver().addOnDrawListener(()->{
   ReaderSurface.Frame frame=reader.surface.frame;
   if(reader.busy||frame==null||!CHAPTER.equals(frame.id))return;
   if(first==0){first=elapsed();page=frame;anchor=reader.anchor;}
   if(reader.comments.current==null)return;
   if(counts==0)for(ReaderPaginator.Fragment part:frame.layout.pages.get(frame.pageIndex).fragments){
    android.graphics.RectF rect=frame.layout.commentBubble(part);
    if(rect!=null&&reader.surface.hitComment(rect.centerX(),rect.centerY())==part.paragraphStart){
     firstSize=reader.comments.counts.size();counts=elapsed();break;
    }
   }
   if(complete==0&&!reader.comments.current.partial&&counts!=0){complete=elapsed();loaded.countDown();}
  });
 }
 public void onStart(){
  Bundle result=new Bundle();
  try{
   Context context=getTargetContext();
   if(!Build.MODEL.contains("sdk"))throw new AssertionError("emulator only");
   SyncEngine.get(context).remote=(path,data)->{throw new java.io.IOException("isolated test");};
   try(LocalLibrary library=new LocalLibrary(context);CommentStore cache=new CommentStore(context)){
    if(!library.books(false).isEmpty()||library.chapter(BOOK,CHAPTER)!=null
        ||LibrarySync.pending(library.getReadableDatabase()).length()!=0
        ||cache.get(ParagraphCommentApi.key("mapping",BOOK,CHAPTER,"","",""))!=null)
     throw new AssertionError("requires empty test data");
    library.directory(BOOK,new JSONArray().put(new JSONObject().put("id",CHAPTER).put("title","冷开验证")));
   }
   context.getSharedPreferences("ReaderActivity",0).edit().putBoolean("paragraph_comments",true)
       .putBoolean("comment_content_prefetch",false).commit();
   Intent open=new Intent(context,ReaderActivity.class).putExtra("book_id",BOOK)
       .putExtra("chapter_index",0).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
   start=SystemClock.elapsedRealtime();
   ReaderActivity reader=(ReaderActivity)startActivitySync(open);
   // A final batch may confirm the exact same visible set and require no new draw.
   for(int i=0;i<480&&complete==0;i++){
    if(loaded.await(25,TimeUnit.MILLISECONDS))break;
    if(counts!=0)runOnMainSync(()->{
     if(complete==0&&reader.comments.current!=null&&!reader.comments.current.partial)complete=elapsed();
    });
   }
   waitForIdleSync();
   String timings="ms body="+body+" draw="+first+" counts="+counts;
   ReaderSurface.Frame resultPage=reader.surface.frame;
   timings+=" sameFrame="+(page==resultPage)+" sameLayout="+(page!=null&&page.layout==resultPage.layout)
       +" chapters="+(page==null?0:page.totalChapters)+"->"+(resultPage==null?0:resultPage.totalChapters)
       +" sameAnchor="+(reader.anchor==anchor);
   if(body<=0||first<body||counts<first||page==null||resultPage==null||page.layout!=resultPage.layout
       ||!page.id.equals(resultPage.id)||page.pageIndex!=resultPage.pageIndex||reader.anchor!=anchor
       ||reader.comments.current==null||!reader.comments.current.matches(reader.chapter))
    throw new AssertionError(timings+" invalid or missing confirmed result");
   java.util.ArrayList<Long> labels=new java.util.ArrayList<>();
   for(ReaderPaginator.Fragment part:resultPage.layout.pages.get(0).fragments){
    if(resultPage.layout.commentBubble(part)!=null)labels.add(reader.comments.counts.get(part.paragraphStart));
   }
   timings+=" firstSize="+firstSize+" complete="+complete+" page="+labels+" p63="+reader.comments.current.stats.optLong("62");
   if(complete==0||reader.comments.current.partial)throw new AssertionError("incomplete "+timings+" matched="+reader.comments.counts.size());
   ParagraphSnapshot saved=ParagraphSnapshot.cached(reader.comments.api,BOOK,reader.chapter);
   if(saved==null||!saved.counts.equals(reader.comments.counts))throw new AssertionError("incomplete disk cache");
   java.util.Set<Integer> slots=new java.util.HashSet<>();
   for(ReaderPaginator.Page part:resultPage.layout.pages)for(ReaderPaginator.Fragment f:part.fragments){
    if(saved.counts.containsKey(f.paragraphStart)&&resultPage.layout.commentBubble(f)!=null)
     if(!slots.add(f.paragraphStart))throw new AssertionError("duplicated bubble");
   }
   if(!slots.equals(saved.counts.keySet()))throw new AssertionError("missing bubble slot "+slots.size());
   timings+=" slots="+slots.size();
   if(CHAPTER.equals("6982735801973113351")){
    JSONObject p=saved.metadata.getJSONArray("paragraph_meta").getJSONObject(62);
    if(!"62".equals(p.getString("id"))||!slots.contains(p.getInt("start")))throw new AssertionError("missing p63");
    JSONObject detail=reader.comments.api.comments(BOOK,CHAPTER,saved.metadata.getString("item_version"),"62","",p.getString("text"));
    if(detail.getJSONArray("items").length()==0)throw new AssertionError("empty p63");
    timings+=" detail="+detail.getLong("total");
   }
   result.putString("stream","PASS live cold "+timings+" matched paragraphs="+reader.comments.counts.size());
   runOnMainSync(reader::finish);
   finish(0,result);
  }catch(Throwable e){
   result.putString("stream","FAIL "+android.util.Log.getStackTraceString(e));finish(1,result);
  }
 }
}
