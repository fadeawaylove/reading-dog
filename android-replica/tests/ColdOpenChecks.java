package com.example.yuejie;

import android.app.*;
import android.content.*;
import android.os.*;
import org.json.*;
import java.util.concurrent.*;

/** Read an uncached chapter on the private service. Only use a fresh disposable emulator.
 * Sync transport stays disabled until instrumentation exits. Clear app data after each run. */
public final class ColdOpenChecks extends Instrumentation {
 static final String BOOK="7383244104223689790", CHAPTER="7383333629616718398";
 final CountDownLatch loaded=new CountDownLatch(1);
 volatile long start,body,first,counts;
 ReaderSurface.Frame page;
 int anchor;
 public void onCreate(Bundle args){super.onCreate(args);start();}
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
   if(counts==0&&!reader.surface.pages[1].counts.isEmpty()){
    counts=elapsed();loaded.countDown();
   }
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
   loaded.await(20,TimeUnit.SECONDS);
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
   result.putString("stream","PASS live cold "+timings+" matched paragraphs="+reader.comments.counts.size());
   runOnMainSync(reader::finish);
   finish(0,result);
  }catch(Throwable e){
   result.putString("stream","FAIL "+android.util.Log.getStackTraceString(e));finish(1,result);
  }
 }
}
