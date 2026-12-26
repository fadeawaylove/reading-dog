package com.example.yuejie;
import android.graphics.Color;import android.view.*;import android.widget.*;import org.json.*;import java.util.*;import java.util.concurrent.*;import static com.example.yuejie.PaperUi.*;
/** Owns requests and overlays; the current chapter layout never depends on late responses. */
final class ParagraphComments {
 final ReaderActivity a;ParagraphCommentApi api;final CommentExecutor worker=new CommentExecutor();CommentPages pages;
 String chapterId="",version="",paraId="",paraText="",cursor="";JSONObject metadata,stats;final Map<Integer,Long> counts=new HashMap<>();final Map<String,ParagraphSnapshot> snapshots=new ConcurrentHashMap<>();volatile int panelGeneration;volatile boolean closed;boolean loading,more,cacheOnly;FrameLayout layer,imageLayer;LinearLayout panel,rows;ListView commentList;BaseAdapter adapter;final List<JSONObject> displayed=new ArrayList<>();TextView status,footer,emptyState;final Set<String> seen=new HashSet<>();final List<String> imageUrls=new ArrayList<>();
 // A user opening an early bubble must not queue behind the remaining counts.
 final ExecutorService streams=Executors.newFixedThreadPool(2);
 final ReadingSession session;
 ParagraphComments(ReaderActivity a){this.a=a;
  Object retained=a.getLastNonConfigurationInstance();
  session=retained instanceof ReadingSession&&Objects.equals(a.bookId,((ReadingSession)retained).book)
      ?(ReadingSession)retained:new ReadingSession(a.bookId);online=()->SyncEngine.online(a);api=new ParagraphCommentApi(a,a.library);pages=new CommentPages(api,worker);registerNetwork();}
 volatile int nearbyGeneration;String nearbyWindow="";
 android.net.ConnectivityManager network;android.net.ConnectivityManager.NetworkCallback networkCallback;
 void networkRecovered(){if(closed||!a.foreground)return;
  // Wake only an already scheduled retry. A finished chapter must never start polling.
  if(attempt!=null&&attempt.waitingForNetwork&&online.getAsBoolean()){
   a.handler.removeCallbacks(attempt.retry);
   attempt.fetch();
  }
  if(a.revisions!=null)a.revisions.check(false,false);cache().resetFailures();if(layer!=null){pageFailed=false;for(String requested:new ArrayList<>(panelPages.keySet())){CommentStore.Entry entry=cache().cached(scope(),requested);if(entry==null||entry.stale){retryPage(requested);return;}}if(displayed.isEmpty())load(false);else ensureAhead();}else nearby();}
 void registerNetwork(){try{network=(android.net.ConnectivityManager)a.getSystemService(android.content.Context.CONNECTIVITY_SERVICE);networkCallback=new android.net.ConnectivityManager.NetworkCallback(){public void onAvailable(android.net.Network n){NovelApi.MAIN.post(()->networkRecovered());}};network.registerDefaultNetworkCallback(networkCallback);}catch(Exception ignored){}}
 void unregisterNetwork(){try{if(network!=null&&networkCallback!=null)network.unregisterNetworkCallback(networkCallback);}catch(Exception ignored){}}
 void contentPrefetchChanged(){nearbyGeneration++;nearbyWindow="";stopWarm();cache().prune();warmUpcoming();if(a.settings.commentPrefetch){if(layer!=null)ensureAhead();else nearby();}}
 boolean mappingStale;
 void metadataChanged(JSONObject value){String next=value.optString("item_version");if(layer!=null&&!panelVersion.equals(next))dismiss();metadata=value;version=next;mappingStale=false;}
 boolean versionProblem(Exception error){String message=error==null?"":error.getMessage();return message!=null&&(message.contains("正文版本")||message.contains("正文已更新")||message.contains("映射不一致"));}
 void mappingInvalid(String id){if(!id.equals(chapterId))return;a.revisions.mismatch(id);mappingStale=true;stopWarm();forget(id);api.cache.remove(ParagraphCommentApi.key("mapping",a.bookId,id,"","",""));cache().prune();if(layer!=null){loading=false;pageFailed=true;status.setText("正文版本已变化 · 请重新进入本章");footer.setText("请重新进入本章");footer.setOnClickListener(view->dismiss());}}
 void nearby(){
  if(mappingStale)return;
  if(closed||mappingStale||layer!=null||!a.foreground||!a.settings.comments||!a.settings.commentPrefetch||a.surface==null||a.surface.frame==null||a.chapter==null)return;
  ReaderSurface.Frame frame=a.surface.frame;int at=frame.pageIndex,end=Math.min(frame.layout.pages.size()-1,at+2);ReaderPaginator.Page first=frame.layout.pages.get(at),last=frame.layout.pages.get(end);
  String window=chapterId+":"+version+":"+at+":"+a.index+":"+first.start+":"+last.end;if(!window.equals(nearbyWindow)){nearbyGeneration++;nearbyWindow=window;}final int token=nearbyGeneration;
  if(current!=null&&current.matches(a.chapter))nearbyPages(current,first.start,last.end,Integer.MAX_VALUE,token);
  if(end==frame.layout.pages.size()-1&&a.directory!=null&&a.index+1<a.directory.length()){String next=a.chapterId(a.index+1);ParagraphSnapshot snapshot=snapshots.get(next);JSONObject body=a.library.chapter(a.bookId,next);if(snapshot!=null&&snapshot.fresh(body))nearbyPages(snapshot,0,Integer.MAX_VALUE,3,token);}
  cache().prune();
 }
 void nearbyPages(ParagraphSnapshot snapshot,int start,int end,int limit,int token){
  JSONArray paragraphs=snapshot.metadata.optJSONArray("paragraph_meta");String chapter=snapshot.metadata.optString("id"),v=snapshot.metadata.optString("item_version");int selected=0;
  for(int i=0;paragraphs!=null&&i<paragraphs.length()&&selected<limit;i++){JSONObject p=paragraphs.optJSONObject(i);if(p==null||p.optInt("end",-1)<=start||p.optInt("start",Integer.MAX_VALUE)>=end||snapshot.stats.optLong(p.optString("id"))<=0)continue;selected++;CommentPages.Scope scope=new CommentPages.Scope(a.bookId,chapter,v,p.optString("id"),p.optString("text"));CommentStore.Entry ready=cache().cached(scope,"");if(ready!=null&&!ready.stale)continue;
   cache().request(scope,"",CommentExecutor.NEARBY,false,()->!closed&&token==nearbyGeneration&&layer==null&&a.foreground&&a.settings.comments&&a.settings.commentPrefetch,(value,error)->{});
  }
 }
 // The UI owns attempts. A turn into the prefetched chapter joins the same request.
 java.util.function.BooleanSupplier online;
 final BubbleWindow window=new BubbleWindow();
 Attempt attempt,ahead,suspended;
 ParagraphSnapshot current;
 interface Ready { void accept(ParagraphSnapshot result,boolean reserve); }
 final class Attempt {
  final String id;
  final JSONObject body;
  int offset;
  ParagraphSnapshot latest;
  final BackendClient.BubbleCall call=new BackendClient.BubbleCall();
  int failures;
  // Kept across retries so even a body without its own version cannot mix mappings.
  JSONObject mapping;
  Ready entry;
  boolean fetching,reading,waitingForNetwork;
  // Local data can narrow the slots. Once a network request is needed, release the text immediately.
  void releaseText(){
   if(entry==null)return;
   Ready callback=entry;entry=null;reading=true;
   callback.accept(latest,true);
  }
  final Runnable retry=this::fetch;
  Attempt(JSONObject body,Ready entry){this.body=body;id=body.optString("id");this.entry=entry;}
  boolean live(){return !closed&&call.getAsBoolean();}
  void start(){
   if(entry==null&&!reading)ahead=this;
   else if(!a.foreground){suspended=this;return;}
   else attempt=this;
   // The first connectivity snapshot on startup can precede Android's default network.
   // Use the existing bounded retries without holding the text or changing its layout later.
   boolean opening=entry!=null&&a.chapter==null;
   NovelApi.IO.execute(()->{
    try{
     ParagraphSnapshot saved=ParagraphSnapshot.cached(api,a.bookId,body);
     boolean unavailable=saved==null&&!online.getAsBoolean();
     boolean allowStartupRetry=unavailable&&opening&&android.provider.Settings.Global.getInt(
         a.getContentResolver(),android.provider.Settings.Global.AIRPLANE_MODE_ON,0)==0;
     if(saved!=null||unavailable&&!allowStartupRetry&&!reading){a.handler.post(()->finish(saved));return;}
     a.handler.post(this::fetch);
    }catch(Exception e){a.handler.post(()->finish(null));}
   });
  }
  void fetch(){
   if(!live())return;
   waitingForNetwork=false;fetching=true;releaseText();
   ParagraphSnapshot prior=latest;
   streams.execute(()->{
    if(!live())return;
    try{
     if(!online.getAsBoolean()){a.handler.post(()->{waitingForNetwork=true;interrupted();});return;}
     if(mapping==null)mapping=api.metadata(a.bookId,id,this::live);
     if(!live())return;
     if(!id.equals(mapping.optString("id"))||!body.optString("text").equals(mapping.optString("text"))||
         !body.optString("item_version").isEmpty()&&!body.optString("item_version").equals(mapping.optString("item_version"))||
         prior!=null&&!prior.metadata.optString("item_version").equals(mapping.optString("item_version"))){
      a.handler.post(()->finish(null));return;
     }
     api.streamStats(a.bookId,mapping,offset,call,prior,value->a.handler.post(()->{
      if(!live()||!value.matches(body))return;
      latest=value;
      if(!value.partial)finish(value);
      else if(reading)deliver(body,value);
     }));
     // Main-thread FIFO: a final batch cancels the call before this EOF notification.
     a.handler.post(this::interrupted);
    }catch(java.io.IOException e){
     if(versionProblem(e))a.handler.post(()->finish(null));
     else a.handler.post(this::interrupted);
    }catch(Exception e){a.handler.post(()->finish(null));}
   });
  }
  void interrupted(){
   if(!live())return;
   int delay=BubbleWindow.retryDelay(++failures);
   if(delay==0||!a.foreground||!a.settings.comments)finish(null);
   else a.handler.postDelayed(retry,delay);
  }
  void cancel(){
   call.cancel();a.handler.removeCallbacks(retry);
   if(attempt==this)attempt=null;
   if(ahead==this)ahead=null;
  }
  void finish(ParagraphSnapshot value){
   if(call.cancelled||attempt!=this&&ahead!=this)return;
   if(!live())value=null;
   cancel();
   if(value!=null&&!value.fresh(body))value=null;
   if(reading){
    if(value!=null)deliver(body,value);
    if(!closed&&a.foreground)warmUpcoming();
    return;
   }
   if(value!=null)snapshots.put(id,value);
   if(entry!=null){
    // Retain the verified subset and its reserved layout on an offline revisit.
    if(value==null&&latest!=null&&latest.partial)entry.accept(latest,true);
    else entry.accept(value,latest!=null&&latest.partial);
   }
   else if(value!=null&&!id.equals(chapterId)){
    a.neighborCommentsChanged(id);
    nearby();
   }
  }
 }
 // UI thread only. A result may arrive before pagination completes, or after any number of page turns.
 void deliver(JSONObject body,ParagraphSnapshot value){
  if(closed||a.destroyed||!a.foreground||!a.settings.comments)return;
  if(a.pendingChapter!=null){
   if(a.pendingReserve&&ReaderActivity.sameEdition(body,a.pendingChapter)&&value.matches(a.pendingChapter))
    a.pendingBubbles=value;
   return;
  }
  if(mappingStale||a.chapter==null||!chapterId.equals(body.optString("id"))||!value.matches(a.chapter)
      ||a.surface.frame==null||!a.surface.frame.id.equals(chapterId)||!a.surface.frame.layout.reserved)return;
  ReadingSession.Decision shown=session.find(a.chapter);
  if(shown==null||!shown.reserved||shown.bubbles!=null&&!shown.bubbles.partial)return;
  install(value);
  snapshots.put(chapterId,value);
  session.remember(a.chapter,value,true);
  // Page views defer refresh while a gesture owns them. Drawing and hit testing share the same counts.
  a.surface.refreshVisuals();
  nearby();
 }
 boolean reserved(JSONObject body){
  ReadingSession.Decision shown=session.find(body);
  return shown!=null&&shown.reserved;
 }
 void forget(String id){
  if(attempt!=null&&attempt.id.equals(id))attempt.cancel();
  if(ahead!=null&&ahead.id.equals(id))ahead.cancel();
  if(suspended!=null&&suspended.id.equals(id))suspended=null;
  session.forget(id);snapshots.remove(id);
 }
 void beforeEntry(JSONObject body,int offset,Ready entry){
  suspended=null;
  if(ahead!=null){
   if(a.settings.comments&&ReaderActivity.sameEdition(body,ahead.body)){
    if(attempt!=null)attempt.cancel();
    attempt=ahead;ahead=null;
    attempt.entry=entry;
    if(attempt.fetching)attempt.releaseText();
    return;
   }
   ahead.cancel();
  }
  ReadingSession.Decision shown=a.settings.comments?session.find(body):null;
  if(shown!=null&&shown.bubbles!=null&&shown.bubbles.partial){
   if(attempt!=null)attempt.cancel();
   Attempt retry=new Attempt(body,entry);retry.offset=offset;retry.latest=shown.bubbles;retry.start();return;
  }
  if(shown!=null){
   if(attempt!=null)attempt.cancel();
   if(session.canRestore(body)){
    NovelApi.async(a.entryWorker,()->{
     session.restore(body,api);
     ReadingSession.Decision restored=session.find(body);
     return restored==null?null:restored.bubbles;
    },(value,error)->entry.accept(value,shown.reserved));
   }else entry.accept(shown.bubbles,shown.reserved);
   return;
  }
  String id=body.optString("id");
  if(attempt!=null){
   if(a.settings.comments&&attempt.id.equals(id)&&attempt.body.optString("text").equals(body.optString("text"))
        &&attempt.body.optString("item_version").equals(body.optString("item_version"))){
    attempt.entry=entry;
    if(attempt.fetching)attempt.releaseText();
    return;
   }
   attempt.cancel();
  }
  ParagraphSnapshot saved=prepared(body);
  if(!a.settings.comments||saved!=null){entry.accept(saved,false);return;}
  Attempt opening=new Attempt(body,entry);opening.offset=offset;opening.start();
 }
 ParagraphSnapshot prepared(JSONObject body){
  if(body==null||!a.settings.comments)return null;
  ReadingSession.Decision shown=session.find(body);
  if(shown!=null)return shown.bubbles;
  ParagraphSnapshot value=snapshots.get(body.optString("id"));
  return value!=null&&value.fresh(body)?value:null;
 }
 boolean ready(JSONObject body,ReaderPaginator layout){
  if(!a.settings.comments)return true;
  return ready(body,layout,prepared(body));
 }
 boolean ready(JSONObject body,ReaderPaginator layout,ParagraphSnapshot value){
  if(body==null)return false;
  if(!a.settings.comments)return true;
  if(value!=null&&value.partial)return false;
  if(layout.reserved){
   ReadingSession.Decision shown=session.find(body);
   return shown!=null&&shown.reserved&&shown.bubbles==value&&(value==null||value.matches(body));
  }
  if(value!=null)return value.matches(body)&&layout.commentParagraphs.equals(value.counts.keySet());
  ReadingSession.Decision shown=session.find(body);
  return shown!=null&&shown.bubbles==null&&layout.commentParagraphs.isEmpty();
 }
 void stopWarm(){
  nearbyGeneration++;nearbyWindow="";cache().prune();
 }
 void warmUpcoming(){
  if(closed||!a.foreground||a.busy||!a.settings.comments||a.directory==null||a.surface.frame==null||a.index+1>=a.directory.length())return;
  ReaderSurface.Frame frame=a.surface.frame;
  if(!frame.id.equals(chapterId))return;
  JSONObject next=a.chapters.get(a.index+1);
  String id=a.chapterId(a.index+1);
  if(next==null||!id.equals(next.optString("id"))||ahead!=null||!window.beginPrefetch(id,frame.pageIndex,frame.layout.pages.size()))return;
  if(session.find(next)==null&&prepared(next)==null)new Attempt(next,null).start();
 }
 void install(ParagraphSnapshot value){
  current=value;metadata=null;stats=null;version="";counts.clear();
  if(current!=null){metadataChanged(current.metadata);stats=current.stats;counts.putAll(current.counts);}
 }
 void enter(JSONObject data,ParagraphSnapshot value,boolean reserve){
  if(ahead!=null)ahead.cancel();
  if(attempt!=null&&!(a.settings.comments&&reserve&&attempt.reading&&ReaderActivity.sameEdition(data,attempt.body)))attempt.cancel();
  window.entered();stopWarm();dismiss();
  chapterId=data.optString("id");mappingStale=false;
  install(a.settings.comments&&value!=null&&value.matches(data)?value:null);
  if(a.settings.comments){
   session.remember(data,current,reserve);
   if(current!=null)snapshots.put(chapterId,current);else snapshots.remove(chapterId);
  }
  Set<String> keep=new HashSet<>();keep.add(chapterId);
  if(a.directory!=null)for(int n:new int[]{a.index-1,a.index+1})if(n>=0&&n<a.directory.length())keep.add(a.chapterId(n));
  snapshots.keySet().retainAll(keep);
 }
 Map<Integer,Long> counts(String id){
  if(id.equals(chapterId))return counts;
  for(JSONObject body:a.chapters.values())if(id.equals(body.optString("id"))){
   ReadingSession.Decision shown=session.find(body);
   ParagraphSnapshot value=shown!=null?shown.bubbles:snapshots.get(id);
   if(value!=null&&value.matches(body))return value.counts;
   break;
  }
  return Collections.emptyMap();
 }
 void retry(){
  // A settings change can reuse an existing snapshot, but never starts a stats request.
  if(a.chapter!=null&&!a.busy)enter(a.chapter,prepared(a.chapter),a.settings.comments&&reserved(a.chapter));
 }
 void open(int start){if(mappingStale)return;if(metadata==null||!a.settings.comments||a.surface.animating())return;JSONArray paras=metadata.optJSONArray("paragraph_meta");JSONObject chosen=null;for(int i=0;paras!=null&&i<paras.length();i++){JSONObject p=paras.optJSONObject(i);if(p.optInt("start",-1)==start){chosen=p;break;}}if(chosen==null)return;dismiss();a.hideOverlays();a.surface.cancelAnimation();paraId=chosen.optString("id");paraText=chosen.optString("text");cursor="";more=true;loading=false;seen.clear();imageUrls.clear();panelGeneration++;panelVersion=version;panelPages.clear();pageEpoch++;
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
 void pause(){
  stopWarm();
  if(ahead!=null)ahead.cancel();
  if(closed||a.foreground)suspended=null;
  if(attempt!=null){
   if(!closed&&!a.foreground){
    // Do not turn an interrupted entry into a permanent no-bubble session decision.
    suspended=attempt;
    attempt.cancel();
   }else attempt.finish(null);
  }
  dismiss();worker.getQueue().clear();
 }
 void resume(){
  Attempt old=suspended;suspended=null;
  if(old==null||closed||attempt!=null)return;
  if(!a.settings.comments){if(old.entry!=null)old.entry.accept(null,false);return;}
  JSONObject body=old.body;
  if(old.reading){
   boolean pending=a.pendingChapter!=null;
   body=pending?a.pendingChapter:a.chapter;
   if(body==null||!old.id.equals(body.optString("id"))||!old.body.optString("text").equals(body.optString("text"))
       ||!old.body.optString("item_version").isEmpty()&&!ReaderActivity.sameEdition(old.body,body)
       ||(pending?!a.pendingReserve:mappingStale||!reserved(body)))return;
   ParagraphSnapshot value=pending?a.pendingBubbles:current;
   if(value!=null&&!value.partial)return;
  }
  Attempt resumed=new Attempt(body,old.entry);
  resumed.reading=old.reading;resumed.offset=old.offset;resumed.failures=old.failures;
  if(old.latest!=null&&old.latest.matches(body))resumed.latest=old.latest;
  resumed.start();
 }
 void close(){closed=true;pause();worker.shutdownNow();streams.shutdownNow();unregisterNetwork();}
}
