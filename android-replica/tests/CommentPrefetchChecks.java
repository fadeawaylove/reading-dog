package com.example.yuejie;

import android.app.*;import android.content.*;import android.database.*;import android.database.sqlite.*;import android.os.*;import org.json.*;import java.io.*;import java.util.*;import java.util.concurrent.*;import java.util.concurrent.atomic.*;

/** Deterministic real Android list/cache/worker checks. Never writes fixtures to the production server. */
public final class CommentPrefetchChecks extends Instrumentation {
 static final String BOOK="999991234567894",CHAPTER="996",NEXT="997";
 int checks;ReaderActivity reader;ParagraphComments comments;LocalLibrary library;
 final Map<String,AtomicInteger> calls=new ConcurrentHashMap<>();final Map<String,CountDownLatch> held=new ConcurrentHashMap<>(),entered=new ConcurrentHashMap<>();
 volatile boolean offline,invalidVersion;volatile String backendVersion="v1";volatile String shortParagraph="";final AtomicInteger validations=new AtomicInteger();final Set<String> fail=new HashSet<>();JSONObject body,nextBody,statistics;JSONArray directory;int active,maxActive;
 interface Condition{boolean get();}
 boolean measure;
 public void onCreate(Bundle args){super.onCreate(args);measure=args!=null&&"1".equals(args.getString("measure"));start();}
 void ui(Runnable work){runOnMainSync(work);waitForIdleSync();}
 void ok(boolean yes,String label){if(!yes)throw new AssertionError(label);checks++;Bundle b=new Bundle();b.putString("stream","PASS "+label+"\n");sendStatus(0,b);}
 void until(Condition condition,String label)throws Exception{long until=SystemClock.elapsedRealtime()+15000;while(SystemClock.elapsedRealtime()<until){boolean[] result={false};ui(()->result[0]=condition.get());if(result[0])return;Thread.sleep(20);}throw new AssertionError("Timeout: "+label);}
 int count(String p,String cursor){AtomicInteger value=calls.get(p+"|"+cursor);return value==null?0:value.get();}
 void shot(String name)throws Exception{waitForIdleSync();SystemClock.sleep(150);android.graphics.Bitmap image=getUiAutomation().takeScreenshot();File folder=new File(getTargetContext().getExternalFilesDir(null),"comment-prefetch-checks");folder.mkdirs();try(OutputStream out=new FileOutputStream(new File(folder,name+".png"))){image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out);}image.recycle();}
 void hold(String p,String cursor){String key=p+"|"+cursor;held.put(key,new CountDownLatch(1));entered.put(key,new CountDownLatch(1));}
 void release(String p,String cursor){CountDownLatch latch=held.remove(p+"|"+cursor);if(latch!=null)latch.countDown();}
 JSONObject content(String chapter)throws Exception{JSONArray paragraphs=new JSONArray(),meta=new JSONArray();StringBuilder text=new StringBuilder();for(int i=0;i<80;i++){if(i>0)text.append("\n\n");int start=text.length();String value="第"+i+"段，"+String.join("",Collections.nCopies(i==0?1:15,"正文与段评提前缓存应互不干扰，切换后仍保留原文位置。"));text.append(value);paragraphs.put(value);meta.put(new JSONObject().put("id",Integer.toString(i)).put("start",start).put("end",text.length()).put("text",value));}return new JSONObject().put("id",chapter).put("title","缓存回归").put("text",text.toString()).put("paragraphs",paragraphs).put("paragraph_meta",meta).put("paragraph_mapping",true).put("item_version","v1");}
 JSONObject response(String p,String cursor)throws Exception{int page=cursor.isEmpty()?0:cursor.equals("c2")?1:2;JSONArray items=new JSONArray();int size=p.equals(shortParagraph)?1:20;for(int i=0;i<size;i++){String text=p.equals(shortParagraph)?"短评论":String.join("",Collections.nCopies(12,"提前缓存评论内容，保持分页游标正确，不影响正文阅读。"));items.put(new JSONObject().put("id",p+"-"+(page*19+i)).put("name","作者"+i).put("text",text).put("likes",i).put("avatar","").put("images",new JSONArray()).put("create_timestamp",1700000000));}return new JSONObject().put("schema",3).put("items",items).put("cursor",page==0?"c2":page==1?"c3":"").put("more",page<2);}
 Object remote(String method,JSONObject request)throws Exception{if(method.equals("comments/metadata")){validations.incrementAndGet();return new JSONObject(body.toString()).put("item_version",backendVersion);}if(method.equals("comments/confirmed"))return statistics;if(!method.equals("comments/page"))throw new AssertionError("unexpected remote "+method);String p=request.getString("paragraph"),cursor=request.optString("cursor"),key=p+"|"+cursor;calls.computeIfAbsent(key,k->new AtomicInteger()).incrementAndGet();synchronized(this){active++;maxActive=Math.max(maxActive,active);}try{CountDownLatch latch=held.get(key);if(latch!=null){entered.get(key).countDown();if(!latch.await(12,TimeUnit.SECONDS))throw new IOException("fixture timeout");}if(offline||fail.contains(key))throw new IOException("controlled offline");if(invalidVersion&&!cursor.isEmpty())throw new IOException("正文版本已更新，请重新打开段评");return response(p,cursor);}finally{synchronized(this){active--;}}}
 void ready()throws Exception{until(()->reader!=null&&!reader.busy&&reader.surface.frame!=null,"reader ready");}
 String version(){try(Cursor c=library.getReadableDatabase().rawQuery("SELECT op FROM sync_state WHERE kind='progress' AND book=?",new String[]{BOOK})){return c.moveToFirst()?c.getString(0):"";}}
 void setup()throws Exception{
  Context c=getTargetContext();library=new LocalLibrary(c);if(!library.books(false).isEmpty()||LibrarySync.pending(library.getReadableDatabase()).length()!=0)throw new AssertionError("requires empty isolated emulator app");
  c.getSharedPreferences("ReaderActivity",0).edit().putBoolean("reader_v2",true).putInt("font",20).putInt("line_spacing_percent",40).putBoolean("paragraph_comments",true).putBoolean("comment_content_prefetch",false).commit();
  body=content(CHAPTER);nextBody=content(NEXT);statistics=new JSONObject();for(int i=0;i<80;i++)statistics.put(Integer.toString(i),80);
  library.add(new Book(new JSONObject().put("book_id",BOOK).put("book_name","Offline comment fixture").put("author","Test")));directory=new JSONArray().put(new JSONObject().put("id",CHAPTER).put("title","一")).put(new JSONObject().put("id",NEXT).put("title","二"));library.directory(BOOK,directory);library.chapter(BOOK,CHAPTER,body);library.chapter(BOOK,NEXT,nextBody);library.progress(BOOK,CHAPTER,0,0,2,"一");
  CommentStore cache=new CommentStore(c);for(JSONObject value:new JSONObject[]{body,nextBody}){cache.put(ParagraphCommentApi.key("mapping",BOOK,value.getString("id"),"","",""),value);cache.put(ParagraphCommentApi.key("stats",BOOK,value.getString("id"),"v1","",""),value==body?new JSONObject():statistics);}cache.close();
  c.getSharedPreferences("page_metadata",0).edit().putString(BOOK,new JSONArray().put(new JSONObject().put("id",CHAPTER).put("word_count",body.getString("text").length())).put(new JSONObject().put("id",NEXT).put("word_count",nextBody.getString("text").length())).toString()).commit();
  reader=(ReaderActivity)startActivitySync(new Intent(c,ReaderActivity.class).putExtra("book_id",BOOK).putExtra("book_name","Comments fixture").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));ui(()->{reader.directorySource=(b,f)->directory;reader.source=(b,ch)->library.chapter(b,ch);});ready();until(()->reader.comments.metadata!=null&&reader.comments.stats!=null,"cached mapping");comments=reader.comments;comments.worker.submit(()->{}).get(5,TimeUnit.SECONDS);comments.online=()->true;comments.api.remote=this::remote;SyncEngine engine=SyncEngine.get(c);engine.schedule(0);engine.worker.submit(()->{}).get(5,TimeUnit.SECONDS);
 }
 // Identical harness for the old and new APKs. Measure a real drawing traversal, not just completion of open().
 void coldTrials()throws Exception{
  int trial=0;
  for(int delay:new int[]{0,3000,3000,3000,5500}){
   String id="99700"+(++trial);
   JSONObject value=content(id).put("entry_mapping_version","v1");
   JSONArray one=new JSONArray().put(new JSONObject().put("id",id).put("title","测试"));
   AtomicLong start=new AtomicLong(),received=new AtomicLong(),draw=new AtomicLong(),bubble=new AtomicLong();
   AtomicInteger requests=new AtomicInteger();
   CountDownLatch returned=new CountDownLatch(1);
   comments.api.remote=(method,request)->{
    if(!"comments/confirmed".equals(method)||!id.equals(request.optString("chapter")))throw new IOException(method);
    requests.incrementAndGet();SystemClock.sleep(delay);returned.countDown();return statistics;
   };
   android.view.ViewTreeObserver.OnDrawListener listener=()->{
    if(reader.busy||reader.surface.frame==null||!id.equals(reader.surface.frame.id))return;
    long elapsed=SystemClock.elapsedRealtime()-start.get();
    draw.compareAndSet(0,elapsed);
    if(!reader.surface.pages[1].counts.isEmpty())bubble.compareAndSet(0,elapsed);
   };
   ui(()->{
    reader.source=(b,ch)->{
     SystemClock.sleep(300);library.chapter(BOOK,ch,value);received.set(SystemClock.elapsedRealtime()-start.get());return value;
    };
    reader.directory=one;reader.chapters.clear();reader.layouts.clear();
    reader.surface.getViewTreeObserver().addOnDrawListener(listener);
    start.set(SystemClock.elapsedRealtime());reader.open(0,0);
   });
   until(()->draw.get()>0,"first chapter draw");
   ReaderSurface.Frame page=reader.surface.frame;int pos=reader.anchor;String op=version();
   if(!returned.await(8,TimeUnit.SECONDS))throw new AssertionError("missing stats request");
   until(()->bubble.get()>0,"bubble draw");
   ui(()->reader.surface.getViewTreeObserver().removeOnDrawListener(listener));
   ok(requests.get()==1&&page==reader.surface.frame&&pos==reader.anchor&&op.equals(version())
     &&comments.counts.size()==80,
     "cold ms delay="+delay+" body="+received+" draw="+draw+" bubbles="+bubble+" unchanged frame & progress");
  }
 }
 android.graphics.Bitmap renderPage(){
  ReaderSurface surface=reader.surface;
  android.graphics.Bitmap bitmap=android.graphics.Bitmap.createBitmap(surface.getWidth(),surface.getHeight(),android.graphics.Bitmap.Config.ARGB_8888);
  ui(()->surface.paintPage(new android.graphics.Canvas(bitmap),surface.pages[1]));
  return bitmap;
 }
 void overlayChecks(CountDownLatch gate)throws Exception{
  ReaderSurface surface=reader.surface;
  ReaderSurface.Frame original=surface.frame;
  ReaderPaginator layout=original.layout;
  ReaderPaginator.Fragment tail=layout.pages.get(0).fragments.get(0);
  android.graphics.RectF slot=layout.commentBubble(tail);
  int job=reader.layoutJob,anchor=reader.anchor;
  String op=version();
  ok(slot!=null&&comments.counts.isEmpty()&&surface.hitComment(slot.centerX(),slot.centerY())==-1,
     "pending paragraph reserves space without a fake count or click target");
  android.graphics.Bitmap before=renderPage();
  JSONObject wrong=new JSONObject(body.toString()).put("item_version","obsolete");
  JSONObject changed=new JSONObject(body.toString()).put("text","replaced");
  ui(()->{
   comments.deliver(body,new ParagraphSnapshot(wrong,statistics));
   comments.deliver(body,new ParagraphSnapshot(changed,statistics));
   comments.deliver(nextBody,new ParagraphSnapshot(nextBody,statistics));
  });
  ok(comments.current==null&&comments.counts.isEmpty(),"late wrong edition, different text and different chapter rejected");
  ui(()->surface.dragging=true);
  gate.countDown();
  until(()->comments.counts.size()==80,"counts arrive mid-drag");
  ok(surface.pages[1].counts.isEmpty()&&surface.pendingVisuals,"gesture keeps the page and touch map frozen");
  ui(()->{surface.dragging=false;surface.flushVisuals();});
  ok(surface.hitComment(slot.centerX(),slot.centerY())==0&&surface.pages[1].counts.get(0)==80L,
     "settlement enables exact paragraph click together with painting");
  android.graphics.Bitmap after=renderPage();
  ArrayList<android.graphics.RectF> visible=new ArrayList<>();
  for(ReaderPaginator.Fragment f:layout.pages.get(0).fragments){
   android.graphics.RectF r=layout.commentBubble(f);
   if(r!=null&&comments.counts.containsKey(f.paragraphStart)){
    if(surface.hitComment(r.centerX(),r.centerY())!=f.paragraphStart)throw new AssertionError("mismatched bubble");
    visible.add(r);
   }
  }
  int changedPixels=0,outside=0,covered=0;
  for(int y=(int)layout.top;y<layout.bottom;y++)for(int x=0;x<layout.width;x++){
   if(before.getPixel(x,y)==after.getPixel(x,y))continue;
   changedPixels++;
   boolean inside=false;
   for(android.graphics.RectF r:visible)if(r.contains(x,y))inside=true;
   if(!inside)outside++;
   if(before.getPixel(x,y)!=surface.pages[1].paper)covered++;
  }
  before.recycle();after.recycle();
  ok(changedPixels>0&&outside==0&&covered==0,"only confirmed bubble pixels change, visible="+visible.size()
     +" changed="+changedPixels+" outside="+outside+" covered="+covered);
  ok(surface.frame==original&&reader.layoutJob==job&&reader.anchor==anchor&&op.equals(version()),
     "no pagination, page replacement, anchor or sync operation on bubble delivery");
 }
 void chapterBubbles()throws Exception{
  String key=ParagraphCommentApi.key("stats",BOOK,CHAPTER,"v1","","");
  AtomicInteger requests=new AtomicInteger(),ahead=new AtomicInteger();
  CountDownLatch slow=new CountDownLatch(1),gate=new CountDownLatch(1);
  comments.api.remote=(method,request)->{
   if(!method.equals("comments/confirmed"))return remote(method,request);
   if(NEXT.equals(request.optString("chapter"))){ahead.incrementAndGet();return statistics;}
   int n=requests.incrementAndGet();
   if(n==1)gate.await(9,TimeUnit.SECONDS);
   if(n==2)slow.await(9,TimeUnit.SECONDS);
   return statistics;
  };
  ok(comments.counts.isEmpty()&&comments.current!=null,"confirmed empty chapter is cached");
  ui(()->reader.open(0,0));ready();
  ok(requests.get()==0&&ahead.get()==0,"fresh zero skips network and first page does not prefetch");
  comments.api.cache.getWritableDatabase().execSQL("UPDATE cache SET updated=1 WHERE k LIKE 'stats-v3:%'");
  ui(()->{comments.session.clear();comments.snapshots.clear();reader.open(0,0);});ready();
  overlayChecks(gate);
  ok(requests.get()==1&&reader.surface.frame.layout.reserved,"expired cache opens with fixed slots");
  ReaderPaginator layout=reader.surface.frame.layout;
  ReaderSurface.Frame displayed=reader.surface.frame;
  int originalAnchor=reader.anchor;
  int originalToken=reader.loadToken;
  ParagraphSnapshot expired=new ParagraphSnapshot(comments.current.metadata,comments.current.stats,1);
  comments.api.cache.getWritableDatabase().execSQL("UPDATE cache SET updated=1 WHERE k=?",new Object[]{key});
  ui(()->{
   comments.current=expired;comments.snapshots.put(CHAPTER,expired);comments.session.remember(body,expired);comments.online=()->false;
   callActivityOnPause(reader);callActivityOnResume(reader);
  });ready();
  ok(reader.loadToken==originalToken&&reader.surface.frame==displayed&&reader.anchor==originalAnchor,"unlock after expiry keeps original page without reopening");
  ok(comments.current==expired&&comments.counts.size()==80&&requests.get()==1,"offline unlock preserves visible bubbles");
  ui(()->{comments.online=()->true;callActivityOnPause(reader);callActivityOnResume(reader);});ready();
  ok(reader.loadToken==originalToken&&requests.get()==1&&comments.current==expired,"online unlock does not refresh expired bubbles");
  ui(()->{reader.commit(reader.adjacent(1));reader.commit(reader.adjacent(-1));comments.networkRecovered();});
  ok(reader.surface.frame.layout==layout&&requests.get()==1&&ahead.get()==0,"turning and network recovery never refresh the reading chapter");
  int last=layout.pages.size()-1;
  ui(()->reader.commit(new ReaderSurface.Frame(CHAPTER,"一",0,2,layout,last-1)));
  until(()->ahead.get()==1&&reader.layouts.get(1)!=null&&!reader.layouts.get(1).commentParagraphs.isEmpty(),"next chapter prepared near end");
  ui(()->reader.commit(reader.adjacent(1)));
  until(()->reader.adjacent(1)!=null,"chapter boundary ready");
  ui(()->{
   ReaderSurface.Frame chosen=reader.adjacent(1);
   ParagraphSnapshot selected=chosen.selected;
   comments.snapshots.put(NEXT,new ParagraphSnapshot(selected.metadata,selected.stats,1));
   reader.commit(chosen);
  });ready();
  ok(reader.index==1&&comments.current!=null&&comments.counts.size()==80,
     "expiry between gesture selection and commit cannot change the chosen target");
  ok(ahead.get()==1&&reader.index==1&&comments.counts.size()==80,"entry reuses prefetch");
  comments.api.cache.getWritableDatabase().execSQL("UPDATE cache SET updated=1 WHERE k=?",new Object[]{key});
  // The user stayed on A beyond five minutes. Returning from B must still be local.
  long[] times=new long[30];
  ui(()->{
   for(int i=0;i<times.length;i++){
    long t=SystemClock.elapsedRealtimeNanos();
    ReaderSurface.Frame prev=reader.adjacent(-1);
    if(prev==null)throw new AssertionError("expired previous chapter lost");
    reader.commit(prev);
    times[i]=(SystemClock.elapsedRealtimeNanos()-t)/1000;
    if(reader.index!=0||reader.surface.frame.layout!=layout||reader.surface.frame.pageIndex!=last
        ||comments.counts.size()!=80)throw new AssertionError("changed previous frame");
    reader.commit(reader.adjacent(1));
   }
  });
  Arrays.sort(times);
  ok(requests.get()==1&&ahead.get()==1&&reader.index==1,
    "30 expired round trips reuse both pages and never request stats, commit us median="+times[15]+" p95="+times[28]);
  JSONObject changed=new JSONObject(body.toString()).put("text","different");
  JSONObject newVersion=new JSONObject(body.toString()).put("item_version","v2");
  ok(comments.session.find(changed)==null&&comments.session.find(newVersion)==null,"visited state rejects changed text or version");
  ui(()->{
   comments.session.clear();
   comments.snapshots.remove(CHAPTER);
   reader.needChapter(-1);
  });
  long start=SystemClock.elapsedRealtime();ready();
  long elapsed=SystemClock.elapsedRealtime()-start;
  ok(reader.index==0&&elapsed<3000&&comments.counts.isEmpty()&&reader.surface.frame.layout.reserved,
    "backwards entry displays text before timeout without stale bubbles");
  int anchor=reader.anchor;String op=version();ReaderSurface.Frame before=reader.surface.frame;
  SystemClock.sleep(5300);
  ok(comments.attempt!=null&&comments.counts.isEmpty(),"five seconds never ends a healthy load");
  slow.countDown();until(()->comments.counts.size()==80,"late complete response");
  ok(reader.surface.frame==before&&reader.anchor==anchor&&op.equals(version()),"late response preserves frame and progress");
  ui(()->{callActivityOnPause(reader);callActivityOnResume(reader);});ready();
  ok(requests.get()==2&&comments.counts.size()==80&&reader.surface.frame==before&&reader.anchor==anchor,"unlock reuses late confirmed counts");
  ui(()->reader.open(0,0));ready();
  ok(requests.get()==2&&comments.counts.size()==80,"session remembers late completion");
  comments.api.cache.getWritableDatabase().delete("cache","k=?",new String[]{key});
  ui(()->{comments.session.clear();comments.snapshots.clear();reader.open(0,0);});ready();
  until(()->comments.counts.size()==80,"real reentry confirmed");
  ok(requests.get()==3&&comments.counts.size()==80,"real reentry requests missing snapshot");
  ui(()->reader.open(0,0));ready();
  ok(requests.get()==3,"reopening within five minutes reuses confirmed counts");
  comments.api.remote=this::remote;
  ReadingSession history=new ReadingSession(BOOK);
  history.remember(body,expired);
  for(int i=0;i<6;i++)history.remember(new JSONObject().put("id","id"+i).put("item_version","1").put("text","x"),null);
  ok(history.find(body)!=null&&history.find(body).bubbles==null&&history.find(newVersion)==null,
     "reclaimed history cannot attach an old mapping");
  ReadingSession local=new ReadingSession(BOOK);
  local.remember(body,comments.current);local.trim(0);
  comments.api.cache.getWritableDatabase().execSQL("UPDATE cache SET updated=1 WHERE k=?",new Object[]{key});
  local.restore(body,comments.api);
  ok(local.find(body)!=null&&local.find(body).bubbles!=null&&local.find(body).bubbles.counts.size()==80
      &&requests.get()==3,"evicted page restores confirmed bubbles locally without checking age or going online");
  local.trim(0);local.restore(changed,comments.api);
  ok(local.find(changed)==null,"disk recovery requires exact original text");
 }
 void networkWait()throws Exception{
  String key=ParagraphCommentApi.key("stats",BOOK,CHAPTER,"v1","","");
  comments.api.cache.getWritableDatabase().delete("cache","k=?",new String[]{key});
  AtomicBoolean connected=new AtomicBoolean(false);
  AtomicInteger calls=new AtomicInteger();
  comments.api.remote=(method,request)->{
   if(!"comments/confirmed".equals(method))return remote(method,request);
   if(calls.incrementAndGet()<=2)throw new IOException("online failure");
   return statistics;
  };
  ui(()->{comments.online=connected::get;comments.forget(CHAPTER);reader.open(0,0);});ready();
  ReaderSurface.Frame frame=reader.surface.frame;int anchor=reader.anchor;String op=version();
  SystemClock.sleep(5200);
  ui(()->comments.networkRecovered());
  ok(comments.attempt!=null&&comments.attempt.waitingForNetwork&&comments.attempt.failures==0
     &&frame.layout.reserved&&comments.counts.isEmpty()&&calls.get()==0,"offline wait survives old limit without requests or retries");
  ui(()->{connected.set(true);comments.networkRecovered();comments.networkRecovered();});
  until(()->comments.attempt!=null&&comments.attempt.failures==1,"first online failure");
  ui(()->{comments.networkRecovered();comments.wakeWaiting();});
  ok(calls.get()==1,"network callbacks never bypass API backoff");
  until(()->comments.attempt==null&&comments.counts.size()==80,"two online retries after long wait");
  ui(()->comments.networkRecovered());
  ok(calls.get()==3&&comments.counts.get(0)==80&&frame==reader.surface.frame&&reader.anchor==anchor&&op.equals(version()),
      "two retries preserved, no reload, no page replacement or progress write");
  comments.api.cache.getWritableDatabase().delete("cache","k=?",new String[]{key});
  ui(()->{connected.set(false);comments.forget(CHAPTER);reader.open(0,0);});ready();
  ParagraphComments.Attempt old=comments.attempt;
  ui(()->reader.open(1,0));ready();
  ok(old!=null&&!old.live()&&reader.index==1&&comments.session.find(body)==null,"leaving cancels the wait without caching a false empty chapter");
  ui(()->{connected.set(true);comments.networkRecovered();});
  ok(calls.get()==3,"reconnection cannot load the abandoned chapter");
  ui(()->reader.open(0,0));ready();
  until(()->comments.counts.size()==80,"revisited waiting chapter");
  ok(calls.get()==4&&reader.index==0,"reentry starts one new load");
  comments.api.remote=this::remote;
 }
 void interruptedEntry()throws Exception{
  String key=ParagraphCommentApi.key("stats",BOOK,CHAPTER,"v1","","");
  comments.api.cache.getWritableDatabase().delete("cache","k=?",new String[]{key});
  CountDownLatch started=new CountDownLatch(1),release=new CountDownLatch(1);
  AtomicInteger calls=new AtomicInteger();
  comments.api.remote=(method,request)->{
   if(!"comments/confirmed".equals(method))return remote(method,request);
   if(calls.incrementAndGet()==1){
    started.countDown();release.await(4,TimeUnit.SECONDS);
    return new JSONObject().put("0",999);
   }
   return statistics;
  };
  ui(()->{comments.forget(CHAPTER);reader.open(0,0);});ready();
  ok(started.await(3,TimeUnit.SECONDS)&&comments.counts.isEmpty(),"entry pending before background");
  ReaderSurface.Frame before=reader.surface.frame;int anchor=reader.anchor;String op=version();
  ui(()->callActivityOnPause(reader));
  release.countDown();
  ui(()->callActivityOnResume(reader));ready();
  until(()->comments.counts.size()==80,"interrupted entry recovers on original page");
  ok(calls.get()==2&&comments.counts.get(0)==80&&reader.surface.frame==before&&anchor==reader.anchor&&op.equals(version()),
      "resume recovers only interrupted bubbles, no stale response, page replacement or sync write");
  comments.api.remote=this::remote;
 }
 void progressive()throws Exception{
  String key=ParagraphCommentApi.key("stats",BOOK,CHAPTER,"v1","","");
  comments.api.cache.getWritableDatabase().delete("cache","k=?",new String[]{key});
  CountDownLatch release=new CountDownLatch(1);
  AtomicInteger streams=new AtomicInteger();
  comments.api.remote=new ParagraphCommentApi.Remote(){
   public Object call(String method,JSONObject request)throws Exception{return remote(method,request);}
   public void stream(JSONObject request,BackendClient.BubbleCall active,java.util.function.Consumer<JSONObject> receive)throws Exception{
    int round=streams.incrementAndGet();
    receive.accept(new JSONObject().put("counts",statistics).put("verifying",true));
    receive.accept(new JSONObject().put("counts",new JSONObject().put("0",80)).put("partial",true));
    if(round==2||round>=4&&round<=6)return; // transient EOF, then a persistent outage
    release.await(7,TimeUnit.SECONDS);
    receive.accept(new JSONObject().put("counts",statistics));
   }
  };
  ui(()->{comments.session.clear();comments.snapshots.clear();reader.open(0,0);});ready();
  until(()->comments.current!=null&&comments.current.partial,"first batch");
  ReaderPaginator layout=reader.surface.frame.layout;int anchor=reader.anchor;String op=version();
  ok(comments.counts.size()==1&&comments.counts.get(0)==80&&comments.api.cache.get(key)==null,
      "only exact batch is visible, no provisional or partial disk snapshot");
  CountDownLatch clicked=new CountDownLatch(1);
  comments.worker.enqueue(CommentExecutor.USER,()->true,clicked::countDown);
  ok(clicked.await(1,TimeUnit.SECONDS)&&release.getCount()==1,"foreground details do not wait for stream completion");
  SystemClock.sleep(5300);
  ok(comments.counts.size()==1&&streams.get()==1&&comments.attempt!=null,"still reading with an incomplete batch after five seconds");
  ui(()->reader.surface.dragging=true);
  release.countDown();
  until(()->comments.counts.size()==80,"complete batch");
  ok(reader.surface.pendingVisuals&&reader.surface.pages[1].counts.size()==1,"late batch stays invisible during gesture");
  ui(()->{reader.surface.dragging=false;reader.surface.flushVisuals();});
  ok(streams.get()==1&&!comments.current.partial&&comments.api.cache.get(key)!=null,"one stream commits only complete result");
  ok(layout==reader.surface.frame.layout&&reader.anchor==anchor&&op.equals(version()),"incremental overlay keeps pages and synchronized progress");
  comments.api.cache.getWritableDatabase().delete("cache","k=?",new String[]{key});
  ui(()->{comments.session.clear();comments.snapshots.clear();reader.open(0,0);});ready();
  until(()->streams.get()==3&&comments.attempt==null&&comments.current!=null&&!comments.current.partial,"retry without reentry");
  ok(comments.counts.size()==80&&comments.api.cache.get(key)!=null,"truncated stream resumes and saves complete result");
  comments.api.cache.getWritableDatabase().delete("cache","k=?",new String[]{key});
  ui(()->{comments.session.clear();comments.snapshots.clear();reader.open(0,0);});ready();
  until(()->comments.attempt==null&&comments.current!=null&&comments.current.partial,"truncated stream");
  ok(streams.get()==6,"persistent failure stops after two retries");
  ok(comments.counts.size()==1&&comments.api.cache.get(key)==null,"EOF preserves only the verified UI subset");
  ui(()->{comments.online=()->false;reader.open(0,0);});ready();
  ok(streams.get()==6&&comments.counts.size()==1&&reader.surface.frame.layout.reserved,"offline revisit retains partial layout");
  ui(()->{comments.online=()->true;reader.open(0,0);});ready();
  until(()->comments.current!=null&&!comments.current.partial,"next entry resumes");
  ok(streams.get()==7&&comments.counts.size()==80,"next entry completes an interrupted stream");
  comments.api.remote=this::remote;
 }
 void slowPrefetch()throws Exception{
  CountDownLatch heldStats=new CountDownLatch(1),started=new CountDownLatch(1);
  CountDownLatch oldStarted=new CountDownLatch(1),oldRelease=new CountDownLatch(1),oldDone=new CountDownLatch(1);
  AtomicInteger requests=new AtomicInteger();
  comments.api.cache.getWritableDatabase().execSQL("DELETE FROM cache WHERE k LIKE 'stats-v3:%'");
  comments.api.cache.put(ParagraphCommentApi.key("mapping",BOOK,NEXT,"","",""),nextBody);
  comments.api.cache.put(ParagraphCommentApi.key("mapping",BOOK,CHAPTER,"","",""),body);
  comments.api.remote=(method,request)->{
   if("comments/confirmed".equals(method)&&CHAPTER.equals(request.optString("chapter"))){
    oldStarted.countDown();oldRelease.await(10,TimeUnit.SECONDS);oldDone.countDown();return statistics;
   }
   if(!"comments/confirmed".equals(method)||!NEXT.equals(request.optString("chapter")))throw new IOException(method);
   requests.incrementAndGet();started.countDown();heldStats.await(9,TimeUnit.SECONDS);
   return new JSONObject().put("0",13);
  };
  ui(()->{
   reader.settings.commentPrefetch=false;
   comments.forget(CHAPTER);comments.forget(NEXT);reader.open(0,0);
  });ready();
  ok(oldStarted.await(3,TimeUnit.SECONDS),"slow active chapter started");
  ui(()->{
   comments.forget(NEXT);
   comments.window.entered();
   reader.chapters.put(1,nextBody);
   ReaderSurface.Frame f=reader.surface.frame;
   reader.commit(new ReaderSurface.Frame(CHAPTER,"一",0,2,f.layout,f.layout.pages.size()-1));
  });
  ok(started.await(3,TimeUnit.SECONDS)&&oldDone.getCount()==1&&comments.attempt!=null&&comments.ahead!=null,
     "next chapter starts at the last page while current stream is still active");
  ui(()->reader.needChapter(1));ready();
  ReaderSurface.Frame page=reader.surface.frame;
  ok(page.id.equals(NEXT)&&page.layout.reserved&&comments.counts.isEmpty()&&heldStats.getCount()==1,
     "turn joins pending prefetch without waiting for counts");
  ui(()->reader.commit(reader.adjacent(1)));
  ReaderSurface.Frame turned=reader.surface.frame;int anchor=reader.anchor;String op=version();
  oldRelease.countDown();oldDone.await(2,TimeUnit.SECONDS);waitForIdleSync();
  ok(comments.counts.isEmpty()&&comments.api.cache.get(ParagraphCommentApi.key("stats",BOOK,CHAPTER,"v1","",""))==null,
     "cancelled previous chapter cannot write to cache or change the new screen");
  heldStats.countDown();
  until(()->comments.current!=null,"joined prefetch after another page turn");
  ok(requests.get()==1&&comments.counts.size()==1&&comments.counts.get(0)==13L
     &&reader.surface.frame==turned&&reader.anchor==anchor&&op.equals(version()),"single request fills only the matched slot without undoing a page turn");
  ui(()->reader.commit(reader.adjacent(-1)));
  ok(reader.surface.frame.layout==page.layout&&reader.surface.pages[1].counts.size()==1,
     "return to first page retains fixed layout and sparse counts");
 }
 void imageSlots()throws Exception{
  ReaderSettings settings=new ReaderSettings(reader);
  settings.comments=true;settings.legacyLineSpacing=false;settings.spacingPercent=0;
  String text="一\n\n\ufffc\n\n末段";
  ReaderPaginator layout=new ReaderPaginator(text,"章节",720,1280,1.5f,1.5f,settings,Collections.emptyMap(),null,null,true);
  int slots=0;boolean image=false;
  for(ReaderPaginator.Page page:layout.pages)for(ReaderPaginator.Fragment part:page.fragments){
   android.graphics.RectF slot=layout.commentBubble(part);
   if(slot==null)continue;
   slots++;
   if(part.image!=null)image=layout.imageRect(part).bottom<slot.top;
   if(slot.bottom>layout.bottom+1||slot.right>layout.width)throw new AssertionError("slot outside content");
  }
  ok(slots==3&&image&&layout.text.equals(text),"tight spacing and image tails reserve space without changing offsets");
 }
 void pageAhead()throws Exception{
  ui(()->{reader.settings.commentPrefetch=true;reader.settings.save();});hold("0","c2");ui(()->comments.open(0));until(()->comments.displayed.size()==20&&count("0","c2")==1,"second page prefetch without scroll");
  ok(comments.cursor.equals("c2")&&comments.displayed.size()==20,"prefetch success/in-flight never advances panel cursor or rows");
  shot("01-first-page-next-in-flight");
  ui(()->{for(int i=0;i<12;i++)comments.load(false);});ok(count("0","c2")==1,"rapid repeated bottom loads reuse one in-flight cursor request");ok(comments.displayed.size()==20,"next-page loading leaves existing comments visible");
  release("0","c2");until(()->comments.displayed.size()==39&&count("0","c3")==1,"third page prefetch after second appended");until(()->comments.cache().cached(comments.scope(),"c3")!=null,"third page cached");
  ok(comments.cursor.equals("c3")&&comments.displayed.size()==39,"third page stays prepared until actual append");shot("02-next-page-ready");int callsBefore=count("0","c3");ui(()->comments.load(false));ok(comments.displayed.size()==58&&!comments.more,"cache hit immediately appends and deduplicates overlapping comment IDs");ok(count("0","c3")==callsBefore,"cached append starts no duplicate network request");Thread.sleep(100);ok(count("0","")==1&&count("0","c2")==1&&count("0","c3")==1,"last page stops lookahead at exactly one request per cursor");
  ui(()->{comments.dismiss();comments.open(0);});ok(comments.displayed.size()==20,"close/reopen shows cached first page immediately");
  ui(()->comments.load(false));JSONObject changed=response("0","");changed.getJSONArray("items").getJSONObject(0).put("id","new-first-comment");ui(()->comments.apply(changed,"",false));ok(comments.displayed.size()==20&&comments.cursor.equals("c2")&&comments.cache().cached(comments.scope(),"c2")==null&&comments.cache().cached(comments.scope(),"c3")==null,"first-page membership change discards old descendant pages even if cursor string is unchanged");comments.api.cache.put(comments.scope().key("c2"),response("0","c2"));comments.api.cache.put(comments.scope().key("c3"),response("0","c3"));
 }
 void shortList()throws Exception{shortParagraph="1";ui(()->comments.open(body.optJSONArray("paragraph_meta").optJSONObject(1).optInt("start")));until(()->comments.displayed.size()>=2&&count("1","c3")==1&&(!comments.more||comments.commentList.canScrollVertically(1)),"short list loads enough visible rows and prepares following page");ok(!comments.more||comments.commentList.canScrollVertically(1),"short list automatically fills visible region or reaches last page");ok(count("1","")==1&&count("1","c2")==1&&count("1","c3")==1,"automatic fill and lookahead keep each cursor single-flight");shortParagraph="";}
 void staleOffline()throws Exception{
  String root=ParagraphCommentApi.key("page",BOOK,CHAPTER,"v1","0","");comments.api.cache.getWritableDatabase().execSQL("UPDATE cache SET updated=1 WHERE k=?",new Object[]{root});offline=true;ui(()->comments.open(0));ok(comments.displayed.size()==20,"expired cached first page is visible before background refresh");until(()->comments.pageFailed,"offline refresh failure");ok(comments.displayed.size()==20&&comments.status.getText().toString().contains("缓存"),"refresh failure preserves displayed cache");ui(()->comments.load(false));ok(comments.displayed.size()==39,"offline cached next page remains browsable after refresh failure");
  offline=false;int before=count("0","");ui(()->comments.networkRecovered());until(()->count("0","")>before&&!comments.loading,"network recovery refreshes expired displayed page");ok(comments.displayed.size()==39,"network recovery refresh preserves already appended cached pages");ui(()->{comments.dismiss();comments.open(0);});ok(comments.displayed.size()==20,"expired cache refresh replaces same page without duplicates or advancing cursor");
 }
 void lateAndVersion()throws Exception{
  hold("2","");ui(()->comments.open(body.optJSONArray("paragraph_meta").optJSONObject(2).optInt("start")));ok(entered.get("2|").await(5,TimeUnit.SECONDS),"late request started");ui(()->comments.open(body.optJSONArray("paragraph_meta").optJSONObject(3).optInt("start")));release("2","");until(()->!comments.displayed.isEmpty()&&comments.paraId.equals("3"),"new paragraph receives own rows");ok(comments.displayed.get(0).optString("id").startsWith("3-"),"late old paragraph result cannot mutate new panel");
  CommentPages.Scope old=new CommentPages.Scope(BOOK,CHAPTER,"v1","2",body.getJSONArray("paragraph_meta").getJSONObject(2).getString("text"));ok(comments.cache().cached(old,"")!=null,"still valid late response is retained in its own cache");
  JSONObject changed=new JSONObject(body.toString()).put("item_version","v2");ui(()->{comments.metadataChanged(changed);});ok(comments.layer==null,"body version change closes obsolete pagination context");ui(()->comments.open(body.optJSONArray("paragraph_meta").optJSONObject(3).optInt("start")));until(()->!comments.displayed.isEmpty(),"new version first page");ok(comments.panelVersion.equals("v2")&&count("3","")>=2,"new version cannot consume old-version page cache");ui(()->{comments.dismiss();comments.metadataChanged(body);});
 }
 void nearby()throws Exception{
  ui(()->{reader.settings.commentPrefetch=false;reader.settings.save();comments.contentPrefetchChanged();});comments.worker.submit(()->{}).get(5,TimeUnit.SECONDS);calls.clear();comments.api.cache.getWritableDatabase().execSQL("DELETE FROM cache WHERE k LIKE 'page-v2:%'");
  ui(()->{reader.settings.commentPrefetch=true;reader.settings.save();comments.contentPrefetchChanged();});int end=reader.surface.frame.layout.pages.get(Math.min(2,reader.surface.frame.layout.pages.size()-1)).end;
  until(()->{for(int i=0;i<body.optJSONArray("paragraph_meta").length();i++){JSONObject p=body.optJSONArray("paragraph_meta").optJSONObject(i);if(p.optInt("start")<end&&count(Integer.toString(i),"")==0)return false;}return true;},"nearby three-page first pages");
  ok(count("0","")>0,"reading body prefetches nearby comment first page");int far=79;ok(count(Integer.toString(far),"")==0,"far paragraphs are not downloaded");
  ReaderSurface.Frame original=reader.surface.frame;ui(()->{comments.snapshots.put(NEXT,new ParagraphSnapshot(nextBody,statistics));reader.surface.setFrame(new ReaderSurface.Frame(original.id,original.title,original.chapterIndex,original.totalChapters,original.layout,original.layout.pages.size()-1));comments.nearby();});
  CommentPages.Scope nextScope=new CommentPages.Scope(BOOK,NEXT,"v1","0",nextBody.getJSONArray("paragraph_meta").getJSONObject(0).getString("text"));until(()->comments.cache().cached(nextScope,"")!=null,"near end prefetches next chapter beginning");CommentPages.Scope fourth=new CommentPages.Scope(BOOK,NEXT,"v1","3",nextBody.getJSONArray("paragraph_meta").getJSONObject(3).getString("text"));ok(comments.cache().cached(fourth,"")==null,"next chapter opening prefetch is bounded to three commented paragraphs");ui(()->{reader.surface.setFrame(original);comments.nearby();});
  ui(()->{reader.settings.commentPrefetch=false;reader.settings.save();comments.contentPrefetchChanged();});comments.worker.submit(()->{}).get(5,TimeUnit.SECONDS);int requests=calls.values().stream().mapToInt(AtomicInteger::get).sum();ui(()->comments.nearby());Thread.sleep(100);ok(calls.values().stream().mapToInt(AtomicInteger::get).sum()==requests,"opt-out stops queued nearby work and starts no new prefetch");ui(()->comments.open(0));until(()->!comments.displayed.isEmpty(),"manual cached comments while opt out");ok(comments.displayed.size()==20,"opt-out preserves active viewing and existing cache");ui(()->comments.dismiss());ok(maxActive==1,"all background/comment content requests use a single network lane");
 }
 void revalidate()throws Exception{
  invalidVersion=true;
  ui(()->comments.open(body.optJSONArray("paragraph_meta").optJSONObject(70).optInt("start")));
  until(()->comments.mappingStale,"server rejects obsolete next page");
  ok(comments.layer!=null&&comments.displayed.size()==20,"obsolete mapping cannot append rows");
  invalidVersion=false;
  int before=validations.get();
  ui(()->comments.footer.performClick());
  ok(comments.mappingStale&&before==validations.get(),"revalidation waits until entry");
  ui(()->reader.open(0,0));ready();
  ok(!comments.mappingStale&&validations.get()>before,"entry validates invalidated mapping");
 }
 static final class Isolated extends ContextWrapper{final File folder;Isolated(Context c){super(c);folder=new File(c.getCacheDir(),"comments-"+System.nanoTime());folder.mkdirs();}public Context getApplicationContext(){return this;}public File getDatabasePath(String name){return new File(folder,name);}public SQLiteDatabase openOrCreateDatabase(String name,int mode,SQLiteDatabase.CursorFactory factory){return SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name),factory);}public SQLiteDatabase openOrCreateDatabase(String name,int mode,SQLiteDatabase.CursorFactory factory,android.database.DatabaseErrorHandler handler){return SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name).getPath(),factory,handler);}}
 void cacheLimit()throws Exception{CommentStore cache=new CommentStore(new Isolated(getTargetContext()));try{char[] chars=new char[1024*1024];Arrays.fill(chars,'x');JSONObject blob=new JSONObject().put("text",new String(chars));for(int i=0;i<29;i++)cache.put("page-"+i,blob);ok(cache.get("page-0")!=null&&cache.get("page-1")!=null&&cache.get("page-28")!=null,"text cache retains 29 MiB under new 30 MiB limit");cache.getWritableDatabase().execSQL("UPDATE cache SET used=1000+CAST(SUBSTR(k,6) AS INTEGER)");cache.get("page-0");cache.put("page-29",blob);ok(cache.get("page-0")!=null&&cache.get("page-1")==null&&cache.get("page-28")!=null&&cache.get("page-29")!=null,"30 MiB cache evicts least recently used payload independently of image cache");try(Cursor c=cache.getReadableDatabase().rawQuery("SELECT SUM(bytes) FROM cache",null)){ok(c.moveToFirst()&&c.getLong(0)<=30L*1024*1024,"logical text cache payload stays within 30 MiB");}}finally{cache.close();}}
 void queueAndFailure()throws Exception{
  Context c=new Isolated(getTargetContext());LocalLibrary store=new LocalLibrary(c);ParagraphCommentApi api=new ParagraphCommentApi(c,store);CommentExecutor queue=new CommentExecutor();CommentPages pages=new CommentPages(api,queue);AtomicInteger attempts=new AtomicInteger();AtomicBoolean live=new AtomicBoolean(true);AtomicLong now=new AtomicLong(1000);pages.clock=now::get;api.remote=(m,b)->{attempts.incrementAndGet();throw new IOException("retry fixture");};CommentPages.Scope scope=new CommentPages.Scope("1","2","3","4","text");
  try{
   NetworkWork.readingRequests.incrementAndGet();ui(()->pages.request(scope,"",CommentExecutor.NEARBY,false,live::get,(v,e)->{}));Thread.sleep(150);ok(attempts.get()==0,"body/directory in-flight suppresses new background comment requests");NetworkWork.readingRequests.decrementAndGet();
   until(()->attempts.get()==1&&pages.failures.size()==1,"first prefetch failure");ui(()->pages.request(scope,"",CommentExecutor.NEARBY,false,live::get,(v,e)->{}));Thread.sleep(80);ok(attempts.get()==1,"prefetch failure cooldown suppresses immediate retry storms");
   for(int i=0;i<2;i++){now.addAndGet(20000);int expected=i+2;ui(()->pages.request(scope,"",CommentExecutor.NEARBY,false,live::get,(v,e)->{}));until(()->attempts.get()==expected,"bounded retry "+expected);}
   now.addAndGet(20000);ui(()->pages.request(scope,"",CommentExecutor.NEARBY,false,live::get,(v,e)->{}));Thread.sleep(80);ok(attempts.get()==3,"prefetch retries stop after three failed attempts");ui(()->pages.request(scope,"",CommentExecutor.USER,true,live::get,(v,e)->{}));until(()->attempts.get()==4,"explicit retry after cap");ok(attempts.get()==4,"user action can restart failed prefetch");
   ui(()->{pages.resetFailures();pages.request(scope,"",CommentExecutor.USER,false,live::get,(v,e)->{});});until(()->attempts.get()==5,"network recovery resets cooldown");ok(attempts.get()==5,"network recovery allows another attempt");
   live.set(false);ui(pages::prune);
   pages.clock=SystemClock::elapsedRealtime;AtomicBoolean autoLive=new AtomicBoolean(true);CommentPages.Scope automatic=new CommentPages.Scope("1","2","3","5","text");ui(()->pages.request(automatic,"",CommentExecutor.NEXT,false,autoLive::get,(v,e)->{}));until(()->attempts.get()==8,"automatic bounded backoff");Thread.sleep(200);ok(attempts.get()==8,"lookahead automatically retries with backoff and stops at the cap");autoLive.set(false);ui(pages::prune);
   List<String> order=Collections.synchronizedList(new ArrayList<>());CountDownLatch held=new CountDownLatch(1),start=new CountDownLatch(1);queue.enqueue(CommentExecutor.USER,()->true,()->{start.countDown();try{held.await(5,TimeUnit.SECONDS);}catch(InterruptedException ignored){}});if(!start.await(2,TimeUnit.SECONDS))throw new AssertionError("queue barrier");queue.enqueue(CommentExecutor.NEARBY,()->true,()->order.add("nearby"));queue.enqueue(CommentExecutor.NEXT,()->true,()->order.add("next"));queue.enqueue(CommentExecutor.USER,()->true,()->order.add("user"));held.countDown();queue.submit(()->{}).get(3,TimeUnit.SECONDS);until(()->order.size()==3,"priority jobs");ok(order.equals(Arrays.asList("user","next","nearby")),"foreground and one-page lookahead overtake nearby paragraph prefetch");
  }finally{live.set(false);if(NetworkWork.readingRequests.get()>0)NetworkWork.readingRequests.decrementAndGet();queue.shutdownNow();api.cache.close();store.close();}
 }
 void cleanup(){try{for(CountDownLatch latch:held.values())latch.countDown();if(reader!=null)ui(()->reader.finish());if(library!=null){SQLiteDatabase db=library.getWritableDatabase();db.beginTransaction();try{for(String table:new String[]{"books","progress","directories","chapters","bookmarks","library_updates","sync_state","sync_outbox","sync_deferred"})db.delete(table,(table.equals("books")?"id":"book")+"=?",new String[]{BOOK});db.setTransactionSuccessful();}finally{db.endTransaction();}library.close();}SyncEngine.activeBook="";}catch(Exception ignored){}}
 public void onStart(){SyncEngine engine=SyncEngine.get(getTargetContext());SyncEngine.Remote original=engine.remote;engine.remote=(path,body)->{if(path.endsWith("time"))return new JSONObject().put("server_time",System.currentTimeMillis());JSONArray ack=new JSONArray();for(int i=0;i<body.getJSONArray("operations").length();i++)ack.put(body.getJSONArray("operations").getJSONObject(i).getString("id"));return new JSONObject().put("ack",ack).put("changes",new JSONArray()).put("cursor",0).put("more",false);};Throwable failure=null;try{if(!Build.MODEL.contains("sdk"))throw new AssertionError("isolated emulator only");setup();if(measure)coldTrials();else{chapterBubbles();interruptedEntry();networkWait();progressive();int anchor=reader.anchor;String op=version();pageAhead();shortList();staleOffline();lateAndVersion();revalidate();nearby();ok(reader.anchor==anchor&&op.equals(version()),"all comment caching leaves chapter/character anchor and synchronized progress untouched");queueAndFailure();imageSlots();slowPrefetch();cacheLimit();}}catch(Throwable e){failure=e;}finally{cleanup();engine.remote=original;}Bundle b=new Bundle();b.putString("stream",failure==null?"PASS "+checks+" comment prefetch checks":"FAIL "+android.util.Log.getStackTraceString(failure));finish(failure==null?0:1,b);}
}
