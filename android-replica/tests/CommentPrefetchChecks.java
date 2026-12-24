package com.example.yuejie;

import android.app.*;import android.content.*;import android.database.*;import android.database.sqlite.*;import android.os.*;import org.json.*;import java.io.*;import java.util.*;import java.util.concurrent.*;import java.util.concurrent.atomic.*;

/** Deterministic real Android list/cache/worker checks. Never writes fixtures to the production server. */
public final class CommentPrefetchChecks extends Instrumentation {
 static final String BOOK="999991234567894",CHAPTER="996",NEXT="997";
 int checks;ReaderActivity reader;ParagraphComments comments;LocalLibrary library;
 final Map<String,AtomicInteger> calls=new ConcurrentHashMap<>();final Map<String,CountDownLatch> held=new ConcurrentHashMap<>(),entered=new ConcurrentHashMap<>();
 volatile boolean offline,invalidVersion;volatile String backendVersion="v1";volatile String shortParagraph="";final AtomicInteger validations=new AtomicInteger();final Set<String> fail=new HashSet<>();JSONObject body,nextBody,statistics;JSONArray directory;int active,maxActive;
 interface Condition{boolean get();}
 public void onCreate(Bundle args){super.onCreate(args);start();}
 void ui(Runnable work){runOnMainSync(work);waitForIdleSync();}
 void ok(boolean yes,String label){if(!yes)throw new AssertionError(label);checks++;Bundle b=new Bundle();b.putString("stream","PASS "+label+"\n");sendStatus(0,b);}
 void until(Condition condition,String label)throws Exception{long until=SystemClock.elapsedRealtime()+15000;while(SystemClock.elapsedRealtime()<until){boolean[] result={false};ui(()->result[0]=condition.get());if(result[0])return;Thread.sleep(20);}throw new AssertionError("Timeout: "+label);}
 int count(String p,String cursor){AtomicInteger value=calls.get(p+"|"+cursor);return value==null?0:value.get();}
 void shot(String name)throws Exception{waitForIdleSync();SystemClock.sleep(150);android.graphics.Bitmap image=getUiAutomation().takeScreenshot();File folder=new File(getTargetContext().getExternalFilesDir(null),"comment-prefetch-checks");folder.mkdirs();try(OutputStream out=new FileOutputStream(new File(folder,name+".png"))){image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out);}image.recycle();}
 void hold(String p,String cursor){String key=p+"|"+cursor;held.put(key,new CountDownLatch(1));entered.put(key,new CountDownLatch(1));}
 void release(String p,String cursor){CountDownLatch latch=held.remove(p+"|"+cursor);if(latch!=null)latch.countDown();}
 JSONObject content(String chapter)throws Exception{JSONArray paragraphs=new JSONArray(),meta=new JSONArray();StringBuilder text=new StringBuilder();for(int i=0;i<80;i++){if(i>0)text.append("\n\n");int start=text.length();String value="第"+i+"段，"+String.join("",Collections.nCopies(i==0?1:15,"正文与段评提前缓存应互不干扰，切换后仍保留原文位置。"));text.append(value);paragraphs.put(value);meta.put(new JSONObject().put("id",Integer.toString(i)).put("start",start).put("end",text.length()).put("text",value));}return new JSONObject().put("id",chapter).put("title","缓存回归").put("text",text.toString()).put("paragraphs",paragraphs).put("paragraph_meta",meta).put("paragraph_mapping",true).put("item_version","v1");}
 JSONObject response(String p,String cursor)throws Exception{int page=cursor.isEmpty()?0:cursor.equals("c2")?1:2;JSONArray items=new JSONArray();int size=p.equals(shortParagraph)?1:20;for(int i=0;i<size;i++){String text=p.equals(shortParagraph)?"短评论":String.join("",Collections.nCopies(12,"提前缓存评论内容，保持分页游标正确，不影响正文阅读。"));items.put(new JSONObject().put("id",p+"-"+(page*19+i)).put("name","作者"+i).put("text",text).put("likes",i).put("avatar","").put("images",new JSONArray()).put("create_timestamp",1700000000));}return new JSONObject().put("schema",3).put("items",items).put("cursor",page==0?"c2":page==1?"c3":"").put("more",page<2);}
 Object remote(String method,JSONObject request)throws Exception{if(method.equals("comments/metadata")){validations.incrementAndGet();return new JSONObject(body.toString()).put("item_version",backendVersion);}if(method.equals("comments/stats"))return statistics;if(!method.equals("comments/page"))throw new AssertionError("unexpected remote "+method);String p=request.getString("paragraph"),cursor=request.optString("cursor"),key=p+"|"+cursor;calls.computeIfAbsent(key,k->new AtomicInteger()).incrementAndGet();synchronized(this){active++;maxActive=Math.max(maxActive,active);}try{CountDownLatch latch=held.get(key);if(latch!=null){entered.get(key).countDown();if(!latch.await(12,TimeUnit.SECONDS))throw new IOException("fixture timeout");}if(offline||fail.contains(key))throw new IOException("controlled offline");if(invalidVersion&&!cursor.isEmpty())throw new IOException("正文版本已更新，请重新打开段评");return response(p,cursor);}finally{synchronized(this){active--;}}}
 void ready()throws Exception{until(()->reader!=null&&!reader.busy&&reader.surface.frame!=null,"reader ready");}
 String version(){try(Cursor c=library.getReadableDatabase().rawQuery("SELECT op FROM sync_state WHERE kind='progress' AND book=?",new String[]{BOOK})){return c.moveToFirst()?c.getString(0):"";}}
 void setup()throws Exception{
  Context c=getTargetContext();library=new LocalLibrary(c);if(!library.books(false).isEmpty()||LibrarySync.pending(library.getReadableDatabase()).length()!=0)throw new AssertionError("requires empty isolated emulator app");
  c.getSharedPreferences("ReaderActivity",0).edit().putBoolean("reader_v2",true).putInt("font",20).putInt("line_spacing_percent",40).putBoolean("paragraph_comments",true).putBoolean("comment_content_prefetch",false).commit();
  body=content(CHAPTER);nextBody=content(NEXT);statistics=new JSONObject();for(int i=0;i<80;i++)statistics.put(Integer.toString(i),80);
  library.add(new Book(new JSONObject().put("book_id",BOOK).put("book_name","Offline comment fixture").put("author","Test")));directory=new JSONArray().put(new JSONObject().put("id",CHAPTER).put("title","一")).put(new JSONObject().put("id",NEXT).put("title","二"));library.directory(BOOK,directory);library.chapter(BOOK,CHAPTER,body);library.chapter(BOOK,NEXT,nextBody);library.progress(BOOK,CHAPTER,0,0,2,"一");
  CommentStore cache=new CommentStore(c);for(JSONObject value:new JSONObject[]{body,nextBody}){cache.put(ParagraphCommentApi.key("mapping",BOOK,value.getString("id"),"","",""),value);cache.put(ParagraphCommentApi.key("stats",BOOK,value.getString("id"),"v1","",""),value==body?new JSONObject():statistics);}cache.close();
  c.getSharedPreferences("page_metadata",0).edit().putString(BOOK,new JSONArray().put(new JSONObject().put("id",CHAPTER).put("word_count",body.getString("text").length())).put(new JSONObject().put("id",NEXT).put("word_count",nextBody.getString("text").length())).toString()).commit();
  reader=(ReaderActivity)startActivitySync(new Intent(c,ReaderActivity.class).putExtra("book_id",BOOK).putExtra("book_name","Comments fixture").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));ui(()->{reader.directorySource=(b,f)->directory;reader.source=(b,ch)->library.chapter(b,ch);});ready();until(()->reader.comments.metadata!=null&&reader.comments.stats!=null,"cached mapping");comments=reader.comments;comments.worker.submit(()->{}).get(5,TimeUnit.SECONDS);ui(()->comments.cancelRetry());comments.api.remote=this::remote;SyncEngine engine=SyncEngine.get(c);engine.schedule(0);engine.worker.submit(()->{}).get(5,TimeUnit.SECONDS);
 }
 void recoverBubbles()throws Exception{
  String map=ParagraphCommentApi.key("mapping",BOOK,CHAPTER,"","","");
  String statsKey=ParagraphCommentApi.key("stats",BOOK,CHAPTER,"v1","","");
  comments.api.cache.remove(map);comments.api.cache.remove(statsKey);
  AtomicInteger metadataCalls=new AtomicInteger(),statsCalls=new AtomicInteger();
  comments.api.remote=(method,request)->{
   if(NEXT.equals(request.optString("chapter"))&&method.equals("comments/stats"))return statistics;
   if(method.equals("comments/metadata")&&metadataCalls.incrementAndGet()==1)throw new IOException("temporary empty body");
   if(method.equals("comments/stats")&&statsCalls.incrementAndGet()==1)throw new IOException("temporary empty stats");
   return remote(method,request);
  };
  ui(()->{comments.snapshots.clear();comments.chapterCounts.clear();comments.retry();});
  until(()->!comments.error.isEmpty(),"first mapping error");
  ui(()->comments.networkRecovered());
  until(()->statsCalls.get()>1&&comments.counts.size()==80&&reader.surface.frame.layout.commentParagraphs.size()==80,"automatic recovery after metadata and stats failures");
  ok(metadataCalls.get()==2&&statsCalls.get()==2,"network recovery and timed retry restore bubbles without reopening chapter");
  comments.api.remote=this::remote;
 }
 void everyPage()throws Exception{
  String key=ParagraphCommentApi.key("stats",BOOK,CHAPTER,"v1","","");
  CommentStore cache=comments.api.cache;
  cache.put(key,statistics);
  AtomicInteger requests=new AtomicInteger();
  CountDownLatch release=new CountDownLatch(1);
  boolean stable=reader.settings.einkStable;
  comments.api.remote=(method,request)->{
   if(NEXT.equals(request.optString("chapter"))&&method.equals("comments/stats"))return statistics;
   if(!method.equals("comments/stats"))return remote(method,request);
   int n=requests.incrementAndGet();
   if(n==1)release.await(10,TimeUnit.SECONDS);
   if(n==2)throw new IOException("temporary offline");
   return new JSONObject(statistics.toString()).put("0",80+n);
  };
  ui(()->{reader.settings.einkStable=true;callActivityOnPause(reader);callActivityOnResume(reader);});
  until(()->requests.get()==1,"resume refresh despite fresh positive cache");
  ok(Long.valueOf(80).equals(reader.surface.pages[1].counts.get(0))&&!reader.busy,"cached bubble stays visible while resume request is pending");
  ui(()->{for(int i=0;i<3;i++){reader.commit(reader.adjacent(1));reader.commit(reader.adjacent(-1));}});
  ok(reader.surface.frame.pageIndex==0&&!reader.busy&&requests.get()==1,"six rapid turns complete while the backend is blocked");
  release.countDown();
  until(()->Long.valueOf(81).equals(reader.surface.pages[1].counts.get(0)),"latest count rendered in stable mode");
  ReaderSurface.Frame initial=reader.surface.frame;
  int revision=reader.revision;
  JSONObject partial=new JSONObject().put("0",81);
  ui(()->{comments.setStats(partial);reader.commit(reader.adjacent(1));});
  int middle=reader.anchor;String middleOp=version();
  ui(()->{comments.setStats(new JSONObject());comments.setStats(statistics);});
  comments.worker.submit(()->{}).get(5,TimeUnit.SECONDS);
  ok(requests.get()==1,"same-chapter turns reuse one request");
  ok(reader.surface.frame.layout==initial.layout&&reader.revision==revision&&!reader.busy,"removing and restoring slots never repaginates");
  ok(middle>0&&reader.anchor==middle&&middleOp.equals(version()),"mid-chapter updates keep exact offset and sync operation");
  ui(()->reader.open(reader.index,0));ready();
  until(()->comments.pendingRetry!=null,"failed same-chapter reopen");
  ok(requests.get()==2&&Long.valueOf(81).equals(comments.counts.get(0)),"failed reopen retains cache");
  until(()->Long.valueOf(83).equals(comments.counts.get(0)),"retry after failed request");
  ui(()->{reader.settings.einkStable=stable;reader.reflow();});ready();
  comments.worker.enqueue(CommentExecutor.NEARBY,()->true,()->{}).get(5,TimeUnit.SECONDS);
  ok(requests.get()==3,"repagination does not cause a refresh loop");
  comments.api.remote=this::remote;
 }
 void stayOnPage()throws Exception{
  AtomicInteger calls=new AtomicInteger();
  boolean stable=reader.settings.einkStable;
  JSONObject partial=new JSONObject(statistics.toString());partial.remove("0");
  long[] time=new long[2];
  comments.api.remote=(method,request)->{
   if(NEXT.equals(request.optString("chapter"))&&method.equals("comments/stats"))return statistics;
   if(!method.equals("comments/stats"))return remote(method,request);
   if(!request.optBoolean("include_verification"))throw new AssertionError("missing verification flag");
   int n=calls.incrementAndGet();
   if(n<=2)time[n-1]=SystemClock.elapsedRealtime();
   return new JSONObject().put("counts",n==1?partial:statistics).put("verifying",n==1||n==3||n==5||n==6||n==7);
  };
  ui(()->{reader.settings.einkStable=true;comments.retry();});
  until(()->calls.get()==1&&!reader.busy&&comments.counts.size()==79&&!reader.surface.pages[1].counts.containsKey(0),"provisional bubbles");
  int anchor=reader.anchor;String op=version();
  until(()->calls.get()==2&&!reader.busy&&Long.valueOf(80).equals(reader.surface.pages[1].counts.get(0)),"idle bubble restored");
  ok(time[1]-time[0]>=1900&&reader.surface.frame.pageIndex==0&&reader.anchor==anchor&&op.equals(version()),"idle follow-up after two seconds restores bubble and preserves progress");
  ok(reader.surface.frame.layout.commentBubble(reader.surface.frame.layout.pages.get(0).fragments.get(0))!=null,"restored stable bubble is tappable");
  String key=ParagraphCommentApi.key("stats",BOOK,CHAPTER,"v1","","");
  ok(comments.api.cache.get(key).value.length()==80&&!comments.api.cache.get(key).value.has("verifying"),"only counts persisted");
  ui(()->reader.commit(reader.adjacent(1)));
  ok(calls.get()==2,"page turn did not refresh chapter statistics");
  ui(()->comments.retry());
  until(()->calls.get()==3,"explicit chapter refresh provisional");
  comments.worker.submit(()->{}).get(5,TimeUnit.SECONDS);waitForIdleSync();
  long generation=reader.surface.pages[1].generation;
  int revision=reader.revision;
  until(()->calls.get()==4,"unchanged verification");
  Thread.sleep(250);
  ok(reader.surface.pages[1].generation==generation&&reader.revision==revision,"identical verification does not redraw or reflow");
  ui(()->reader.commit(reader.adjacent(-1)));
  Thread.sleep(2200);
  ok(calls.get()==4,"settled chapter stops requesting");
  ui(()->comments.retry());
  until(()->calls.get()==5,"provisional before pause");
  Thread.sleep(150);
  ui(()->callActivityOnPause(reader));
  Thread.sleep(2300);
  ok(calls.get()==5,"paused reader cancels pending verification");
  ui(()->callActivityOnResume(reader));
  until(()->calls.get()==8,"slow verification finishes without page turn");
  ok(reader.anchor==anchor,"slow verification preserves anchor");
  comments.api.remote=this::remote;
  ui(()->reader.settings.einkStable=stable);
 }
 void lateBubbles()throws Exception{
  boolean stable=reader.settings.einkStable;
  int anchor=reader.anchor;
  String progress=version();
  ReaderSurface.Frame before=reader.surface.frame;int revision=reader.revision;
  ok(reader.surface.frame.layout.commentParagraphs.isEmpty(),"first layout has no bubbles");
  comments.api.cache.put(ParagraphCommentApi.key("stats",BOOK,CHAPTER,"v1","",""),statistics);
  ui(()->{reader.settings.einkStable=true;comments.setStats(statistics);});ready();
  ok(reader.surface.frame==before&&reader.revision==revision&&!reader.busy,"late stats keep the displayed frame");
  ok(reader.surface.pages[1].counts.isEmpty(),"late bubbles wait for the next chapter entry");
  ok(reader.anchor==anchor&&progress.equals(version()),"first page position and progress stay unchanged");
  ui(()->{reader.settings.einkStable=stable;reader.open(reader.index,anchor);});ready();
  until(()->reader.surface.frame.layout.commentParagraphs.size()==80&&reader.surface.pages[1].counts.containsKey(0),"reopen uses cached bubble slots");
  ReaderPaginator layout=reader.surface.frame.layout;
  ok(layout.commentBubble(layout.pages.get(0).fragments.get(0))!=null,"prepared bubbles have hit targets");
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
  JSONObject changed=new JSONObject(body.toString()).put("item_version","v2");ui(()->{comments.metadataChanged(changed);comments.setStats(statistics);});ok(comments.layer==null,"body version change closes obsolete pagination context");ui(()->comments.open(body.optJSONArray("paragraph_meta").optJSONObject(3).optInt("start")));until(()->!comments.displayed.isEmpty(),"new version first page");ok(comments.panelVersion.equals("v2")&&count("3","")>=2,"new version cannot consume old-version page cache");ui(()->{comments.dismiss();comments.metadataChanged(body);comments.setStats(statistics);});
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
 void revalidate()throws Exception{invalidVersion=true;backendVersion="v2";ui(()->comments.open(body.optJSONArray("paragraph_meta").optJSONObject(70).optInt("start")));until(()->comments.mappingStale,"server rejects old-version next page");ok(comments.layer!=null&&comments.displayed.size()==20,"version failure stops prefetch but preserves already displayed comments");String cursor=comments.cursor;ui(()->comments.load(false));ok(comments.cursor.equals(cursor)&&comments.footer.getText().toString().contains("重新验证"),"invalid version cannot advance old pagination and exposes revalidation");invalidVersion=false;ui(()->comments.footer.performClick());until(()->comments.metadata!=null&&comments.version.equals("v2"),"mapping revalidated after server version change");ok(validations.get()>0,"revalidation invalidates old mapping cache and requests current mapping");ui(()->comments.open(body.optJSONArray("paragraph_meta").optJSONObject(70).optInt("start")));until(()->!comments.displayed.isEmpty(),"new-version comments reopened");ok(comments.panelVersion.equals("v2"),"reopened panel uses only current version cache keys");ui(()->comments.dismiss());}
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
 public void onStart(){SyncEngine engine=SyncEngine.get(getTargetContext());SyncEngine.Remote original=engine.remote;engine.remote=(path,body)->{if(path.endsWith("time"))return new JSONObject().put("server_time",System.currentTimeMillis());JSONArray ack=new JSONArray();for(int i=0;i<body.getJSONArray("operations").length();i++)ack.put(body.getJSONArray("operations").getJSONObject(i).getString("id"));return new JSONObject().put("ack",ack).put("changes",new JSONArray()).put("cursor",0).put("more",false);};Throwable failure=null;try{if(!Build.MODEL.contains("sdk"))throw new AssertionError("isolated emulator only");setup();lateBubbles();recoverBubbles();everyPage();stayOnPage();int anchor=reader.anchor;String op=version();pageAhead();shortList();staleOffline();lateAndVersion();revalidate();nearby();ok(reader.anchor==anchor&&op.equals(version()),"all comment caching leaves chapter/character anchor and synchronized progress untouched");queueAndFailure();cacheLimit();}catch(Throwable e){failure=e;}finally{cleanup();engine.remote=original;}Bundle b=new Bundle();b.putString("stream",failure==null?"PASS "+checks+" comment prefetch checks":"FAIL "+android.util.Log.getStackTraceString(failure));finish(failure==null?0:1,b);}
}
