package com.example.yuejie;

import android.app.Activity;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.os.Bundle;
import android.util.Log;
import org.json.*;
import java.util.*;

public final class LiveOfflineChecks extends Activity {
 static final String BOOK="7265259514775997492",TITLE="狂人日记";
 static void check(boolean ok,String what){if(!ok)throw new AssertionError(what);}
 public void onCreate(Bundle state){
  super.onCreate(state);
  SyncEngine.get(this).remote=(path,body)->{throw new java.io.IOException("isolated test");};
  String mode=getIntent().getStringExtra("mode");
  new Thread(()->{
   try(LocalLibrary lib=new LocalLibrary(this)){
    NovelApi api=new NovelApi(this,lib);
    if("openDownloaded".equals(mode)){
     check(getSystemService(ConnectivityManager.class).getActiveNetwork()==null,"start disconnected");
     String id=lib.directory(BOOK).getJSONObject(1).getString("id");
     check(OfflineStore.read(lib.getReadableDatabase(),BOOK,id)!=null,"offline copy required");
     startActivity(new Intent(this,ReaderActivity.class).putExtra("book_id",BOOK).putExtra("book_name",TITLE).putExtra("chapter_index",1));
    }else if("comments".equals(mode)||"saveForComments".equals(mode)){
     JSONArray dir=api.directory(BOOK,true);
     String id=dir.getJSONObject(1).getString("id");
     OfflineStore store=new OfflineStore(lib,BOOK);
     store.schedule(TITLE,dir,1,2);
     OfflineService.start(this,BOOK);
     while(OfflineService.jobs.containsKey(BOOK))Thread.sleep(300);
     check(OfflineStore.read(lib.getReadableDatabase(),BOOK,id)!=null,"chapter must be downloaded");
     lib.getWritableDatabase().delete("chapters",null,null);
     Log.i("DogLive","PASS comment fixture reads offline copy");
     if("saveForComments".equals(mode)){finish();return;}
     startActivity(new Intent(this,ReaderActivity.class).putExtra("book_id",BOOK).putExtra("book_name",TITLE).putExtra("chapter_index",1));
    }else if("prepare".equals(mode)){
     JSONArray dir=api.directory(BOOK,true);
     check(dir.length()==15,"directory count");
     api.chapter(BOOK,dir.getJSONObject(0).getString("id"));
     startActivity(new Intent(this,ReaderActivity.class).putExtra("book_id",BOOK).putExtra("book_name",TITLE));
    }else if("download".equals(mode)){
     JSONArray dir=api.directory(BOOK,true);
     check(dir.length()==15,"directory count");
     OfflineStore store=new OfflineStore(lib,BOOK);
     check(store.saved.isEmpty(),"need clean fixture");
     for(int i=0;i<dir.length();i++)check(!lib.hasChapter(BOOK,dir.getJSONObject(i).getString("id")),"cache must be empty");
     store.schedule(TITLE,dir,0,dir.length());
     OfflineService.start(this,BOOK);
     int prev=-1;
     while(OfflineService.jobs.containsKey(BOOK)){
      OfflineService.Job job=OfflineService.jobs.get(BOOK);
      if(job!=null&&prev!=job.done){prev=job.done;Log.i("DogLive","download "+prev+" / "+dir.length());}
      Thread.sleep(500);
     }
     store=new OfflineStore(lib,BOOK);
     check(store.saved.size()==dir.length()&&store.plan.isEmpty(),"incomplete "+store.saved.size()+" "+store.error);
     Log.i("DogLive","PASS download "+store.saved.size());
    }else{
     check(getSystemService(ConnectivityManager.class).getActiveNetwork()==null,"network must be disconnected");
     lib.getWritableDatabase().delete("chapters",null,null);
     JSONArray dir=api.directory(BOOK,false);
     check(dir.length()==15,"offline directory");
     api.chapterFetcher=(book,id)->{throw new AssertionError("remote fetch "+id);};
     int chars=0,images=0;
     Set<String> ids=new HashSet<>();
     for(int i=0;i<dir.length();i++){
      String id=dir.getJSONObject(i).getString("id");
      JSONObject data=api.chapter(BOOK,id);
      check(ids.add(id)&&OfflineService.valid(data,id),"invalid offline chapter "+i);
      chars+=data.getString("text").length();
      for(BodyImages.Image img:BodyImages.parse(data.getString("text"),data.optJSONArray("images")).values()){
       if(img.footnote())continue;
       ReaderImages.decode(OfflineStore.image(this,BOOK,img.url)).recycle();images++;
      }
     }
     Log.i("DogLive","PASS disconnected chapters="+ids.size()+" chars="+chars+" images="+images);
     startActivity(new Intent(this,ReaderActivity.class).putExtra("book_id",BOOK).putExtra("book_name",TITLE)
       .putExtra("chapter_index",getIntent().getIntExtra("index",0)));
    }
    finish();
   }catch(Throwable t){Log.e("DogLive","FAILED",t);finish();}
  }).start();
 }
}
