package com.example.yuejie;

import android.app.*;
import android.content.*;
import android.database.sqlite.*;
import android.net.*;
import android.os.*;
import org.json.*;
import java.util.*;
import java.util.concurrent.*;

/** Foreground lifecycle scheduler. No persistent service, Activity references or lost offline writes. */
final class SyncEngine {
  static volatile String activeBook="";
  static SyncEngine instance;
  static final Set<Runnable> listeners=new HashSet<>();
  static synchronized SyncEngine get(Context c){if(instance==null)instance=new SyncEngine(c.getApplicationContext());return instance;}
  static void schedule(Context c,long delay){get(c).schedule(delay);}
  final Context context;final Handler main=new Handler(Looper.getMainLooper());final ScheduledExecutorService worker=Executors.newSingleThreadScheduledExecutor();
  ScheduledFuture<?> queued;boolean running;volatile boolean foreground;
  long rerunDelay=Long.MAX_VALUE;
  CountDownLatch nextRound=new CountDownLatch(1);
  int failures;
  final Runnable followUp=()->{if(foreground)schedule(0);};
  void foregroundChanged(boolean visible){
    foreground=visible;
    main.removeCallbacks(followUp);
    schedule(0);
    if(visible){
      main.postDelayed(followUp,2000);
      main.postDelayed(followUp,5000);
    }else SyncRetryService.ensure(context);
  }
  synchronized CountDownLatch refresh(){
    schedule(0);
    return nextRound;
  }
  static final class Opening {
    final long deadline=SystemClock.elapsedRealtime()+1000;
    final CountDownLatch done;
    Opening(CountDownLatch done){this.done=done;}
    void await()throws InterruptedException{
      done.await(Math.max(0,deadline-SystemClock.elapsedRealtime()),TimeUnit.MILLISECONDS);
    }
  }
  static boolean online(Context context){
    ConnectivityManager cm=context.getSystemService(ConnectivityManager.class);
    return cm!=null&&cm.getActiveNetwork()!=null;
  }
  Opening opening(){
    return online(context)?new Opening(refresh()):null;
  }
  volatile String status="尚未同步";volatile long lastSuccess;
  interface Remote{JSONObject request(String path,JSONObject body)throws Exception;}
  volatile Remote remote;
  SyncEngine(Context c){context=c;remote=(path,body)->BackendClient.request(context,path,body);lastSuccess=c.getSharedPreferences("sync_clock",0).getLong("last_success",0);}
  synchronized void schedule(long delay){if(running){rerunDelay=Math.min(rerunDelay,delay);return;}if(queued!=null&&!queued.isDone()){if(queued.getDelay(TimeUnit.MILLISECONDS)<=delay)return;queued.cancel(false);}queued=worker.schedule(this::run,delay,TimeUnit.MILLISECONDS);}
  void notifyChanged(){main.post(()->{for(Runnable listener:new ArrayList<>(listeners))listener.run();});}
  void run(){
    CountDownLatch completed;
    synchronized(this){
      queued=null;
      running=true;
      completed=nextRound;
      nextRound=new CountDownLatch(1);
    }
    status="正在同步…";notifyChanged();
    try(LocalLibrary library=new LocalLibrary(context)){
      SQLiteDatabase db=library.getWritableDatabase();
      long start=System.currentTimeMillis(),elapsedStart=SystemClock.elapsedRealtime();
      long age=elapsedStart-Long.parseLong(LibrarySync.meta(db,"clock_elapsed","0"));
      long offset=SyncClock.now(context,db)-start;
      if(failures>0||age<0||age>=300000||!SyncClock.boot(context).equals(LibrarySync.meta(db,"clock_boot",""))){
        JSONObject time=remote.request("/api/v1/time",null);
        long wallMid=start+(System.currentTimeMillis()-start)/2;
        long elapsedMid=elapsedStart+(SystemClock.elapsedRealtime()-elapsedStart)/2;
        offset=time.getLong("server_time")-wallMid;
        calibrate(context,db,time.getLong("server_time"),wallMid,elapsedMid);
      }
      android.content.SharedPreferences clock=context.getSharedPreferences("sync_clock",0);
      LibrarySync.seed(context,db,offset);
      LibrarySync.reconcile(context,db,offset);
      for(int round=0;round<100;round++){
        JSONArray operations=LibrarySync.pending(db);JSONObject request=new JSONObject().put("cursor",Long.parseLong(LibrarySync.meta(db,"cursor","0"))).put("operations",operations);
        JSONObject reply=remote.request("/api/v1/sync",request);LibrarySync.merge(db,reply);
        if(!reply.optBoolean("more")&&LibrarySync.pending(db).length()==0)break;
        if(round==99)throw new java.io.IOException("仍有数据待同步");
      }
      lastSuccess=System.currentTimeMillis();clock.edit().putLong("last_success",lastSuccess).apply();status="已同步";failures=0;
    }catch(Exception e){failures++;status="同步未完成 · "+(e instanceof java.io.IOException&&e.getMessage()!=null?e.getMessage():"稍后重试");}
    finally{
      synchronized(this){
        running=false;
        long delay=rerunDelay;
        rerunDelay=Long.MAX_VALUE;
        if(foreground)delay=Math.min(delay,30000);
        if(failures==1||failures==2)delay=Math.min(delay,failures==1?2000:5000);
        if(delay!=Long.MAX_VALUE)schedule(delay);
      }
      completed.countDown();
      notifyChanged();
    }
  }
  static void calibrate(Context context,SQLiteDatabase db,long serverTime,long wallMid,long elapsedMid)throws Exception{
    SyncClock.calibrate(context,db,serverTime,wallMid,elapsedMid);
  }
  static void install(ReadingDogApp app){
    SyncEngine engine=get(app);
    app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks(){int started;
      public void onActivityStarted(Activity a){if(++started==1){engine.foregroundChanged(true);}}
      public void onActivityStopped(Activity a){if(--started==0){engine.foregroundChanged(false);}}
      public void onActivityCreated(Activity a,Bundle b){}public void onActivityResumed(Activity a){}public void onActivityPaused(Activity a){}public void onActivitySaveInstanceState(Activity a,Bundle b){}public void onActivityDestroyed(Activity a){}
    });
    try{ConnectivityManager cm=(ConnectivityManager)app.getSystemService(Context.CONNECTIVITY_SERVICE);cm.registerDefaultNetworkCallback(new ConnectivityManager.NetworkCallback(){@Override public void onAvailable(Network network){engine.schedule(0);}});}catch(Exception ignored){}
  }
}
