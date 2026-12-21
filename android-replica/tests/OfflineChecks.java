package com.example.yuejie;

import android.app.Activity;
import android.content.Intent;
import android.database.sqlite.SQLiteDatabase;
import android.os.Bundle;
import android.util.Log;
import org.json.*;

public final class OfflineChecks extends Activity {
 static void check(boolean ok,String what){if(!ok)throw new AssertionError(what);}
 static JSONObject chapter(int i)throws Exception{
  return new JSONObject().put("id",""+i).put("title","第 "+i+" 章　渡口来信")
    .put("text","雨停在傍晚。最后一班渡船靠岸时，沈青刚好走到石阶的尽头。\n河面浮着一层薄雾，远处亮起几盏渔灯。她把伞收好，伸手去接船夫递来的那封信。\n离线测试章节 "+i);
 }
 public void onCreate(Bundle state){
  super.onCreate(state);
  new Thread(()->{
   try{
    if("seed".equals(getIntent().getStringExtra("mode"))){
     try(LocalLibrary old=new LocalLibrary(this)){
      SQLiteDatabase db=old.getWritableDatabase();
      old.chapter("802","1",chapter(1));
      db.execSQL("DROP TABLE offline_tasks");db.execSQL("DROP TABLE offline_chapters");db.setVersion(4);
     }
    }
    try(LocalLibrary lib=new LocalLibrary(this)){
    SQLiteDatabase db=lib.getWritableDatabase();
    String mode=getIntent().getStringExtra("mode");
    if("seed".equals(mode)){
     check(db.getVersion()==5&&lib.hasChapter("802","1"),"migration preserves cached chapters");
     lib.chapter("801","1",chapter(1));
     db.execSQL("UPDATE chapters SET bytes=?,used=1",new Object[]{LocalLibrary.CACHE_LIMIT-500});
     lib.chapter("801","2",chapter(2));
     check(lib.hasChapter("801","1")&&lib.hasChapter("802","1"),"combined > 50 MiB");
     db.execSQL("UPDATE chapters SET bytes=? WHERE book='801' AND chapter='1'",new Object[]{LocalLibrary.CACHE_LIMIT});
     lib.chapter("801","3",chapter(3));
     check(!lib.hasChapter("801","1")&&lib.hasChapter("802","1")&&lib.hasChapter("801","2"),"evict only oldest of A");
     db.delete("chapters",null,null);
     JSONArray dir=new JSONArray();
     for(int i=1;i<=86;i++){
      dir.put(new JSONObject().put("id",""+i).put("title","第 "+i+" 章"));
      lib.chapter("123",""+i,chapter(i));
     }
     lib.directory("123",dir);lib.progress("123","8",0,7,86,"第 8 章");
     lib.toggleBookmark("123","8",0,"书签");
     OfflineStore store=new OfflineStore(lib,"123");
     store.schedule("长街灯火",dir,7,57);

     OfflineService.Job job=new OfflineService.Job("123");
     OfflineService.jobs.put("123",job);
     OfflineService.pause("123");
     OfflineService.runJob(job,lib,new NovelApi(this,lib),()->{});
     check(new OfflineStore(lib,"123").saved.isEmpty(),"paused");
     db.delete("chapters","book=? AND chapter IN ('8','9')",new String[]{"123"});
     NovelApi api=new NovelApi(this,lib);
     api.chapterFetcher=(book,id)->{
      if(id.equals("9"))OfflineService.pause(book);
      return chapter(Integer.parseInt(id));
     };
     OfflineService.jobs.put("123",job);
     OfflineService.runJob(job,lib,api,()->{});
     check(!lib.hasChapter("123","9"),"late response ignored");
     check(new OfflineStore(lib,"123").done==1,"resume count");
     OfflineService.Job resume=new OfflineService.Job("123");
     OfflineService.jobs.put("123",resume);
     api.chapterFetcher=(book,id)->{
      check(id.equals("9"),"only missing response fetched");return chapter(9);
     };
     OfflineService.runJob(resume,lib,api,()->{});
     OfflineService.pause("123");
     check(new OfflineStore(lib,"123").saved.size()==50,"resumed without duplicate downloads");
     store.delete(this);
     check(lib.bookmark("123","8",0)&&lib.progress("123")!=null,"retained bookmark and progress");
     for(int i=8;i<=57;i++)lib.chapter("123",""+i,chapter(i));
    }else if("restart".equals(mode)){
     db.delete("chapters",null,null);
     OfflineStore store=new OfflineStore(lib,"123");
     check(store.saved.size()==86&&store.plan.isEmpty(),"completed full book");
     for(int i=1;i<=86;i++)check(new NovelApi(this,lib).chapter("123",""+i).getString("id").equals(""+i),"offline "+i);
     JSONArray dir=lib.directory("123");dir.put(new JSONObject().put("id","87").put("title","第 87 章"));
     lib.directory("123",dir);
    }else if("retry".equals(mode)){
     OfflineStore store=new OfflineStore(lib,"123");
     check(store.error!=null&&store.done==86&&store.plan.size()==87,"only new chapter missing");
     lib.chapter("123","87",chapter(87));
    }else if("verify".equals(mode)){
     OfflineStore store=new OfflineStore(lib,"123");
     check(store.saved.size()==87&&store.plan.isEmpty()&&lib.hasChapter("123","87"),"incremental");
    }else if("deleted".equals(mode)){
     OfflineStore store=new OfflineStore(lib,"123");
     check(store.saved.isEmpty()&&store.plan.isEmpty()&&lib.bookmark("123","8",0)&&lib.progress("123")!=null,"delete");
     Log.i("DogOffline","PASS deleted");finish();return;
    }
    Log.i("DogOffline","PASS "+mode);
    startActivity(new Intent(this,ReaderActivity.class).putExtra("book_id","123").putExtra("book_name","长街灯火"));finish();
    }
   }catch(Throwable t){Log.e("DogOffline","FAILED",t);}
  }).start();
 }
}
