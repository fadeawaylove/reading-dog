package com.example.yuejie;

import android.app.*;import android.content.*;import android.database.*;import android.database.sqlite.*;import android.os.*;import org.json.*;import java.util.*;import java.util.concurrent.*;

/** Exact regressions: real scheduler, persisted queue and resumed ReaderActivity. Emulator only. */
public final class SyncRegressionChecks extends Instrumentation {
 int checks,failures;ReaderActivity reader;
 interface Checked{void run()throws Exception;}
 public void onCreate(Bundle args){super.onCreate(args);start();}
 void check(boolean yes,String label){if(!yes)throw new AssertionError(label);checks++;}
 void result(String s){Bundle b=new Bundle();b.putString("stream",s+"\n");sendStatus(0,b);}
 void test(String name,Checked c){try{c.run();result("PASS "+name);}catch(Throwable e){failures++;result("FAIL "+name+": "+e);}}
 void ui(Runnable r){runOnMainSync(r);waitForIdleSync();}
 void ready()throws Exception{long end=SystemClock.elapsedRealtime()+15000;while(SystemClock.elapsedRealtime()<end){boolean[] yes={false};ui(()->yes[0]=reader!=null&&!reader.busy&&reader.surface.frame!=null);if(yes[0])return;Thread.sleep(50);}throw new AssertionError("Reader did not become ready");}
 void handoff()throws Exception{
  Context c=new SyncChecks.Isolated(getTargetContext(),"handoff-"+System.nanoTime());
  SyncEngine e=new SyncEngine(c);
  int[] requests={0,0};
  try(LocalLibrary l=new LocalLibrary(c)){
   CountDownLatch received=new CountDownLatch(3);
   e.remote=(path,body)->{
    if(body==null){requests[0]++;return new JSONObject().put("server_time",System.currentTimeMillis());}
    int n=++requests[1];
    received.countDown();
    if(n==1)return new JSONObject().put("ack",new JSONArray()).put("changes",new JSONArray()).put("cursor",0);
    return reply(System.currentTimeMillis(),"992",n==2?37:71);
   };
   e.foregroundChanged(true);
   check(received.await(8,TimeUnit.SECONDS),"both foreground follow-ups");
   e.worker.submit(()->{}).get(3,TimeUnit.SECONDS);
   check(requests[0]==1&&requests[1]==3,"one time check for three exchanges");
   check(l.progress(BOOK).getInt("offset")==71,"late upload received on second follow-up");
   e.foreground=false;
   l.progress(BOOK,"991",42,0,2,"Local");
   CountDownLatch retry=new CountDownLatch(1);
   int[] tries={0};
   e.remote=(path,body)->{
    if(body==null)return new JSONObject().put("server_time",System.currentTimeMillis());
    if(++tries[0]==1)throw new java.io.IOException("offline");
    JSONArray ack=new JSONArray().put(body.getJSONArray("operations").getJSONObject(0).getString("id"));
    retry.countDown();
    return new JSONObject().put("ack",ack).put("changes",new JSONArray()).put("cursor",2);
   };
   check(e.refresh().await(3,TimeUnit.SECONDS)&&SyncRetryService.pending(l),"failure retains upload");
   check(retry.await(4,TimeUnit.SECONDS),"automatic retry in background");
   e.worker.submit(()->{}).get(3,TimeUnit.SECONDS);
   check(!SyncRetryService.pending(l),"retry clears acknowledged upload");
   long start=SystemClock.elapsedRealtime();
   new SyncEngine.Opening(new CountDownLatch(1)).await();
   long elapsed=SystemClock.elapsedRealtime()-start;
   check(elapsed>=950&&elapsed<1400,"bounded opening wait "+elapsed);
  }finally{e.foreground=false;e.main.removeCallbacks(e.followUp);e.worker.shutdownNow();}
 }
 void scheduler()throws Exception{SyncEngine e=new SyncEngine(new SyncChecks.Isolated(getTargetContext(),"scheduler-"+System.nanoTime()));try{e.schedule(30000);e.schedule(5000);long delay=e.queued.getDelay(TimeUnit.MILLISECONDS);check(delay<=5000,"page change must advance 30s poll to 5s; got "+delay+"ms");ScheduledFuture<?> first=e.queued;e.schedule(10000);check(e.queued==first,"later request must not postpone earlier sync");}finally{e.worker.shutdownNow();}}
 void clock()throws Exception{Context c=new SyncChecks.Isolated(getTargetContext(),"clock-"+System.nanoTime());LocalLibrary l=new LocalLibrary(c);SQLiteDatabase db=l.getWritableDatabase();try{
   long server=System.currentTimeMillis(),future=server+3600000;LibrarySync.putMeta(db,"clock_initialized","1");c.getSharedPreferences("sync_clock",0).edit().putLong("offset",0).commit();
   JSONObject value=LibrarySync.position("456",42,0,2,"offline");db.beginTransaction();try{LibrarySync.record(c,db,"progress","123",value,future);db.setTransactionSuccessful();}finally{db.endTransaction();}
   SyncEngine.calibrate(c,db,server,future,SystemClock.elapsedRealtime());JSONObject repaired=LibrarySync.pending(db).getJSONObject(0);check(Math.abs(repaired.getLong("at")-server)<2000,"recalibration must repair future outbox timestamp");
   db.beginTransaction();try{LibrarySync.record(c,db,"progress","123",LibrarySync.position("456",43,0,2,"next"),server+1);db.setTransactionSuccessful();}finally{db.endTransaction();}
   check(LibrarySync.pending(db).getJSONObject(0).getLong("at")<server+300000,"old entity clock must not poison subsequent reading");
   check(Math.abs(SyncClock.now(c,db)-server)<2000,"new events use elapsed server time despite changed wall clock offset");
   JSONObject before=LibrarySync.pending(db).getJSONObject(0);long shifted=server+7200000;db.execSQL("UPDATE sync_outbox SET at=?,event_boot='',event_elapsed=-1",new Object[]{shifted});db.execSQL("UPDATE sync_state SET at=? WHERE op=?",new Object[]{shifted,before.getString("id")});
   SyncEngine.calibrate(c,db,server,System.currentTimeMillis(),SystemClock.elapsedRealtime());JSONObject legacy=LibrarySync.pending(db).getJSONObject(0);check(legacy.getLong("at")<=server+1000,"future operation without boot metadata is repaired");check(!legacy.getString("id").equals(before.getString("id")),"rebasing replaces operation identity");
   LibrarySync.merge(db,new JSONObject().put("ack",new JSONArray().put(before.getString("id"))).put("changes",new JSONArray()).put("cursor",0));check(LibrarySync.pending(db).length()==1,"late old acknowledgment cannot discard repaired operation");
   long historical=server-86400000;db.beginTransaction();try{LibrarySync.record(c,db,"progress","124",value,historical,false);db.setTransactionSuccessful();}finally{db.endTransaction();}SyncEngine.calibrate(c,db,server,System.currentTimeMillis()+3600000,SystemClock.elapsedRealtime());
   try(Cursor row=db.rawQuery("SELECT at FROM sync_outbox WHERE book='124'",null)){check(row.moveToFirst()&&row.getLong(0)==historical,"recalibration preserves valid historical operations from earlier boot");}
 }finally{l.close();}}
 void upgrade()throws Exception{Context c=new SyncChecks.Isolated(getTargetContext(),"upgrade-"+System.nanoTime());LocalLibrary l=new LocalLibrary(c);SQLiteDatabase db=l.getWritableDatabase();long server=System.currentTimeMillis();
  db.execSQL("DROP TABLE offline_tasks");db.execSQL("DROP TABLE offline_chapters");db.execSQL("DROP TABLE sync_outbox");db.execSQL("CREATE TABLE sync_outbox(id TEXT PRIMARY KEY,kind TEXT,book TEXT,value TEXT NOT NULL,at INTEGER NOT NULL)");db.execSQL("INSERT INTO sync_outbox VALUES(?,?,?,?,?)",new Object[]{UUID.randomUUID().toString(),"progress","123",LibrarySync.position("456",17,0,2,"legacy").toString(),server+3600000});db.setVersion(3);l.close();
  l=new LocalLibrary(c);db=l.getWritableDatabase();try{check(db.getVersion()==7&&LibrarySync.pending(db).length()==1,"v0.24 schema migration preserves unsent operations");LibrarySync.putMeta(db,"clock_initialized","1");SyncEngine.calibrate(c,db,server,server+3600000,SystemClock.elapsedRealtime());check(LibrarySync.pending(db).getJSONObject(0).getLong("at")<=server+1000,"migrated v0.24 future operation can upload after calibration");}finally{l.close();}}
 JSONObject reply(long at,String chapter,int offset)throws Exception{return new JSONObject().put("cursor",1).put("ack",new JSONArray()).put("changes",new JSONArray().put(new JSONObject().put("id",UUID.randomUUID().toString()).put("kind","progress").put("book",BOOK).put("at",at).put("value",LibrarySync.position(chapter,offset,chapter.equals("991")?0:1,2,"Remote"))));}
 static final String BOOK="999991234567890";
 void revisionChecks(LocalLibrary l,String original)throws Exception{
  ChapterRevisions r=reader.revisions;
  SQLiteDatabase db=l.getReadableDatabase();
  String op=DatabaseUtils.stringForQuery(db,"SELECT op FROM sync_state WHERE kind='progress' AND book=?",new String[]{BOOK});
  String prefix="新版插入的序言。";
  String unique="这是用于准确定位的唯一开篇内容，随后是此前的文章。"+original;
  JSONObject old=l.chapter(BOOK,"991");
  JSONObject v1=new JSONObject(old.toString()).put("item_version","v1").put("text",unique);
  JSONObject v2=new JSONObject(old.toString()).put("item_version","v2").put("text",prefix+unique);
  check(ChapterRevisions.replace(l,BOOK,"991",old,v1),"ordinary cache replaced");
  check(!ChapterRevisions.replace(l,BOOK,"991",old,v2),"reject late older write");
  OfflineStore offline=new OfflineStore(l,BOOK);
  offline.save("991",v1);
  check(!ChapterRevisions.replace(l,BOOK,"991",old,v2),"late cache result cannot replace newer offline copy");
  CountDownLatch started=new CountDownLatch(1),release=new CountDownLatch(1);
  int[] calls={0};
  r.remote=(path,body)->{
   if(body==null)return new JSONObject().put("991","v2").put("992","v1");
   calls[0]++;started.countDown();release.await(4,TimeUnit.SECONDS);return new JSONObject(v2.toString());
  };
  ui(()->{r.connected=()->true;r.check(false,false);});
  check(started.await(3,TimeUnit.SECONDS),"automatic refresh reached network");
  ui(()->check(reader.canTurn()&&reader.chapter.optString("text").equals(original),"old body stays readable while refresh waits"));
  release.countDown();
  r.worker.submit(()->{}).get(5,TimeUnit.SECONDS);waitForIdleSync();ready();
  check(reader.chapter.optString("text").equals(original)&&r.deferred!=null,"automatic revision preserves visible edition");
  ui(()->reader.open(0,15,true));ready();
  check(reader.chapter.optString("text").equals(prefix+unique),"reentry presents verified revision");
  check(new OfflineStore(l,BOOK).saved.contains("991")&&OfflineStore.read(db,BOOK,"991").getString("item_version").equals("v2"),"offline stays offline");
  check(ChapterRevisions.displayOffset(reader.chapter,15)==15+prefix.length(),"insertions keep local position");
  check(reader.anchor==15&&l.progress(BOOK).getInt("offset")==15&&op.equals(DatabaseUtils.stringForQuery(db,"SELECT op FROM sync_state WHERE kind='progress' AND book=?",new String[]{BOOK})),"refresh does not change progress or sync operation");
  ui(()->r.check(false,false));r.worker.submit(()->{}).get(3,TimeUnit.SECONDS);
  check(calls[0]==1,"unchanged version skips download");
  JSONObject revisedNeighbor=new JSONObject(l.chapter(BOOK,"992").toString()).put("item_version","v2").put("text","邻章修订"+original);
  r.remote=(path,body)->{
   if(body==null)return new JSONObject().put("991","v2").put("992","v2");
   if(!body.getString("chapter").equals("992"))throw new AssertionError("unchanged chapter downloaded");
   return revisedNeighbor;
  };
  r.versions=null;
  ui(()->r.check(false,false));r.worker.submit(()->{}).get(4,TimeUnit.SECONDS);
  r.worker.submit(()->{}).get(4,TimeUnit.SECONDS);waitForIdleSync();
  check(l.chapter(BOOK,"992").getString("text").startsWith("邻章修订"),"batch updates revised cached neighbor");
  check(reader.anchor==15&&reader.chapter.getString("id").equals("991"),"neighbor update does not move active reader");
  JSONObject v3=new JSONObject(v2.toString()).put("item_version","v3").put("text","改文"+prefix+unique);
  r.remote=(path,body)->{
   if(body==null||!body.getBoolean("manual"))throw new AssertionError("mismatch must bypass caches");
   return v3;
  };
  ui(()->{r.lastCheck=-10000;r.mismatch("991");});
  r.worker.submit(()->{}).get(4,TimeUnit.SECONDS);waitForIdleSync();ready();
  check(reader.chapter.optString("item_version").equals("v2")&&reader.anchor==15&&reader.comments.mappingStale,
      "mapping mismatch freezes current edition and disables stale clicks");
  check(r.savedOffset(reader.chapter,28)==30,"a later user turn maps into the new edition");
  ui(()->reader.open(0,15,true));ready();
  check(reader.chapter.optString("item_version").equals("v3")&&reader.anchor==15,"reentry uses latest version without editing progress");
  check(ChapterRevisions.translate("旧正文","短",500)==0&&ChapterRevisions.translate("旧正文","新正文",-2)==-2,"shortened text and title anchors");
  r.remote=(path,body)->{throw new java.io.IOException("offline");};
  ui(()->r.check(true,true));r.worker.submit(()->{}).get(3,TimeUnit.SECONDS);
  check(OfflineStore.read(db,BOOK,"991").getString("item_version").equals("v3"),"failure retains downloaded body");
  // Simulate v0.44 having seen the latest catalogue without checking the download.
  JSONObject catalogue=new JSONObject().put("991","v3").put("992","v2");
  for(String id:new String[]{"993","994","995","996"}){
   JSONObject copy=new JSONObject(old.toString()).put("id",id);
   if(id.equals("995"))copy.put("item_version","new");
   if(id.equals("996"))copy.put("item_version","old");
   offline.save(id,copy);
   catalogue.put(id,"new");
  }
  db.execSQL("UPDATE offline_chapters SET verified_version=NULL WHERE book=?",new Object[]{BOOK});
  r.context.getSharedPreferences("chapter_revisions",0).edit().putString(BOOK,catalogue.toString()).commit();
  List<String> requests=Collections.synchronizedList(new ArrayList<>());
  CountDownLatch pending=new CountDownLatch(1),resume=new CountDownLatch(1),done=new CountDownLatch(1);
  r.versions=null;
  r.remote=(path,body)->{
   if(body==null)return catalogue;
   String id=body.getString("chapter");
   requests.add(id);
   if(id.equals("994")&&pending.getCount()>0){pending.countDown();resume.await(5,TimeUnit.SECONDS);}
   if(id.equals("996"))done.countDown();
   return new JSONObject(old.toString()).put("id",id).put("text","升级后核验"+id).put("item_version","new");
  };
  NovelApi foreground=new NovelApi(r.context,l);
  foreground.chapterFetcher=(b,id)->{
   ui(()->r.check(false,false));
   r.worker.schedule(()->{},1400,TimeUnit.MILLISECONDS).get(4,TimeUnit.SECONDS);
   check(requests.isEmpty(),"full check yields to foreground reading requests");
   return old;
  };
  foreground.fetchChapter(BOOK,"991");
  check(pending.await(8,TimeUnit.SECONDS),"batch reaches unopened legacy downloads");
  ui(()->{check(reader.canTurn(),"reader stays interactive during batch");r.pause();});
  resume.countDown();
  r.worker.submit(()->{}).get(3,TimeUnit.SECONDS);
  check(OfflineStore.read(db,BOOK,"993").getString("text").equals("升级后核验993")&&
    !OfflineStore.read(db,BOOK,"994").has("item_version"),"interrupted batch preserves completed rows only");
  r.versions=null;
  ui(r::enter);
  check(done.await(12,TimeUnit.SECONDS),"resumed batch reaches last stale download");
  r.worker.submit(()->{}).get(3,TimeUnit.SECONDS);waitForIdleSync();
  check(requests.equals(Arrays.asList("993","994","994","996")),"resume skips verified and matching v0.44 bodies");
  check(DatabaseUtils.longForQuery(db,"SELECT COUNT(*) FROM offline_chapters WHERE book=? AND verified_version='new'",new String[]{BOOK})==4,"all downloads checkpointed");
  check(reader.anchor==15&&reader.chapter.getString("id").equals("991")&&l.progress(BOOK).getInt("offset")==15&&
   op.equals(DatabaseUtils.stringForQuery(db,"SELECT op FROM sync_state WHERE kind='progress' AND book=?",new String[]{BOOK})),"whole book verification leaves reading and sync progress untouched");
  JSONObject before=l.chapter(BOOK,"991");
  new OfflineStore(l,BOOK).delete(getTargetContext());
  check(!ChapterRevisions.replace(l,BOOK,"991",before,v1)&&!l.hasChapter(BOOK,"991"),"delete during update stays deleted");
  l.chapter(BOOK,"991",before);
  r.connected=()->false;
 }
 void resume()throws Exception{
  Context c=getTargetContext();LocalLibrary l=new LocalLibrary(c);SQLiteDatabase db=l.getWritableDatabase();check(l.books(false).isEmpty()&&LibrarySync.pending(db).length()==0,"requires empty isolated emulator application data");SyncEngine engine=SyncEngine.get(c);SyncEngine.Remote original=engine.remote;
  ReaderSettings settings=new ReaderSettings(c);boolean oldComments=settings.comments;settings.comments=false;settings.save();
  engine.remote=(path,body)->{if(path.endsWith("time"))return new JSONObject().put("server_time",System.currentTimeMillis());JSONArray ack=new JSONArray(),ops=body.getJSONArray("operations");for(int i=0;i<ops.length();i++)ack.put(ops.getJSONObject(i).getString("id"));return new JSONObject().put("cursor",0).put("ack",ack).put("changes",new JSONArray()).put("more",false);};
  try{
   JSONObject raw=new JSONObject().put("book_id",BOOK).put("book_name","Offline sync regression").put("author","Fixture");l.add(new Book(raw));JSONArray dir=new JSONArray().put(new JSONObject().put("id","991").put("title","One")).put(new JSONObject().put("id","992").put("title","Two"));l.directory(BOOK,dir);
   String text=String.join("\n\n",Collections.nCopies(100,"离线阅读位置回归测试，确认恢复后不会覆盖其他设备的最新进度。"));for(String id:new String[]{"991","992"})l.chapter(BOOK,id,new JSONObject().put("id",id).put("title",id).put("text",text).put("paragraphs",new JSONArray().put(text)));
   c.getSharedPreferences("page_metadata",0).edit().putString(BOOK,new JSONArray().put(new JSONObject().put("id","991").put("word_count",text.length())).put(new JSONObject().put("id","992").put("word_count",text.length())).toString()).commit();l.progress(BOOK,"991",0,0,2,"One");
   SyncEngine.activeBook=BOOK;
   LibrarySync.merge(db,reply(System.currentTimeMillis()+500,"991",15));
   reader=(ReaderActivity)startActivitySync(new Intent(c,ReaderActivity.class).putExtra("book_id",BOOK).putExtra("book_name","Fixture").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));ui(()->{reader.directorySource=(b,f)->dir;reader.source=(b,ch)->l.chapter(b,ch);});ready();
   check(reader.anchor==15,"open uses incoming progress before showing first page");
   revisionChecks(l,text);
   ui(()->reader.openInitial(new JSONArray().put(dir.optJSONObject(1)),false,true));
   check(!reader.busy&&reader.anchor==15&&l.progress(BOOK).getString("chapter").equals("991"),
       "missing chapter never applies the offset to a different chapter");
   ui(()->{if(reader.missingDialog!=null)reader.missingDialog.dismiss();});
   ui(()->reader.directory=dir);
   ui(()->callActivityOnPause(reader));LibrarySync.merge(db,reply(System.currentTimeMillis()+1000,"992",37));ui(()->callActivityOnResume(reader));
   boolean[] offered={false};ui(()->offered[0]=reader.chapter.optString("id").equals("992")||reader.notice!=null&&reader.notice.getText().toString().contains("另一设备有新进度"));check(offered[0],"resume must offer progress merged while reader was paused");
   ui(()->{if(!reader.chapter.optString("id").equals("992"))reader.notice.performClick();});ready();check(reader.chapter.optString("id").equals("992")&&reader.anchor==37,"accepted remote location must be displayed");
   long at=System.currentTimeMillis()+2000;LibrarySync.merge(db,reply(at,"991",71));ui(()->{callActivityOnPause(reader);callActivityOnResume(reader);});
   ui(()->offered[0]=reader.chapter.optString("id").equals("991")||reader.notice!=null&&reader.notice.getText().toString().contains("另一设备有新进度"));check(offered[0],"resume must offer deferred progress consumed by pause");
   ui(()->{if(!reader.chapter.optString("id").equals("991"))reader.notice.performClick();});ready();check(reader.anchor==71&&reader.chapter.optString("id").equals("991"),"deferred reread offset restored");
   LibrarySync.merge(db,reply(System.currentTimeMillis()+3000,"992",119));ActivityMonitor monitor=addMonitor(ReaderActivity.class.getName(),null,false);ui(()->reader.recreate());ReaderActivity recreated=(ReaderActivity)monitor.waitForActivityWithTimeout(10000);removeMonitor(monitor);check(recreated!=null,"reader recreates with saved UI state");reader=recreated;ui(()->{reader.directorySource=(b,f)->dir;reader.source=(b,ch)->l.chapter(b,ch);});ready();
   ui(()->offered[0]=reader.notice!=null&&reader.notice.getText().toString().contains("另一设备有新进度"));check(offered[0],"recreated reader offers newer persisted remote position without overwriting it");
  }finally{
   if(reader!=null)ui(()->reader.finish());db.beginTransaction();try{for(String table:new String[]{"books","progress","directories","chapters","bookmarks","library_updates","sync_state","sync_outbox","sync_deferred"})db.delete(table,(table.equals("books")?"id":"book")+"=?",new String[]{BOOK});db.setTransactionSuccessful();}finally{db.endTransaction();}
   c.getSharedPreferences("page_metadata",0).edit().remove(BOOK).commit();settings.comments=oldComments;settings.save();engine.remote=original;SyncEngine.activeBook="";l.close();
  }
 }
 void staleDeferred()throws Exception{
  Context c=new SyncChecks.Isolated(getTargetContext(),"stale-deferred-"+System.nanoTime());LocalLibrary library=new LocalLibrary(c);SQLiteDatabase db=library.getWritableDatabase();long now=System.currentTimeMillis();
  try{
   library.progress(BOOK,"991",0,0,2,"Original");
   SyncEngine.activeBook=BOOK;LibrarySync.merge(db,reply(now+1000,"991",31));
   check(LibrarySync.deferred(db,BOOK).getInt("offset")==31,"active reading must defer remote position A");
   // No onPause/acceptDeferred: reopen the durable database as after abrupt process death.
   library.close();SyncEngine.activeBook="";library=new LocalLibrary(c);db=library.getWritableDatabase();
   check(LibrarySync.deferred(db,BOOK).getInt("offset")==31,"position A survives abrupt reader termination");
   JSONObject newer=reply(now+2000,"992",83);LibrarySync.merge(db,newer);
   check(library.progress(BOOK).getInt("offset")==83,"background merge applies newer position B");
   check(LibrarySync.deferred(db,BOOK)==null,"background merge must remove obsolete deferred A");
   check(LibrarySync.readerPosition(db,BOOK,"992",83)==null,"opening at B must not offer obsolete A");
   LibrarySync.acceptDeferred(db,BOOK);check(library.progress(BOOK).getInt("offset")==83,"pause/accept cannot overwrite B with A");
   LibrarySync.merge(db,reply(now+1000,"991",31));check(library.progress(BOOK).getInt("offset")==83&&LibrarySync.deferred(db,BOOK)==null,"late older replay cannot resurrect deferred A");
   // The same cleanup must not affect a different book or discard a newer active-reader deferral.
   SyncEngine.activeBook=BOOK;LibrarySync.merge(db,reply(now+3000,"991",119));
   check(library.progress(BOOK).getInt("offset")==83&&LibrarySync.deferred(db,BOOK).getInt("offset")==119,"active reader still defers newer C without jumping");
   SyncEngine.activeBook="";JSONObject other=new JSONObject().put("cursor",2).put("ack",new JSONArray()).put("changes",new JSONArray().put(new JSONObject().put("id",UUID.randomUUID().toString()).put("kind","progress").put("book","999991234567891").put("at",now+4000).put("value",LibrarySync.position("993",4,0,1,"Other"))));LibrarySync.merge(db,other);
   check(LibrarySync.deferred(db,BOOK).getInt("offset")==119,"other book merge leaves C intact");
   LibrarySync.acceptDeferred(db,BOOK);check(library.progress(BOOK).getInt("offset")==119&&LibrarySync.deferred(db,BOOK)==null,"latest valid C remains acceptable");
  }finally{SyncEngine.activeBook="";library.close();}
 }
 public void onStart(){if(!Build.FINGERPRINT.contains("generic")&&!Build.MODEL.contains("sdk")){Bundle b=new Bundle();b.putString("stream","Refusing fixture lifecycle test on non-emulator");finish(1,b);return;}test("handoff, clock reuse, retry and timeout",this::handoff);test("30s poll yields to 5s mutation",this::scheduler);test("previously calibrated clock jump recovers",this::clock);test("v0.24 pending queue upgrade",this::upgrade);test("ReaderActivity pause/remote/resume",this::resume);test("process death deferred A then background B",this::staleDeferred);Bundle b=new Bundle();b.putString("stream",(failures==0?"PASS":"FAIL")+" checks="+checks+", failing scenarios="+failures);finish(failures==0?0:1,b);}
}
