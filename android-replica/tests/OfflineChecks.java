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
    if("upgrade".equals(getIntent().getStringExtra("mode"))){
     try(LocalLibrary old=new LocalLibrary(this)){
      SQLiteDatabase db=old.getWritableDatabase();
      db.execSQL("DROP TABLE offline_chapters");
      db.execSQL("CREATE TABLE offline_chapters(book TEXT,chapter TEXT,json TEXT NOT NULL,PRIMARY KEY(book,chapter))");
      db.execSQL("INSERT INTO offline_chapters VALUES(?,?,?)",new Object[]{"1","9",chapter(9).toString()});
      db.execSQL("DROP TABLE offline_tasks");
      db.execSQL("CREATE TABLE offline_tasks(book TEXT PRIMARY KEY,name TEXT NOT NULL,plan TEXT,whole INTEGER DEFAULT 0,error TEXT)");
      db.execSQL("INSERT INTO offline_tasks VALUES('1','failed','[1]',0,'部分章节暂不可用，请稍后重试'),('2','paused','[2]',0,NULL),('3','full','[3]',0,'存储空间不足')");
      db.setVersion(5);
     }
     try(LocalLibrary upgraded=new LocalLibrary(this)){
      check(upgraded.hasChapter("1","9")&&android.database.DatabaseUtils.longForQuery(upgraded.getReadableDatabase(),
       "SELECT COUNT(*) FROM offline_chapters WHERE verified_version IS NULL",null)==1,"legacy download retained for verification");
      check(OfflineStore.pending(upgraded).equals(java.util.Collections.singletonList("1")),"only failed downloads auto-resume");
      check(new OfflineStore(upgraded,"2").plan.size()==1,"pause retains original range");
     }
     Log.i("DogOffline","PASS upgrade");finish();return;
    }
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
     check(db.getVersion()==7&&lib.hasChapter("802","1"),"migration preserves cached chapters");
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
    }else if("transient".equals(mode)){
     JSONArray dir=new JSONArray();
     for(int i=1;i<=6;i++)dir.put(new JSONObject().put("id",""+i));
     OfflineStore store=new OfflineStore(lib,"321");
     store.schedule("模拟重试",dir,0,6);
     OfflineService.Job job=new OfflineService.Job("321");
     OfflineService.jobs.put("321",job);
     int[] attempts=new int[7];long[] previous={0};
     NovelApi api=new NovelApi(this,lib);
     api.chapterFetcher=(book,id)->{
      long now=android.os.SystemClock.elapsedRealtime();
      check(now-previous[0]>=OfflineService.CHAPTER_GAP_MS,"requests too close");
      previous[0]=now;
      int i=Integer.parseInt(id);
      if(attempts[i]==0&&i>1)check(attempts[i-1]>0,"directory order");
      attempts[i]++;
      if(i<=3&&attempts[i]==1||i==1&&attempts[i]==2)throw new java.io.IOException("temporary");
      if(i==2&&attempts[i]==2)check(attempts[6]==1,"later chapters must not stall");
      return chapter(i);
     };
     OfflineService.runJob(job,lib,api,()->{});
     OfflineService.pause("321");
     check(new OfflineStore(lib,"321").saved.size()==6&&!OfflineStore.pending(lib).contains("321"),"all missing chapters retried");
     check(java.util.Arrays.equals(attempts,new int[]{0,3,2,2,1,1,1}),"no repeated successful downloads");
     store.delete(this);
     store.schedule("模拟暂停",dir,0,6);store.setAutomatic(false);
     check(!OfflineStore.pending(lib).contains("321"),"paused task not scheduled");
     store.delete(this);
     Log.i("DogOffline","PASS transient");finish();return;
    }else if("restart".equals(mode)){
     db.delete("chapters",null,null);
     OfflineStore store=new OfflineStore(lib,"123");
     check(store.saved.size()==86&&store.plan.isEmpty(),"completed full book");
     for(int i=1;i<=86;i++)check(new NovelApi(this,lib).chapter("123",""+i).getString("id").equals(""+i),"offline "+i);
     JSONArray dir=lib.directory("123");dir.put(new JSONObject().put("id","87").put("title","第 87 章"));
     lib.directory("123",dir);
    }else if("retry".equals(mode)){
     OfflineStore store=new OfflineStore(lib,"123");
     check(store.automatic&&store.done==86&&store.plan.size()==87,"only new chapter missing");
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
