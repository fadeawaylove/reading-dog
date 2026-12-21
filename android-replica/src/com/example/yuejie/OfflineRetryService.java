package com.example.yuejie;

import android.app.job.*;
import android.content.*;
import android.os.*;
import java.util.concurrent.*;

/** One persisted, network-constrained fallback for the foreground download queue. */
public final class OfflineRetryService extends JobService {
 static final int ID=309;
 static final long BACKOFF=30000;
 final ExecutorService worker=Executors.newSingleThreadExecutor();
 final Handler main=new Handler(Looper.getMainLooper());
 JobParameters current;
 OfflineService.Job claimed;

 static void restore(Context context){
  NovelApi.IO.execute(()->{
   try(LocalLibrary library=new LocalLibrary(context)){
    if(!OfflineStore.pending(library).isEmpty())ensure(context,0);
   }
  });
 }
 static synchronized void ensure(Context context,long delay){
  JobScheduler scheduler=context.getSystemService(JobScheduler.class);
  if(scheduler.getPendingJob(ID)!=null)return;
  JobInfo.Builder builder=new JobInfo.Builder(ID,new ComponentName(context,OfflineRetryService.class));
  // Internet access to the private backend does not depend on successful Android
  // connectivity probes. NETWORK_TYPE_ANY can require VALIDATED on newer devices.
  if(Build.VERSION.SDK_INT>=28)builder.setRequiredNetwork(new android.net.NetworkRequest.Builder()
      .removeCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
      .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET).build());
  else builder.setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY);
  JobInfo info=builder
      .setMinimumLatency(delay).setPersisted(true)
      .setBackoffCriteria(BACKOFF,JobInfo.BACKOFF_POLICY_EXPONENTIAL).build();
  if(scheduler.schedule(info)!=JobScheduler.RESULT_SUCCESS)
   android.util.Log.w("OfflineRetry","系统暂未接受下载任务");
 }

 public boolean onStartJob(JobParameters params){
  synchronized(OfflineService.class){current=params;}
  worker.execute(()->{
   try(LocalLibrary library=new LocalLibrary(this)){
    NovelApi api=new NovelApi(this,library);
    for(String book:OfflineStore.pending(library)){
     OfflineService.Job job=new OfflineService.Job(book);
     synchronized(OfflineService.class){
      if(current!=params)return;
      if(OfflineService.jobs.putIfAbsent(book,job)!=null)continue;
      claimed=job;
     }
     try{OfflineService.runJob(job,library,api,()->{});}
     finally{
      synchronized(OfflineService.class){OfflineService.jobs.remove(book,job);claimed=null;}
     }
    }
   }catch(Exception e){android.util.Log.w("OfflineRetry","下载任务稍后自动恢复",e);}
   main.post(()->{
    synchronized(OfflineService.class){
     if(current!=params)return;
     current=null;
     boolean retry=true;
     try(LocalLibrary library=new LocalLibrary(this)){retry=!OfflineStore.pending(library).isEmpty();}
     finally{jobFinished(params,retry);}
    }
   });
  });
  return true;
 }
 public boolean onStopJob(JobParameters params){
  synchronized(OfflineService.class){
   if(current==params){
    current=null;
    if(claimed!=null)OfflineService.jobs.remove(claimed.book,claimed);
   }
  }
  return true;
 }
 public void onDestroy(){worker.shutdownNow();super.onDestroy();}
}
