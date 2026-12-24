package com.example.yuejie;
import android.graphics.Color;import android.view.*;import android.widget.*;import org.json.*;import java.util.*;import java.util.concurrent.*;import static com.example.yuejie.PaperUi.*;
/** Owns requests and overlays; the current chapter layout never depends on late responses. */
final class ParagraphComments {
 final ReaderActivity a;ParagraphCommentApi api;final CommentExecutor worker=new CommentExecutor();CommentPages pages;
 String chapterId="",version="",attached="",error="",paraId="",paraText="",cursor="";JSONObject metadata,stats;final Map<Integer,Long> counts=new HashMap<>();final Map<String,Map<Integer,Long>> chapterCounts=new ConcurrentHashMap<>();final Map<String,ParagraphSnapshot> snapshots=new ConcurrentHashMap<>();volatile int generation,panelGeneration;volatile boolean closed;boolean loading,more,cacheOnly;FrameLayout layer,imageLayer;LinearLayout panel,rows;ListView commentList;BaseAdapter adapter;final List<JSONObject> displayed=new ArrayList<>();TextView status,footer,emptyState;final Set<String> seen=new HashSet<>();final List<String> imageUrls=new ArrayList<>();Future<?> task;
 ParagraphComments(ReaderActivity a){this.a=a;api=new ParagraphCommentApi(a,a.library);pages=new CommentPages(api,worker);registerNetwork();}
 final CommentExecutor warmer=worker;
 volatile int warmGeneration;String warmWindow="";
 volatile int nearbyGeneration;String nearbyWindow="";Future<?> warmTask;
 android.net.ConnectivityManager network;android.net.ConnectivityManager.NetworkCallback networkCallback;
 void networkRecovered(){if(closed||!a.foreground)return;if(a.revisions!=null)a.revisions.check(false,false);cache().resetFailures();if(pendingRetry!=null)resumeRetry();if(layer!=null){pageFailed=false;for(String requested:new ArrayList<>(panelPages.keySet())){CommentStore.Entry entry=cache().cached(scope(),requested);if(entry==null||entry.stale){retryPage(requested);return;}}if(displayed.isEmpty())load(false);else ensureAhead();}else nearby();}
 void registerNetwork(){try{network=(android.net.ConnectivityManager)a.getSystemService(android.content.Context.CONNECTIVITY_SERVICE);networkCallback=new android.net.ConnectivityManager.NetworkCallback(){public void onAvailable(android.net.Network n){NovelApi.MAIN.post(()->networkRecovered());}};network.registerDefaultNetworkCallback(networkCallback);}catch(Exception ignored){}}
 void unregisterNetwork(){try{if(network!=null&&networkCallback!=null)network.unregisterNetworkCallback(networkCallback);}catch(Exception ignored){}}
 void contentPrefetchChanged(){nearbyGeneration++;nearbyWindow="";stopWarm();cache().prune();warmUpcoming();if(a.settings.commentPrefetch){if(layer!=null)ensureAhead();else nearby();}}
 boolean mappingStale;
 void metadataChanged(JSONObject value){String next=value.optString("item_version");if(layer!=null&&!panelVersion.equals(next))dismiss();metadata=value;version=next;mappingStale=false;}
 boolean versionProblem(Exception error){String message=error==null?"":error.getMessage();return message!=null&&(message.contains("正文版本")||message.contains("正文已更新")||message.contains("映射不一致"));}
 void mappingInvalid(String id){if(!id.equals(chapterId))return;a.revisions.mismatch(id);cancelVerification();mappingStale=true;stopWarm();snapshots.remove(id);chapterCounts.remove(id);api.cache.remove(ParagraphCommentApi.key("mapping",a.bookId,id,"","",""));cache().prune();if(layer!=null){loading=false;pageFailed=true;status.setText("正文版本已变化 · 请重新验证段评");footer.setText("点击重新验证");footer.setOnClickListener(view->{dismiss();retry();});}}
 void nearby(){
  if(closed||mappingStale||layer!=null||!a.foreground||!a.settings.comments||!a.settings.commentPrefetch||a.surface==null||a.surface.frame==null||a.chapter==null)return;
  ReaderSurface.Frame frame=a.surface.frame;int at=frame.pageIndex,end=Math.min(frame.layout.pages.size()-1,at+2);ReaderPaginator.Page first=frame.layout.pages.get(at),last=frame.layout.pages.get(end);
  String window=chapterId+":"+version+":"+at+":"+a.index+":"+first.start+":"+last.end;if(!window.equals(nearbyWindow)){nearbyGeneration++;nearbyWindow=window;}final int token=nearbyGeneration;
  ParagraphSnapshot current=snapshots.get(chapterId);if(current!=null&&current.matches(a.chapter))nearbyPages(current,first.start,last.end,Integer.MAX_VALUE,token);
  if(end==frame.layout.pages.size()-1&&a.directory!=null&&a.index+1<a.directory.length()){String next=a.chapterId(a.index+1);ParagraphSnapshot snapshot=snapshots.get(next);JSONObject body=a.library.chapter(a.bookId,next);if(snapshot!=null&&body!=null&&snapshot.matches(body))nearbyPages(snapshot,0,Integer.MAX_VALUE,3,token);}
  cache().prune();
 }
 void nearbyPages(ParagraphSnapshot snapshot,int start,int end,int limit,int token){
  JSONArray paragraphs=snapshot.metadata.optJSONArray("paragraph_meta");String chapter=snapshot.metadata.optString("id"),v=snapshot.metadata.optString("item_version");int selected=0;
  for(int i=0;paragraphs!=null&&i<paragraphs.length()&&selected<limit;i++){JSONObject p=paragraphs.optJSONObject(i);if(p==null||p.optInt("end",-1)<=start||p.optInt("start",Integer.MAX_VALUE)>=end||snapshot.stats.optLong(p.optString("id"))<=0)continue;selected++;CommentPages.Scope scope=new CommentPages.Scope(a.bookId,chapter,v,p.optString("id"),p.optString("text"));CommentStore.Entry ready=cache().cached(scope,"");if(ready!=null&&!ready.stale)continue;
   cache().request(scope,"",CommentExecutor.NEARBY,false,()->!closed&&token==nearbyGeneration&&layer==null&&a.foreground&&a.settings.comments&&a.settings.commentPrefetch,(value,error)->{});
  }
 }
 // Disk reads run only on IO/typesetting workers. The UI consumes immutable snapshots.
 Map<Integer,Long> cachedCounts(JSONObject body){
  ParagraphSnapshot value=ParagraphSnapshot.cached(api,a.bookId,body);String id=body.optString("id");
  if(value!=null){snapshots.put(id,value);chapterCounts.put(id,value.counts);return value.counts;}
  snapshots.remove(id);chapterCounts.remove(id);return Collections.emptyMap();
 }
 // Called on the typesetter only. Use the prepared snapshot immediately, including
 // cached zero counts. On a cold jump give the comment lane a bounded head start.
 Map<Integer,Long> openingCounts(JSONObject body){
  Map<Integer,Long> cached=cachedCounts(body);
  if(snapshots.containsKey(body.optString("id"))||closed||!SyncEngine.online(a))return cached;
  int token=warmGeneration;
  String id=body.optString("id");
  long deadline=android.os.SystemClock.elapsedRealtime()+2000;
  try{
   for(int attempt=0;attempt<2&&warmValid(token);attempt++){
    CompletableFuture<Boolean> verifying=new CompletableFuture<>();
    worker.enqueue(CommentExecutor.NEXT,()->warmValid(token)&&!verifying.isCancelled(),()->{
     boolean pending=false;
     try{
      JSONObject meta=api.metadata(a.bookId,id,()->warmValid(token));
      if(warmValid(token)&&body.optString("text").equals(meta.optString("text")))
       pending=api.readStats(a.bookId,id,meta.getString("item_version"),()->warmValid(token)).verifying;
     }catch(Exception ignored){} // Attach owns recovery after a failed or slow request.
     finally{verifying.complete(pending);}
    });
    try{
     if(!verifying.get(Math.max(0,deadline-android.os.SystemClock.elapsedRealtime()),TimeUnit.MILLISECONDS))break;
    }finally{verifying.cancel(false);}
    if(attempt!=0||deadline-android.os.SystemClock.elapsedRealtime()<1250)break;
    Thread.sleep(1100); // Server confirms a cold response after one second, off the UI and network lanes.
   }
  }catch(InterruptedException e){Thread.currentThread().interrupt();}
  catch(ExecutionException|TimeoutException|CancellationException|RejectedExecutionException ignored){}
  return cachedCounts(body);
 }
 void stopWarm(){warmGeneration++;nearbyGeneration++;warmWindow="";nearbyWindow="";cache().prune();}
 boolean warmed;
 void warmUpcoming(){
  if(closed||!a.foreground||!a.settings.comments||a.directory==null){stopWarm();return;}
  List<String> targets=new ArrayList<>();for(int n=1;n<=1&&a.index+n<a.directory.length();n++)targets.add(a.chapterId(a.index+n));
  String window=targets.toString();if(!window.equals(warmWindow)){warmGeneration++;warmWindow=window;warmed=false;}
  else if(warmed||warmTask!=null&&!warmTask.isDone()){nearby();return;}
  final int token=warmGeneration;pages.prune();
  Set<String> keep=new HashSet<>(targets);keep.add(a.chapterId(a.index));if(a.index>0)keep.add(a.chapterId(a.index-1));snapshots.keySet().retainAll(keep);chapterCounts.keySet().retainAll(keep);
  if(!targets.isEmpty())warmCounts(token,targets.get(0),0);
 }
 void warmCounts(int token,String id,int attempt){
  if(!warmValid(token)||!a.foreground||!a.settings.comments)return;
  warmTask=warmer.enqueue(CommentExecutor.NEXT,()->warmValid(token)&&a.foreground&&a.settings.comments,()->{
   JSONObject body=a.library.chapter(a.bookId,id);
   if(body==null)return; // Chapter prefetch calls warmUpcoming on completion.
   if(attempt==0){
    ParagraphSnapshot old=ParagraphSnapshot.cached(api,a.bookId,body);
    if(old!=null)publishWarm(token,id,old);
   }
   boolean again;
   try{
    JSONObject meta=api.metadata(a.bookId,id,()->warmValid(token));
    if(!warmValid(token)||!body.optString("text").equals(meta.optString("text")))return;
    ParagraphCommentApi.Stats result=api.readStats(a.bookId,id,meta.getString("item_version"),()->warmValid(token));
    if(!warmValid(token))return;
    publishWarm(token,id,new ParagraphSnapshot(meta,result.counts));
    again=result.verifying;
   }catch(Exception failed){again=true;}
   final boolean retry=again&&attempt<CHECK_DELAYS.length;
   NovelApi.MAIN.post(()->{
    if(!warmValid(token))return;
    warmed=true;
    if(retry)a.handler.postDelayed(()->warmCounts(token,id,attempt+1),CHECK_DELAYS[attempt]);
   });
  });
 }
 boolean warmValid(int token){return !closed&&token==warmGeneration;}
 void publishWarm(int token,String id,ParagraphSnapshot value){NovelApi.MAIN.post(()->{if(!warmValid(token)||!a.foreground||!a.settings.comments)return;for(JSONObject body:a.chapters.values())if(id.equals(body.optString("id"))&&!value.matches(body))return;
  snapshots.put(id,value);Map<Integer,Long> previous=chapterCounts.put(id,value.counts);
  if(id.equals(chapterId)&&value.matches(a.chapter)){metadataChanged(value.metadata);setStats(value.stats);}
  if(!id.equals(chapterId)&&(previous==null||!previous.keySet().equals(value.counts.keySet())))a.neighborCommentsChanged(id);
  nearby();
 });}
 void applyCached(JSONObject data){if(!a.settings.comments||data==null||!data.optString("id").equals(chapterId))return;ParagraphSnapshot value=snapshots.get(chapterId);if(value!=null&&value.matches(data)){metadataChanged(value.metadata);setStats(value.stats);}}
 // Reopening a chapter refreshes counts. Turning a page within it does not.
 int waitingForMapping;
 void attach(JSONObject data){attach(data,false);}
 void attach(JSONObject data,boolean entered){
  if(closed||!a.foreground||data==null)return;
  String id=data.optString("id");
  if(id.equals(attached)){
   if(entered&&a.settings.comments){
    if(mappingStale){retry();return;}
    if(waitingForMapping>0){
     waitingForMapping++;
     if(pendingRetry!=null)resumeRetry();
    }else{
     cancelRetry();
     loadStats(generation,id);
    }
   }
   nearby();return;
  }
  cancelVerification();cancelRetry();dismiss();attached=id;chapterId=id;metadata=null;stats=null;version="";mappingStale=false;counts.clear();error="";int token=++generation;if(task!=null)task.cancel(false);
  if(!a.settings.comments){stopWarm();a.surface.invalidate();return;}
  ParagraphSnapshot memory=snapshots.get(id);if(memory!=null&&memory.matches(data)){metadataChanged(memory.metadata);setStats(memory.stats);}
  waitingForMapping=1;
  loadMapping(token,id,data,true);
 }
 Runnable pendingRetry;
 int failures;
 void cancelRetry(){
  if(pendingRetry!=null)a.handler.removeCallbacks(pendingRetry);
  pendingRetry=null;failures=0;
 }
 void resumeRetry(){
  Runnable pending=pendingRetry;
  if(pending==null)return;
  a.handler.removeCallbacks(pending);pendingRetry=null;
  pending.run();
 }
 void recover(int token,String id,Runnable work){
  if(!valid(token,id)||!a.foreground||!a.settings.comments)return;
  if(pendingRetry!=null)a.handler.removeCallbacks(pendingRetry);
  error=stats==null?"段评加载失败，正在自动重试":"当前使用缓存段评";
  pendingRetry=()->{
   pendingRetry=null;
   if(valid(token,id)&&a.foreground&&a.settings.comments)work.run();
  };
  a.handler.postDelayed(pendingRetry,Math.min(60000L,2000L<<Math.min(5,failures++)));
 }
 void loadMapping(int token,String id,JSONObject data,boolean initial){
  task=worker.submit(()->{
   if(!valid(token,id))return;
   try{
    if(initial){
     ParagraphSnapshot cached=ParagraphSnapshot.cached(api,a.bookId,data);
     if(cached!=null)NovelApi.MAIN.post(()->{if(valid(token,id)){metadataChanged(cached.metadata);setStats(cached.stats);}});
    }
    JSONObject meta=api.metadata(a.bookId,id,()->valid(token,id));
    NovelApi.MAIN.post(()->{
     if(!valid(token,id))return;
     metadataChanged(meta);cancelRetry();error="";int entries=waitingForMapping;waitingForMapping=0;
     for(int i=0;i<entries;i++)loadStats(token,id);
    });
   }catch(Exception e){
    NovelApi.MAIN.post(()->{
     if(valid(token,id)&&versionProblem(e))a.revisions.mismatch(id);
     recover(token,id,()->loadMapping(token,id,data,false));
    });
   }
  });
 }
 boolean valid(int token,String id){return !closed&&token==generation&&id.equals(chapterId);}
 // An explicit chapter refresh supersedes pending verification.
 private volatile int statsVisit;
 private Runnable verification;
 private static final long[] CHECK_DELAYS={2000,4000,8000,20000,12000};
 private void cancelVerification(){
  statsVisit++;
  if(verification!=null)a.handler.removeCallbacks(verification);
  verification=null;
 }
 private void checkLater(int token,String id,String v,int visit,int attempt){
  if(attempt>=CHECK_DELAYS.length)return;
  verification=()->{
   verification=null;
   if(valid(token,id)&&visit==statsVisit&&a.foreground&&a.settings.comments&&!mappingStale&&v.equals(version))
    requestStats(token,id,v,visit,attempt+1);
  };
  a.handler.postDelayed(verification,CHECK_DELAYS[attempt]);
 }
 void loadStats(int token,String id){
  cancelVerification();
  requestStats(token,id,version,statsVisit,0);
 }
 private void requestStats(int token,String id,String v,int visit,int attempt){
  boolean needCache=stats==null&&attempt==0;
  java.util.function.BooleanSupplier active=()->valid(token,id)&&visit==statsVisit;
  // Drop obsolete background checks.
  worker.enqueue(attempt==0?CommentExecutor.NEXT:CommentExecutor.NEARBY,
      ()->valid(token,id)&&(attempt==0||visit==statsVisit),()->{
   try{
    CommentStore.Entry old=needCache?api.cache.get(ParagraphCommentApi.key("stats",a.bookId,id,v,"","")):null;
    if(old!=null)NovelApi.MAIN.post(()->{
     if(active.getAsBoolean()&&v.equals(version)&&stats==null)setStats(old.value);
    });
    if(!valid(token,id)||(attempt>0&&!active.getAsBoolean()))return;
    ParagraphCommentApi.Stats result=api.readStats(a.bookId,id,v,active);
    NovelApi.MAIN.post(()->{
     if(!active.getAsBoolean()||!v.equals(version)||mappingStale)return;
     cancelRetry();error="";
     ParagraphSnapshot next=new ParagraphSnapshot(metadata,result.counts);
     if(stats==null||!counts.equals(next.counts))applyStats(next);
     if(result.verifying)checkLater(token,id,v,visit,attempt);
    });
   }catch(Exception e){
    NovelApi.MAIN.post(()->{
     if(!active.getAsBoolean()||!v.equals(version))return;
     if(versionProblem(e))a.revisions.mismatch(id);
     if(attempt>0)checkLater(token,id,v,visit,attempt);
     else recover(token,id,()->loadStats(token,id));
    });
   }
  });
 }
 void setStats(JSONObject value){applyStats(new ParagraphSnapshot(metadata,value));}
 void applyStats(ParagraphSnapshot snapshot){stats=snapshot.stats;counts.clear();counts.putAll(snapshot.counts);chapterCounts.put(chapterId,snapshot.counts);snapshots.put(chapterId,snapshot);a.surface.invalidate();nearby();}
 Map<Integer,Long> counts(String id){return id.equals(chapterId)?counts:chapterCounts.getOrDefault(id,Collections.emptyMap());}
 void retry(){attached="";attach(a.chapter);}
 void open(int start){if(mappingStale){retry();return;}if(metadata==null||!a.settings.comments||a.surface.animating())return;JSONArray paras=metadata.optJSONArray("paragraph_meta");JSONObject chosen=null;for(int i=0;paras!=null&&i<paras.length();i++){JSONObject p=paras.optJSONObject(i);if(p.optInt("start",-1)==start){chosen=p;break;}}if(chosen==null)return;dismiss();a.hideOverlays();a.surface.cancelAnimation();paraId=chosen.optString("id");paraText=chosen.optString("text");cursor="";more=true;loading=false;seen.clear();imageUrls.clear();panelGeneration++;panelVersion=version;panelPages.clear();pageEpoch++;
  layer=new FrameLayout(a);View shade=new View(a);shade.setBackgroundColor(0x55000000);shade.setOnClickListener(v->dismiss());layer.addView(shade,new FrameLayout.LayoutParams(-1,-1));panel=new CommentSheet(a,()->dismiss());panel.setPadding(a.d(20),a.d(12),a.d(20),a.d(16));panel.setBackground(bg(a,a.settings.surface(),18));LinearLayout head=row(a);TextView title=text(a,"段评 · "+(stats==null?0:stats.optLong(paraId)),18,a.ink());head.addView(title,new LinearLayout.LayoutParams(0,a.d(44),1));head.addView(a.item("关闭",()->dismiss()));panel.addView(head);TextView quote=text(a,paraText,13,a.muted());quote.setMaxLines(3);quote.setEllipsize(android.text.TextUtils.TruncateAt.END);quote.setPadding(a.d(12),a.d(10),a.d(12),a.d(10));quote.setBackground(bg(a,a.settings.night?0xff343a31:0xffe8e7dc,8));quote.setContentDescription("所选段落："+paraText);panel.addView(quote,new LinearLayout.LayoutParams(-1,-2));status=text(a,"正在加载段评…",11,a.muted());status.setPadding(0,a.d(8),0,a.d(8));panel.addView(status);commentList=new ListView(a);commentList.setVerticalScrollBarEnabled(false);commentList.setDivider(new android.graphics.drawable.ColorDrawable(a.settings.night?0xff3b4037:0xffe1dfd3));commentList.setDividerHeight(a.d(1));adapter=new BaseAdapter(){public int getCount(){return displayed.size();}public Object getItem(int p){return displayed.get(p);}public long getItemId(int p){return p;}public View getView(int p,View convert,ViewGroup parent){return commentRow(displayed.get(p));}};commentList.setAdapter(adapter);commentList.getViewTreeObserver().addOnGlobalLayoutListener(this::fillVisible);((CommentSheet)panel).list=commentList;FrameLayout listArea=new FrameLayout(a);listArea.addView(commentList,new FrameLayout.LayoutParams(-1,-1));TextView empty=text(a,"正在加载段评…",14,a.muted());emptyState=empty;empty.setGravity(Gravity.CENTER);listArea.addView(empty,new FrameLayout.LayoutParams(-1,-1));commentList.setEmptyView(empty);panel.addView(listArea,new LinearLayout.LayoutParams(-1,0,1));footer=a.item("正在加载…",()->load());panel.addView(footer,new LinearLayout.LayoutParams(-1,a.d(48)));commentList.setOnScrollListener(new AbsListView.OnScrollListener(){public void onScrollStateChanged(AbsListView v,int state){}public void onScroll(AbsListView v,int first,int visible,int total){if(more&&!loading&&total>0&&first+visible>=total)load(false);}});layer.addView(panel,new FrameLayout.LayoutParams(-1,(int)(a.height*.75),Gravity.BOTTOM));a.root.addView(layer,new FrameLayout.LayoutParams(-1,-1));layer.bringToFront();load();
 }
 CommentPages.Scope scope(){return new CommentPages.Scope(a.bookId,chapterId,panelVersion,paraId,paraText);}
 CommentPages cache(){if(pages.api!=api)pages=new CommentPages(api,worker);return pages;}
 String panelVersion="";int pageEpoch;boolean pageFailed;
 final LinkedHashMap<String,JSONObject> panelPages=new LinkedHashMap<>();
 void load(){load(true);}
 void load(boolean explicit){
  if(layer==null||mappingStale||loading||!more)return;loading=true;pageFailed=false;final int token=panelGeneration,epoch=pageEpoch;final String id=chapterId,pid=paraId,requested=cursor;final CommentPages.Scope scope=scope();footer.setText("正在加载…");
  CommentStore.Entry old=cache().cached(scope,requested);
  if(old!=null){apply(old.value,requested,true);loading=false;status.setText(old.stale?"缓存段评 · 正在刷新":"已缓存的段评");if(!old.stale){afterAppend();return;}}
  final boolean hadCache=old!=null;
  cache().request(scope,requested,CommentExecutor.USER,explicit,()->panelValid(token,id,pid)&&epoch==pageEpoch,(result,error)->{
   if(!panelValid(token,id,pid)||epoch!=pageEpoch)return;loading=false;
   if(error!=null){if(versionProblem(error)){mappingInvalid(id);return;}cacheOnly=hadCache||!displayed.isEmpty();pageFailed=true;if(displayed.isEmpty()&&emptyState!=null)emptyState.setText("段评暂时无法加载");status.setText(cacheOnly?"缓存内容 · 可继续浏览":"段评暂时无法加载");updateFooter();footer.setOnClickListener(view->retryPage(requested));return;}
   if(result!=null){apply(result,requested,false);cacheOnly=false;status.setText("默认排序 · 只读");afterAppend();}
  });
  if(hadCache)afterAppend();
 }
 void retryPage(String requested){if(layer==null||mappingStale||loading)return;if(!panelPages.containsKey(requested)){load(true);return;}final int token=panelGeneration,epoch=pageEpoch;final String id=chapterId,pid=paraId;loading=true;pageFailed=false;updateFooter();cache().request(scope(),requested,CommentExecutor.USER,true,()->panelValid(token,id,pid)&&epoch==pageEpoch,(result,error)->{if(!panelValid(token,id,pid)||epoch!=pageEpoch)return;loading=false;if(error==null&&result!=null){apply(result,requested,false);status.setText("默认排序 · 只读");afterAppend();}else{if(error!=null&&versionProblem(error)){mappingInvalid(id);return;}pageFailed=true;updateFooter();footer.setOnClickListener(v->retryPage(requested));}});}
 boolean panelValid(int token,String id,String pid){return !closed&&!mappingStale&&layer!=null&&token==panelGeneration&&id.equals(chapterId)&&pid.equals(paraId)&&panelVersion.equals(version);}
 void apply(JSONObject result,String requested,boolean cached){
  if(!panelPages.containsKey(requested)&&!requested.equals(cursor))return;
  JSONObject previous=panelPages.get(requested);
  if(previous!=null&&(!previous.optString("cursor").equals(result.optString("cursor"))||previous.optBoolean("more")!=result.optBoolean("more")||!pageIds(previous).equals(pageIds(result)))){boolean tail=false;for(String key:new ArrayList<>(panelPages.keySet())){if(tail){JSONObject removed=panelPages.remove(key);api.cache.remove(scope().key(key));String following=removed.optString("cursor");if(!following.isEmpty())api.cache.remove(scope().key(following));}if(key.equals(requested))tail=true;}String next=previous.optString("cursor");if(!next.isEmpty()&&!next.equals(requested))api.cache.remove(scope().key(next));pageEpoch++;cache().prune();}
  panelPages.put(requested,result);rebuildPages();pageFailed=false;updateFooter();
 }
 static String pageIds(JSONObject page){JSONArray items=page.optJSONArray("items");StringBuilder ids=new StringBuilder();for(int i=0;items!=null&&i<items.length();i++){JSONObject item=items.optJSONObject(i);if(item!=null)ids.append(item.optString("id")).append('\n');}return ids.toString();}
 void rebuildPages(){
  displayed.clear();seen.clear();imageUrls.clear();Map<String,Integer> positions=new HashMap<>();Set<String> cursors=new HashSet<>();JSONObject tail=null;
  for(Map.Entry<String,JSONObject> entry:panelPages.entrySet()){cursors.add(entry.getKey());JSONObject page=entry.getValue();JSONArray items=page.optJSONArray("items");for(int i=0;items!=null&&i<items.length();i++){JSONObject item=items.optJSONObject(i);if(item==null||item.optString("id").isEmpty())continue;String id=item.optString("id");Integer at=positions.get(id);if(at!=null)displayed.set(at,item);else{positions.put(id,displayed.size());displayed.add(item);seen.add(id);}}tail=page;}
  for(JSONObject item:displayed){JSONArray images=item.optJSONArray("images");for(int j=0;images!=null&&j<images.length();j++){JSONObject picture=images.optJSONObject(j);if(picture!=null)imageUrls.add(picture.optString("url"));}}
  if(tail!=null){cursor=tail.optString("cursor");more=tail.optBoolean("more")&&!cursor.isEmpty()&&!cursors.contains(cursor);}
  if(emptyState!=null)emptyState.setText("这一段还没有评论");if(adapter!=null)adapter.notifyDataSetChanged();
 }
 void afterAppend(){updateFooter();ensureAhead();if(commentList!=null)commentList.post(this::fillVisible);}
 void fillVisible(){if(layer==null||loading||pageFailed||!more||commentList==null||commentList.getHeight()<=0)return;if(displayed.isEmpty()||commentList.getChildCount()>0&&!commentList.canScrollVertically(1)&&!commentList.canScrollVertically(-1))load(false);}
 void ensureAhead(){
  if(layer==null||mappingStale||!more||!a.settings.commentPrefetch||!a.settings.comments||!a.foreground)return;
  final int token=panelGeneration,epoch=pageEpoch;final String id=chapterId,pid=paraId,next=cursor;final CommentPages.Scope scope=scope();
  CommentStore.Entry ready=cache().cached(scope,next);if(ready!=null&&!ready.stale){updateFooter();return;}
  cache().request(scope,next,CommentExecutor.NEXT,false,()->panelValid(token,id,pid)&&epoch==pageEpoch&&next.equals(cursor)&&a.settings.commentPrefetch&&a.foreground,(value,error)->{if(!panelValid(token,id,pid)||epoch!=pageEpoch||!next.equals(cursor))return;if(error!=null&&versionProblem(error)){mappingInvalid(id);return;}if(error!=null)pageFailed=true;else pageFailed=false;updateFooter();if(error==null)afterAppend();});
 }
 void updateFooter(){if(footer==null)return;boolean ready=more&&cache().cached(scope(),cursor)!=null;footer.setText(loading?"正在加载…":!more?"已显示全部段评":pageFailed?"下一页暂不可用 · 点击重试":ready?"加载更多 · 已准备好":"加载更多");footer.setOnClickListener(v->load(true));}
 View commentRow(JSONObject c){LinearLayout row=row(a);row.setGravity(Gravity.TOP);row.setPadding(0,a.d(16),0,a.d(16));ImageView avatar=new ImageView(a);avatar.setScaleType(ImageView.ScaleType.CENTER_CROP);avatar.setBackground(bg(a,a.settings.night?0xff3b4438:0xffdce2d5,18));avatar.setClipToOutline(true);avatar.setContentDescription(c.optString("name")+"的头像");row.addView(avatar,new LinearLayout.LayoutParams(a.d(32),a.d(32)));String url=c.optString("avatar");if(url.startsWith(BackendClient.ORIGIN+"/api/v1/media"))CommentImages.show(a,url,avatar);LinearLayout copy=col(a);LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);lp.leftMargin=a.d(12);row.addView(copy,lp);LinearLayout meta=row(a);TextView name=text(a,c.optString("name","读者"),12,a.muted());name.setSingleLine();name.setEllipsize(android.text.TextUtils.TruncateAt.END);meta.addView(name,new LinearLayout.LayoutParams(0,a.d(24),1));TextView likes=text(a,"赞 "+c.optLong("likes"),11,a.muted());likes.setContentDescription("点赞数 "+c.optLong("likes"));meta.addView(likes);copy.addView(meta);TextView body=text(a,c.optString("text"),15,a.ink());body.setLineSpacing(a.d(3),1.15f);copy.addView(body);JSONArray images=c.optJSONArray("images");for(int i=0;images!=null&&i<images.length();i++){JSONObject image=images.optJSONObject(i);String src=image.optString("url");if(!src.startsWith(BackendClient.ORIGIN+"/api/v1/media"))continue;ImageView im=new ImageView(a);im.setScaleType(ImageView.ScaleType.FIT_CENTER);im.setBackground(bg(a,a.settings.night?0xff333a31:0xffe7e8df,8));im.setContentDescription("段评图片，点击查看大图");LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(-1,a.d(170));size.topMargin=a.d(10);copy.addView(im,size);CommentImages.show(a,src,im);im.setOnClickListener(v->{CommentImages.show(a,src,im);preview(src);});}String when=commentTime(c.optLong("create_timestamp"));if(!when.isEmpty()){TextView time=text(a,when,11,a.muted());time.setPadding(0,a.d(8),0,0);time.setContentDescription("评论时间："+when);copy.addView(time);}return row;}
 static String commentTime(long seconds){if(seconds<=0||seconds>253402300799L)return "";return new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm",java.util.Locale.ROOT).format(new Date(seconds*1000));}
 void preview(String url){if(layer==null)return;closeImage();imageLayer=new FrameLayout(a);imageLayer.setBackgroundColor(0xff111511);ImageView im=new ImageView(a);im.setScaleType(ImageView.ScaleType.FIT_CENTER);imageLayer.addView(im,new FrameLayout.LayoutParams(-1,-1));TextView close=text(a,"关闭图片",14,Color.WHITE);close.setGravity(Gravity.CENTER);FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(a.d(110),a.d(52),Gravity.TOP|Gravity.RIGHT);lp.topMargin=a.d(20);imageLayer.addView(close,lp);close.setOnClickListener(v->closeImage());im.setContentDescription("评论图片预览，点击重试加载");im.setOnClickListener(v->CommentImages.show(a,url,im));CommentImages.show(a,url,im);layer.addView(imageLayer,new FrameLayout.LayoutParams(-1,-1));}
 void closeImage(){if(imageLayer!=null&&layer!=null)layer.removeView(imageLayer);imageLayer=null;}
 boolean back(){if(imageLayer!=null){closeImage();return true;}if(layer!=null){dismiss();return true;}return false;}
 void dismiss(){panelGeneration++;nearbyGeneration++;nearbyWindow="";pageEpoch++;loading=false;panelPages.clear();cache().prune();closeImage();if(layer!=null)a.root.removeView(layer);layer=null;panel=null;rows=null;footer=null;status=null;emptyState=null;commentList=null;adapter=null;displayed.clear();}
 void pause(){cancelVerification();cancelRetry();stopWarm();generation++;attached="";dismiss();if(task!=null)task.cancel(false);worker.getQueue().clear();}
 void close(){closed=true;pause();worker.shutdownNow();unregisterNetwork();}
}
