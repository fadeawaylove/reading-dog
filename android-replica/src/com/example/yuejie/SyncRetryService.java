package com.example.yuejie;

import android.app.job.*;
import android.content.*;
import android.os.*;
import java.util.concurrent.TimeUnit;

/** If Android reclaims the process during the final upload, resume the durable outbox. */
public final class SyncRetryService extends JobService {
  static final int ID=310;
  final Handler main=new Handler(Looper.getMainLooper());
  Thread attempt;

  static void ensure(Context context){
    try{
      JobScheduler jobs=context.getSystemService(JobScheduler.class);
      if(jobs.getPendingJob(ID)!=null)return;
      jobs.schedule(new JobInfo.Builder(ID,new ComponentName(context,SyncRetryService.class))
          .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setMinimumLatency(15000)
          .setPersisted(true).setBackoffCriteria(30000,JobInfo.BACKOFF_POLICY_EXPONENTIAL).build());
    }catch(RuntimeException e){android.util.Log.w("SyncRetry","Cannot schedule upload",e);}
  }
  static boolean pending(LocalLibrary library){
    return android.database.DatabaseUtils.longForQuery(library.getReadableDatabase(),
        "SELECT EXISTS(SELECT 1 FROM sync_outbox)",null)!=0;
  }
  public boolean onStartJob(JobParameters params){
    attempt=new Thread(()->{
      Thread current=Thread.currentThread();
      boolean retry=true;
      try(LocalLibrary library=new LocalLibrary(this)){
        if(pending(library))SyncEngine.get(this).refresh().await(60,TimeUnit.SECONDS);
        retry=pending(library);
      }catch(InterruptedException stopped){return;}
      catch(RuntimeException e){android.util.Log.w("SyncRetry","Outbox unavailable",e);}
      boolean again=retry;
      main.post(()->{
        if(attempt!=current)return;
        attempt=null;
        jobFinished(params,again);
      });
    },"sync-retry");
    attempt.start();
    return true;
  }
  public boolean onStopJob(JobParameters params){
    if(attempt!=null)attempt.interrupt();
    attempt=null;
    return true;
  }
}
