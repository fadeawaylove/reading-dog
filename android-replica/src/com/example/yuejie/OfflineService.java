package com.example.yuejie;

import android.app.*;
import android.content.*;
import android.os.*;
import android.database.sqlite.SQLiteFullException;
import org.json.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

public final class OfflineService extends Service {
 static final long CHAPTER_GAP_MS=2000;
 static final Semaphore downloadSlot=new Semaphore(1,true);
 // Only the current slot owner touches this deadline, including across books.
 static long nextRequest;
 static final String CHANNEL="offline_reading";
 static final Map<String,Job> jobs=new ConcurrentHashMap<>();
 final ExecutorService worker=Executors.newSingleThreadExecutor();
 static final class Job {
  final String book,token=UUID.randomUUID().toString();
  volatile int done,total;
  volatile boolean retrying;
  Job(String book){this.book=book;}
  boolean active(){return jobs.get(book)==this;}
 }
 static void start(Context context,String book){
  Job job=new Job(book);
  if(jobs.putIfAbsent(book,job)!=null)return;
  try{OfflineRetryService.ensure(context,OfflineRetryService.BACKOFF);}
  catch(RuntimeException e){android.util.Log.w("OfflineService","系统调度暂不可用",e);}
  Intent request=new Intent(context,OfflineService.class).putExtra("book",book).putExtra("token",job.token);
  try{
   if(Build.VERSION.SDK_INT>=26)context.startForegroundService(request);
   else context.startService(request);
  }catch(RuntimeException e){jobs.remove(book,job);OfflineRetryService.ensure(context,0);}
 }
 static synchronized void pause(String book){jobs.remove(book);}
 Notification notification(String message){
  Notification.Builder b=Build.VERSION.SDK_INT>=26?new Notification.Builder(this,CHANNEL):new Notification.Builder(this);
  return b.setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle("阅读狗 · 离线下载")
    .setContentText(message).setOnlyAlertOnce(true).setOngoing(true)
    .setContentIntent(PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class)
       .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP|Intent.FLAG_ACTIVITY_CLEAR_TOP),PendingIntent.FLAG_IMMUTABLE)).build();
 }
 public IBinder onBind(Intent intent){return null;}
 public int onStartCommand(Intent intent,int flags,int startId){
  if(Build.VERSION.SDK_INT>=26)getSystemService(NotificationManager.class).createNotificationChannel(
    new NotificationChannel(CHANNEL,"离线下载",NotificationManager.IMPORTANCE_LOW));
  startForeground(308,notification("正在准备章节…"));
  Job job=jobs.get(intent.getStringExtra("book"));
  worker.execute(()->{
   try{
    if(job!=null&&job.token.equals(intent.getStringExtra("token"))&&job.active()){
     try(LocalLibrary library=new LocalLibrary(this)){
      runJob(job,library,new NovelApi(this,library),()->{
       if(job.active())getSystemService(NotificationManager.class).notify(308,
          notification((job.retrying?"正在补下载 ":"已下载 ")+job.done+" / "+job.total+" 章"));
      });
     }finally{jobs.remove(job.book,job);}
    }
   }catch(Exception e){android.util.Log.w("OfflineService","下载中断",e);}
   finally{stopSelf(startId);}
  });
  return START_NOT_STICKY;
 }
 public void onTimeout(int startId,int type){jobs.clear();stopSelf();}
 public void onDestroy(){worker.shutdownNow();super.onDestroy();}

 static void runJob(Job job,LocalLibrary library,NovelApi api,Runnable report){
  try{
   while(job.active()){
    if(!downloadSlot.tryAcquire(250,TimeUnit.MILLISECONDS))continue;
    try{if(job.active())downloadSequentially(job,library,api,report);}
    finally{downloadSlot.release();}
    return;
   }
  }catch(InterruptedException e){Thread.currentThread().interrupt();}
 }
 static void downloadSequentially(Job job,LocalLibrary library,NovelApi api,Runnable report){
  OfflineStore store=new OfflineStore(library,job.book);
  if(!store.automatic||store.plan.isEmpty()||!job.active())return;
  job.done=store.done;job.total=store.plan.size();
  List<String> missing=new ArrayList<>();
  for(String id:store.plan)if(!store.saved.contains(id))missing.add(id);
  long nextNotice=0;
  // Give other chapters a chance first. Long waits belong to JobScheduler, not a
  // sleeping foreground service. A later pass reconstructs holes from the database.
  for(int delay:new int[]{0,2000,6000}){
   if(missing.isEmpty())break;
   if(delay>0){
    job.retrying=true;
    report.run();
    if(!waitForRetry(job,delay))return;
   }
   List<String> failed=new ArrayList<>();
   int consecutive=0;
   for(String id:missing){
    if(!job.active())return;
    boolean requested=false;
    try{
     JSONObject body=library.chapter(job.book,id);
     if(!valid(body,id)){
      long delayLeft=nextRequest-SystemClock.elapsedRealtime();
      if(delayLeft>0&&!waitForRetry(job,(int)delayLeft))return;
      if(!job.active()||api.context.getSystemService(android.net.ConnectivityManager.class).getActiveNetwork()==null)return;
      requested=true;
      body=api.fetchChapter(job.book,id);
     }
     if(!valid(body,id))throw new IOException("章节内容不完整");
     for(BodyImages.Image image:BodyImages.parse(body.optString("text"),body.optJSONArray("images")).values()){
      if(!job.active())return;
      if(!image.footnote())saveImage(api.context,job,image.url);
     }
     synchronized(OfflineService.class){
      if(!job.active())return;
      store.save(id,body);
      job.done++;
     }
     consecutive=0;
    }catch(SQLiteFullException e){
     synchronized(OfflineService.class){if(job.active())store.finish("存储空间不足");}
     return;
    }catch(Exception e){
     if(!job.active())return;
     failed.add(id);
     if(api.context.getSystemService(android.net.ConnectivityManager.class).getActiveNetwork()==null)return;
     // Back off during a service outage without abandoning the remaining plan.
     if(++consecutive>=3&&!waitForRetry(job,Math.min(30000,consecutive*2000)))return;
    }finally{
     if(requested)nextRequest=SystemClock.elapsedRealtime()+CHAPTER_GAP_MS;
    }
    if(SystemClock.elapsedRealtime()>=nextNotice&&job.active()){
     report.run();
     nextNotice=SystemClock.elapsedRealtime()+1500;
    }
   }
   missing=failed;
  }
  synchronized(OfflineService.class){
   if(job.active()&&missing.isEmpty())store.finish(null);
  }
 }
 static boolean waitForRetry(Job job,int millis){
  try{
   while(millis>0&&job.active()){
    int step=Math.min(millis,200);Thread.sleep(step);millis-=step;
   }
   return job.active();
  }catch(InterruptedException e){Thread.currentThread().interrupt();return false;}
 }
 static boolean valid(JSONObject body,String id){
  return body!=null&&id.equals(body.optString("id"))&&!body.optString("text").trim().isEmpty()&&!BodyImages.needsUpgrade(body);
 }
 static void saveImage(Context context,Job job,String url)throws Exception{
  saveImage(context,job.book,url,job::active);
 }
 static void saveImage(Context context,String book,String url,java.util.function.BooleanSupplier active)throws Exception{
  File target=OfflineStore.image(context,book,url);
  if(target.isFile())return;
  File temp=File.createTempFile("offline-",".part",context.getCacheDir());
  try{
   File cached=new File(new File(context.getCacheDir(),"body-images"),target.getName());
   if(cached.isFile()){
    try(InputStream in=new FileInputStream(cached);OutputStream out=new FileOutputStream(temp)){
     byte[] buffer=new byte[16384];int n;
     while((n=in.read(buffer))!=-1)out.write(buffer,0,n);
    }
   }else ReaderImages.download(context,url,temp);
   if(temp.length()>ReaderImages.BYTE_LIMIT)throw new IOException("插图过大");
   ReaderImages.decode(temp).recycle();
   synchronized(OfflineService.class){
    if(!active.getAsBoolean())throw new IOException("下载已取消");
    File dir=target.getParentFile();
    if(!dir.isDirectory()&&!dir.mkdirs()||!temp.renameTo(target))throw new IOException("无法保存插图");
   }
  }finally{temp.delete();}
 }
}
