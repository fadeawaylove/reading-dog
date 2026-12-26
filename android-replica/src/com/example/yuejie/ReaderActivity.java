package com.example.yuejie;
import android.app.*;import android.content.*;import android.os.*;import android.view.*;import android.widget.*;import android.graphics.*;import org.json.*;import java.util.*;import java.util.concurrent.*;import static com.example.yuejie.PaperUi.*;
public final class ReaderActivity extends Activity implements ReaderSurface.Host {
 interface ChapterSource{
  JSONObject fetch(String book,String chapter)throws Exception;
  default JSONObject entry(String book,String chapter)throws Exception{return fetch(book,chapter);}
 }
 interface DirectorySource{JSONArray fetch(String book,boolean force)throws Exception;}
 DirectorySource directorySource;boolean refreshingDirectory=false;
 final ExecutorService directoryWorker=Executors.newSingleThreadExecutor();Future<?> entryDirectoryTask;
 boolean deferredLayout,pendingReserve;ParagraphSnapshot pendingBubbles;JSONObject pendingChapter;int pendingIndex,pendingAnchor;volatile int layoutJob;boolean pendingRemote;Runnable loadingNotice;
 void cancelLoadingNotice(){if(loadingNotice!=null){handler.removeCallbacks(loadingNotice);loadingNotice=null;}}
 void chapterLoading(int token){cancelLoadingNotice();clearMessage();int delay=settings.loadingNoticeDelay();loadingNotice=()->{loadingNotice=null;if(!destroyed&&foreground&&busy&&token==loadToken)message("正在加载章节…",null);};if(surface.frame==null||delay==0)loadingNotice.run();else handler.postDelayed(loadingNotice,delay);}
 void mergePendingDirectory(){if(pendingEntryDirectory==null||directory==null)return;JSONArray data=pendingEntryDirectory;pendingEntryDirectory=null;if(data.length()<=directory.length())return;for(int i=0;i<directory.length();i++)if(data.optJSONObject(i)==null||!chapterId(i).equals(data.optJSONObject(i).optString("id")))return;directory=data;bookPages=null;pageIndexKey="";pageIndexToken++;}
 void displayFrame(ReaderSurface.Frame frame,boolean movement){mergePendingDirectory();surface.setFrame(new ReaderSurface.Frame(frame.id,frame.title,frame.chapterIndex,directory.length(),frame.layout,frame.pageIndex));}
 boolean entryDirectoryRequested,entryDirectoryLoading;int entryDirectoryToken;JSONArray pendingEntryDirectory;
 String restoredId="";
 @Override public Object onRetainNonConfigurationInstance(){return comments==null?null:comments.session;}
 String observedDirectoryChapter="",directoryRequestChapter="",queuedDirectoryChapter="";
 boolean inLastFiveChapters(){return directory!=null&&directory.length()-index<=5;}
 void refreshDirectoryOnEntry(){
  if(destroyed||!foreground||busy||directory==null||surface.frame==null||chapter==null)return;
  String current=chapter.optString("id");boolean entered=!current.equals(observedDirectoryChapter);observedDirectoryChapter=current;
  if(entryDirectoryRequested&&(!entered||!inLastFiveChapters()))return;
  entryDirectoryRequested=true;
  // Entry and near-end chapter transitions share one request. Page turns/reflows do not.
  if(entryDirectoryLoading||pendingEntryDirectory!=null){queuedDirectoryChapter=current.equals(directoryRequestChapter)?"":current;return;}
  startSilentDirectoryRefresh();
 }
 void startSilentDirectoryRefresh(){
  entryDirectoryLoading=true;directoryRequestChapter=chapter.optString("id");queuedDirectoryChapter="";final int token=++entryDirectoryToken;final DirectorySource fetch=directorySource;final String book=bookId;
  entryDirectoryTask=directoryWorker.submit(()->{JSONArray value=null;try{value=fetch.fetch(book,true);}catch(Exception ignored){}final JSONArray result=value;handler.post(()->{
   if(destroyed||!foreground||token!=entryDirectoryToken)return;
   entryDirectoryLoading=false;pendingEntryDirectory=result;applyPendingEntryDirectory();drainDirectoryChapterCheck();
  });});
 }
 void drainDirectoryChapterCheck(){
  if(queuedDirectoryChapter.isEmpty()||entryDirectoryLoading||pendingEntryDirectory!=null||destroyed||!foreground||busy||surface.animating()||surface.dragging||menuVisible)return;
  String queued=queuedDirectoryChapter;queuedDirectoryChapter="";
  if(chapter!=null&&queued.equals(chapter.optString("id"))&&inLastFiveChapters())startSilentDirectoryRefresh();
 }
 void stopEntryDirectoryRefresh(){entryDirectoryToken++;entryDirectoryLoading=false;entryDirectoryRequested=false;observedDirectoryChapter="";directoryRequestChapter="";queuedDirectoryChapter="";pendingEntryDirectory=null;if(entryDirectoryTask!=null)entryDirectoryTask.cancel(false);}
 public void idle(){applyPendingEntryDirectory();drainDirectoryChapterCheck();}
 void applyPendingEntryDirectory(){
  if(pendingEntryDirectory==null||destroyed||!foreground||busy||surface.frame==null||surface.animating()||surface.dragging||menuVisible)return;
  JSONArray data=pendingEntryDirectory;pendingEntryDirectory=null;
  // A silent append preserves every existing chapter index and prepared page.
  // Deletions/reordering remain the responsibility of the explicit refresh path.
  if(data.length()<=directory.length())return;
  for(int i=0;i<directory.length();i++)if(!chapterId(i).equals(data.optJSONObject(i)==null?"":data.optJSONObject(i).optString("id")))return;
  directory=data;bookPages=null;pageIndexKey="";pageIndexToken++;
  // Keep the current ink page untouched, but prepare a newly discovered successor immediately.
  if(!settings.einkStable){
   ReaderSurface.Frame f=surface.frame;
   surface.setFrame(new ReaderSurface.Frame(f.id,f.title,index,data.length(),f.layout,f.pageIndex));
  }
  prepareNeighbors();startBookPages(true);
 }
 ReaderImagePreview bodyPreview;
 ChapterRevisions revisions;
 ParagraphComments comments;BookPageIndex bookPages;String pageIndexKey="";int pageIndexToken;
 ChapterSource source;ChapterPrefetcher prefetcher;boolean foreground=false;
 LocalLibrary library;NovelApi api;ReaderSettings settings;String bookId,name;JSONArray directory;ReaderSurface surface;FrameLayout root,overlay;LinearLayout topMenu,bottomMenu,panel;TextView notice;boolean menuVisible=false,busy=false,destroyed=false;String panelKind="";int index=0,anchor=0,width=0,height=0,revision=0,loadToken=0;int battery=100;JSONObject chapter;final Map<Integer,JSONObject> chapters=new ConcurrentHashMap<>();final Map<Integer,ReaderPaginator> layouts=new ConcurrentHashMap<>();final Set<Integer> fetching=Collections.synchronizedSet(new HashSet<>());final ExecutorService typesetter=Executors.newSingleThreadExecutor();
 // A foreground miss must be able to start even when all general prefetch workers are busy.
 final ExecutorService entryWorker=Executors.newSingleThreadExecutor();
 final ExecutorService neighborTypesetter=Executors.newSingleThreadExecutor(task->new Thread(()->{
  android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
  task.run();
 },"reader-neighbor"));
 volatile int neighborGeneration;
 final Handler handler=new Handler(Looper.getMainLooper());Runnable retry;
 int d(float n){return dp(this,n);}int ink(){return settings.ink();}int muted(){return settings.muted();}int accent(){return settings.accent();}
 public void onCreate(Bundle state){super.onCreate(state);library=new LocalLibrary(this);api=new NovelApi(this,library);directorySource=(book,force)->api.directory(book,force);source=new ChapterSource(){
  public JSONObject fetch(String book,String id)throws Exception{return api.chapter(book,id);}
  public JSONObject entry(String book,String id)throws Exception{return api.chapter(book,id,false,true);}
 };prefetcher=new ChapterPrefetcher((book,id)->api.chapter(book,id),(book,id)->library.hasChapter(book,id),()->handler.post(()->{if(!destroyed&&foreground&&comments!=null)comments.warmUpcoming();}));settings=new ReaderSettings(this);bookId=getIntent().getStringExtra("book_id");name=getIntent().getStringExtra("book_name");if(bookId==null){finish();return;}if(name==null)name="正在阅读";if(state!=null){restoredId=state.getString("chapter","");index=state.getInt("index");anchor=state.getInt("offset");}Intent batteryIntent=registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));if(batteryIntent!=null)battery=Math.round(100f*batteryIntent.getIntExtra("level",100)/Math.max(1,batteryIntent.getIntExtra("scale",100)));root=new FrameLayout(this);root.setBackgroundColor(settings.paper());surface=new ReaderSurface(this,settings,this);root.addView(surface,new FrameLayout.LayoutParams(-1,-1));overlay=new FrameLayout(this);root.addView(overlay,new FrameLayout.LayoutParams(-1,-1));setContentView(root);comments=new ParagraphComments(this);revisions=new ChapterRevisions(this);immersive();applyBrightness();handler.postDelayed(tick,30000);message("正在翻开故事…",null);final boolean restored=state!=null&&state.containsKey("index");
 SyncEngine.Opening opening=!restored&&getIntent().getIntExtra("chapter_index",-1)<0
     ?SyncEngine.get(this).opening():null;
 NovelApi.async(()->{
   JSONArray entries=directorySource.fetch(bookId,false);
   if(opening!=null)opening.await();
   return entries;
 },(data,error)->{
   if(destroyed)return;
   if(error!=null){message(error,()->retryOpening(restored));return;}
   openInitial(data,restored,false);
 });}
 void retryOpening(boolean restored){
   message("正在刷新目录…",null);
   NovelApi.async(()->directorySource.fetch(bookId,true),(data,error)->{
     if(destroyed||chapter!=null)return;
     if(error!=null){if(directory!=null)missingChapter();else message(error,()->retryOpening(restored));return;}
     openInitial(data,restored,true);
   });
 }
 void openInitial(JSONArray data,boolean restored,boolean refreshed){
   if(data.length()==0){message("目录为空，点击重试",()->retryOpening(restored));return;}
   directory=data;
   int requested=getIntent().getIntExtra("chapter_index",-1);
   if(restored){
     if(!restoredId.isEmpty()){
       int found=-1;
       for(int i=0;i<data.length();i++)if(restoredId.equals(chapterId(i))){found=i;break;}
       if(found<0){
        if(!refreshed&&SyncEngine.online(this))retryOpening(true);else missingChapter();
        return;
       }
       index=found;
     }else index=Math.max(0,Math.min(index,data.length()-1));
     savedChapter=chapterId(index);
     savedOffset=anchor;
   }else if(requested>=0){
     index=Math.min(requested,data.length()-1);
     anchor=0;
   }else{
     LibrarySync.acceptDeferred(library.getWritableDatabase(),bookId);
     JSONObject p=library.progress(bookId);
     if(p!=null){
       String target=p.optString("chapter");
       int found=-1;
       for(int i=0;i<data.length();i++)if(target.equals(chapterId(i))){found=i;break;}
       // Never write a remote offset into chapter zero when the local directory is stale.
       if(found<0){
         if(!refreshed&&SyncEngine.online(this))retryOpening(false);
         else missingChapter();
         return;
       }
       index=found;
       anchor=p.optInt("offset");
       savedChapter=target;
       savedOffset=anchor;
       String tail=getSharedPreferences("reader_tail",0).getString(bookId,"");
       if(BubbleWindow.resumeNext(tail,target,anchor,index,data.length()))resumeNextId=chapterId(index+1);
     }
   }
   open(index,anchor);
 }
 AlertDialog missingDialog;
 void missingChapter(){
   clearMessage();
   if(missingDialog!=null)missingDialog.dismiss();
   missingDialog=new AlertDialog.Builder(this).setMessage("本机目录中暂无进度对应的章节，已保留阅读进度。")
     .setPositiveButton("刷新目录",(d,w)->retryOpening(false))
     .setNegativeButton("选择章节",(d,w)->catalog(false))
     .setOnCancelListener(d->finish()).show();
 }
 void loadDirectory(){message("正在加载目录…",null);NovelApi.async(()->directorySource.fetch(bookId,true),(data,error)->{if(destroyed)return;if(error!=null)message(error,()->loadDirectory());else{directory=data;index=Math.max(0,Math.min(index,data.length()-1));open(index,anchor);}});}
 void immersive(){getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE|View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);}
 public void onWindowFocusChanged(boolean focus){super.onWindowFocusChanged(focus);if(focus)immersive();}
 void applyBrightness(){WindowManager.LayoutParams a=getWindow().getAttributes();a.screenBrightness=settings.brightness;getWindow().setAttributes(a);}
 final Runnable tick=new Runnable(){public void run(){if(destroyed)return;android.os.BatteryManager manager=(android.os.BatteryManager)getSystemService(BATTERY_SERVICE);int value=manager.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY);if(value>=0&&value<=100)battery=value;surface.invalidate();handler.postDelayed(this,30000);}};
 boolean pageMetadataUnavailable;
 public String bookProgress(ReaderSurface.Frame f){
  if(bookPages!=null)return bookPages.label(f);
  return pageMetadataUnavailable?"第 "+(f.chapterIndex+1)+" / "+f.totalChapters+" 章":"全书页码计算中";
 }
 void startBookPages(){startBookPages(false);}
 void startBookPages(boolean silent){
  if(destroyed||surface.frame==null||directory==null)return;
  final ReaderSettings snapshot=new ReaderSettings(this);final ReaderPaginator layout=surface.frame.layout;final JSONArray pageDirectory=directory;
  final String key=BookPageIndex.profile(width,height,getResources().getDisplayMetrics().density,getResources().getDisplayMetrics().scaledDensity,snapshot)+":"+pageDirectory.toString();
  if(key.equals(pageIndexKey))return;pageIndexKey=key;bookPages=null;final int token=++pageIndexToken;surface.invalidate();
  NovelApi.async(()->new BookPageIndex(this,bookId,pageDirectory,api.pageMetadata(bookId,pageDirectory),layout,getResources().getDisplayMetrics().scaledDensity,snapshot),(value,error)->{
   if(destroyed||token!=pageIndexToken)return;
   if(error!=null){
    pageMetadataUnavailable=true;surface.invalidate();surface.describeFrame();
    // Keep page turns local while disconnected. Retry on re-entry or a new directory.
    return;
   }
   pageMetadataUnavailable=false;
   bookPages=value;for(Map.Entry<Integer,ReaderPaginator> entry:layouts.entrySet()){int at=entry.getKey();if(at>=0&&at<directory.length())bookPages.record(chapterId(at),entry.getValue());}
   surface.invalidate();surface.describeFrame();
  });
 }
 public boolean canTurn(){return !busy;}
 public int battery(){return battery;}
 public boolean charging(){BatteryManager manager=(BatteryManager)getSystemService(BATTERY_SERVICE);return manager!=null&&manager.isCharging();}
 public void sized(int w,int h){if(w==width&&h==height)return;width=w;height=h;layouts.clear();revision++;bookPages=null;pageIndexKey="";pageIndexToken++;if(chapter!=null||pendingChapter!=null)reflow();}
 void message(String text,Runnable retry){this.retry=retry;if(notice==null){notice=PaperUi.text(this,"",13,muted());notice.setGravity(Gravity.CENTER);notice.setPadding(d(20),d(14),d(20),d(14));notice.setOnClickListener(v->{if(this.retry!=null)this.retry.run();});FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(-1,-2,Gravity.CENTER);lp.leftMargin=d(24);lp.rightMargin=d(24);root.addView(notice,lp);}notice.setText(text+(retry==null?"":"  ·  点击重试"));notice.setTextColor(muted());notice.setBackground(bg(this,settings.surface(),10));notice.setVisibility(View.VISIBLE);notice.bringToFront();if(chapter!=null){FrameLayout.LayoutParams lp=(FrameLayout.LayoutParams)notice.getLayoutParams();lp.gravity=Gravity.TOP;lp.topMargin=d(42);notice.setLayoutParams(lp);}}
 void clearMessage(){if(notice!=null){notice.setVisibility(View.GONE);notice.setText("");}retry=null;}
 String chapterId(int i){return directory.optJSONObject(i).optString("id");}
 void open(int target,int offset){open(target,offset,false);}
 void open(int target,int offset,boolean remote){if(bodyPreview!=null){bodyPreview.dismiss();bodyPreview=null;}if(directory==null||target<0||target>=directory.length())return;neighborGeneration++;prefetcher.cancel();if(comments!=null){comments.stopWarm();comments.dismiss();}if(!remote)save();hideOverlays();busy=true;pendingChapter=null;int token=++loadToken;chapterLoading(token);JSONObject available=chapters.get(target);
  if(revisions.deferred!=null&&chapterId(target).equals(revisions.deferred.optString("id")))available=revisions.deferred;
  if(available!=null&&!chapterId(target).equals(available.optString("id")))available=null;
  if(available!=null){finishOpen(target,offset,available,token,remote);return;}final boolean bubbles=settings.comments;final String targetId=chapterId(target);NovelApi.async(entryWorker,()->bubbles?source.entry(bookId,targetId):source.fetch(bookId,targetId),(data,error)->{if(destroyed||token!=loadToken)return;if(error==null&&(data==null||!targetId.equals(data.optString("id"))||target>=directory.length()||!targetId.equals(chapterId(target)))){
  cancelLoadingNotice();busy=false;message("章节已变动，请重新选择",null);return;
 }
 if(error!=null){cancelLoadingNotice();busy=false;
 OfflineStore local=new OfflineStore(library,bookId);
 if(!local.saved.contains(chapterId(target))&&!local.saved.isEmpty()){
   if(chapter==null){
    for(int i=0;i<directory.length();i++)if(local.saved.contains(chapterId(i))){
     int first=i;
     new AlertDialog.Builder(this).setMessage("当前章节暂不可用，打开已下载的第 "+(first+1)+" 章？")
       .setPositiveButton("离线阅读",(d,w)->open(first,0)).setNegativeButton("重试",(d,w)->open(target,offset,remote))
       .setOnCancelListener(d->finish()).show();return;
    }
   }
   message("此章未下载，请联网后重试",()->open(target,offset,remote));return;
 }
 message(error,()->open(target,offset,remote));return;}finishOpen(target,offset,data,token,remote);});}
 String resumeNextId="";
 void rememberTail(){
  if(busy||chapter==null||surface==null||surface.frame==null)return;
  ReaderSurface.Frame f=surface.frame;
  if(!f.id.equals(chapter.optString("id")))return;
  getSharedPreferences("reader_tail",0).edit().putString(bookId,
    BubbleWindow.tailPosition(f.id,anchor,f.pageIndex,f.layout.pages.size())).apply();
 }
 void finishOpen(int target,int offset,JSONObject data,int token){finishOpen(target,offset,data,token,false);}
 void finishOpen(int target,int offset,JSONObject data,int token,boolean remote){if(destroyed||token!=loadToken)return;
  busy=true;
  String next=resumeNextId;resumeNextId="";
  if(foreground&&!next.isEmpty()&&target+1<directory.length()&&next.equals(chapterId(target+1))){
   // The current body is available. Overlap the next download with restoring the current bubbles.
   boolean withBubbles=settings.comments;
   NovelApi.async(()->withBubbles?source.entry(bookId,next):source.fetch(bookId,next),(body,error)->{
    if(destroyed||!foreground||token!=loadToken||body==null||!next.equals(body.optString("id"))
       ||target+1>=directory.length()||!next.equals(chapterId(target+1)))return;
    chapters.putIfAbsent(target+1,body);trimPages(ReadingSession.CAPACITY);
    if(!busy&&index==target)comments.warmUpcoming();
   });
  }
  comments.beforeEntry(data,ChapterRevisions.displayOffset(data,offset),(value,reserve)->{
   if(!destroyed&&token==loadToken)layoutEntry(target,offset,data,remote,value,reserve);
  });
 }
 void layoutEntry(int target,int offset,JSONObject data,boolean remote,ParagraphSnapshot bubbles){
  layoutEntry(target,offset,data,remote,bubbles,comments.reserved(data));
 }
 void layoutEntry(int target,int offset,JSONObject data,boolean remote,ParagraphSnapshot bubbles,boolean reserve){
  pendingReserve=reserve;
  pendingBubbles=bubbles;pendingChapter=data;pendingIndex=target;pendingAnchor=offset;pendingRemote=remote;revision++;reflow();}
 void reflow(){neighborGeneration++;final JSONObject data=pendingChapter!=null?pendingChapter:chapter;if(data==null||width<1||height<1)return;busy=true;surface.cancelAnimation();final int rev=revision,token=loadToken,job=++layoutJob,chapterIndex=pendingChapter!=null?pendingIndex:index,w=width,h=height,requested=pendingChapter!=null?pendingAnchor:anchor;final boolean opening=pendingChapter!=null,remote=pendingRemote;final ReaderSettings snapshot=new ReaderSettings(this);
  final ParagraphSnapshot bubbles=opening?pendingBubbles:comments.current;
  final boolean reserve=snapshot.comments&&(opening?pendingReserve:comments.reserved(data));
  final Map<Integer,Long> inlineCounts=snapshot.comments&&bubbles!=null&&bubbles.matches(data)?bubbles.counts:Collections.emptyMap();
  ReaderPaginator cached=layouts.get(chapterIndex);
  JSONObject prior=chapters.get(chapterIndex);
  boolean reuse=opening&&cached!=null&&prior!=null&&sameEdition(prior,data)
      &&cached.width==w&&cached.height==h&&cached.comments==snapshot.comments
      &&cached.reserved==reserve&&(reserve||cached.commentParagraphs.equals(inlineCounts.keySet()));
  typesetter.execute(()->{if(job!=layoutJob||destroyed)return;try{ReaderPaginator layout=reuse?cached:new ReaderPaginator(data.optString("text"),data.optString("title"),w,h,getResources().getDisplayMetrics().density,getResources().getDisplayMetrics().scaledDensity,snapshot,inlineCounts,data.optJSONArray("images"),()->job!=layoutJob,reserve);handler.post(()->{if(destroyed||rev!=revision||token!=loadToken||job!=layoutJob)return;
   if(!foreground){deferredLayout=true;return;}deferredLayout=false;
   if(opening){index=chapterIndex;chapter=data;pendingChapter=null;if(remote){savedChapter=data.optString("id");savedOffset=requested;}}
   if(opening){comments.enter(data,pendingBubbles,layout.reserved);pendingBubbles=null;pendingReserve=false;}chapters.put(index,data);layouts.put(index,layout);int page=layout.locate(ChapterRevisions.displayOffset(data,requested));
   // Keep the exact cross-device character anchor until a real page turn.
   boolean keepAnchor=remote||(data.optString("id").equals(savedChapter)&&requested==savedOffset);
   anchor=requested!=Integer.MAX_VALUE&&(keepAnchor||(requested>=0&&requested<=layout.text.length()))?requested:layout.anchorForPage(page);
   if(bookPages!=null)bookPages.record(data.optString("id"),layout);cancelLoadingNotice();clearMessage();displayFrame(new ReaderSurface.Frame(data.optString("id"),data.optString("title"),index,directory.length(),layout,page),opening);busy=false;showImageNotice();startBookPages();save();prepareNeighbors(opening);showRemoteProgress();});}catch(Exception e){handler.post(()->{if(!destroyed&&rev==revision&&token==loadToken&&job==layoutJob){cancelLoadingNotice();busy=false;message("排版失败，请重试",()->reflow());}});}});}
 public Map<Integer,Long> commentCounts(String id){return comments==null?Collections.emptyMap():comments.counts(id);}
 void showImageNotice(){if(chapter!=null&&!chapter.optString("image_notice").isEmpty())message(chapter.optString("image_notice"),()->{if(chapter.optBoolean("image_refresh"))new AlertDialog.Builder(this).setMessage("上游章节正文已变化，刷新后书签和阅读位置可能对应不同内容。是否刷新？").setPositiveButton("刷新章节",(dialog,which)->refreshBody(true)).setNegativeButton("取消",null).show();else refreshBody(false);});}
 void refreshBody(boolean force){if(busy||chapter==null)return;final int target=index,offset=anchor,token=++loadToken;final String id=chapter.optString("id");busy=true;message("正在更新正文图片…",null);NovelApi.async(()->api.chapter(bookId,id,force),(data,error)->{if(destroyed||token!=loadToken)return;if(error!=null){busy=false;message(error,()->refreshBody(force));return;}layoutEntry(target,offset,data,false,comments.current);});}
 public void image(BodyImages.Image image){if(busy||surface.animating()||surface.dragging)return;surface.images.request(image.url,true);if(bodyPreview!=null)bodyPreview.dismiss();bodyPreview=new ReaderImagePreview(this,image.url);bodyPreview.show();}
 public void paragraph(int start){if(comments!=null)comments.open(start);}
 static boolean sameEdition(JSONObject a,JSONObject b){
  for(String key:new String[]{"id","item_version","text","title","images"})
   if(!a.optString(key).equals(b.optString(key)))return false;
  return true;
 }
 final LinkedHashSet<Integer> recent=new LinkedHashSet<>();
 void trimPages(int limit){
  recent.retainAll(chapters.keySet());
  for(int pos:chapters.keySet())recent.add(pos);
  recent.remove(index);recent.add(index);
  Iterator<Integer> it=recent.iterator();
  while(it.hasNext()&&recent.size()>limit){
   int pos=it.next();
   if(Math.abs(pos-index)<=1)continue;
   it.remove();chapters.remove(pos);layouts.remove(pos);
  }
 }
 @Override public void onTrimMemory(int level){
  super.onTrimMemory(level);
  if(level>=TRIM_MEMORY_RUNNING_LOW&&comments!=null){
   trimPages(3);comments.session.trim(3);
  }
 }
 void prepareNeighbors(){prepareNeighbors(false);}
 void prepareNeighbors(boolean entered){revisions.leaveIfNeeded();applyPendingEntryDirectory();refreshDirectoryOnEntry();drainDirectoryChapterCheck();revisions.enter();if(comments!=null)comments.nearby();surface.warmPages();for(int i:new int[]{index+1,index-1})prepare(i);warmUpcoming();trimPages(ReadingSession.CAPACITY);}
 void prepare(int target){if(directory==null||target<0||target>=directory.length()||layouts.containsKey(target)||!fetching.add(target))return;final int rev=revision,w=width,h=height,generation=neighborGeneration;
  final String id=chapterId(target);
  final ReaderSettings snapshot=new ReaderSettings(this);
  ReaderSurface.Frame current=surface.frame;
  boolean imminent=foreground&&settings.comments&&target==index+1&&current!=null
    &&BubbleWindow.nearEnd(current.pageIndex,current.layout.pages.size());
  NovelApi.IO.execute(()->{try{
   JSONObject data=chapters.get(target);
   if(data==null)data=imminent?source.entry(bookId,id):source.fetch(bookId,id);
   final JSONObject value=data;
   // Begin bubble verification as soon as the body arrives, before pagination.
   handler.post(()->{
    if(!destroyed&&foreground&&!busy&&generation==neighborGeneration&&rev==revision&&target==index+1&&target<directory.length()
       &&id.equals(chapterId(target))&&id.equals(value.optString("id"))){
     chapters.put(target,value);trimPages(ReadingSession.CAPACITY);comments.warmUpcoming();
    }
   });
   neighborTypesetter.execute(()->{
    try{
     if(generation!=neighborGeneration)throw new CancellationException();
     if(snapshot.comments)comments.session.restore(value,comments.api);
     ParagraphSnapshot prepared=comments.prepared(value);
     Map<Integer,Long> counts=prepared==null?Collections.emptyMap():prepared.counts;
     ReaderPaginator layout=new ReaderPaginator(value.optString("text"),value.optString("title"),w,h,
       getResources().getDisplayMetrics().density,getResources().getDisplayMetrics().scaledDensity,
       snapshot,counts,value.optJSONArray("images"),()->generation!=neighborGeneration,comments.reserved(value));
     handler.post(()->{
      fetching.remove(target);
      if(destroyed||busy||target==index||Math.abs(target-index)>1||target>=directory.length())return;
      if(generation!=neighborGeneration||rev!=revision||!id.equals(chapterId(target))
          ||!id.equals(value.optString("id"))||prepared!=comments.prepared(value)){
       if(id.equals(value.optString("id")))prepare(target);
       return;
      }
      chapters.put(target,value);layouts.put(target,layout);trimPages(ReadingSession.CAPACITY);comments.warmUpcoming();
      if(bookPages!=null&&bookPages.record(id,layout))surface.invalidate();
      surface.warmPages();
     });
    }catch(CancellationException ignored){
     handler.post(()->{
      fetching.remove(target);
      if(!destroyed&&!busy&&foreground&&Math.abs(target-index)==1)prepare(target);
     });
    }catch(Exception failure){fetching.remove(target);}
   });
  }catch(Exception failure){fetching.remove(target);}});
 }
 void neighborCommentsChanged(String id){if(destroyed||directory==null)return;for(int target:new int[]{index-1,index+1})if(target>=0&&target<directory.length()&&id.equals(chapterId(target))){layouts.remove(target);prepare(target);}surface.refreshVisuals();surface.warmPages();surface.invalidate();}
 void warmUpcoming(){if(!foreground||destroyed||directory==null||prefetcher==null)return;List<String> ids=new ArrayList<>();for(int i=0;i<directory.length();i++)ids.add(chapterId(i));prefetcher.update(bookId,ids,index);if(comments!=null)comments.warmUpcoming();}
 final Runnable remoteChanged=()->showRemoteProgress();
 void showRemoteProgress(){if(!foreground||destroyed||busy||directory==null||surface==null||surface.frame==null)return;JSONObject remote=LibrarySync.readerPosition(library.getReadableDatabase(),bookId,chapter.optString("id"),anchor);if(remote==null)return;if(remote.optString("chapter").equals(chapter.optString("id"))&&remote.optInt("offset")==anchor)return;message("另一设备有新进度 · 点击继续",()->{JSONObject target=LibrarySync.readerPosition(library.getReadableDatabase(),bookId,chapter.optString("id"),anchor);if(target==null)return;for(int i=0;i<directory.length();i++)if(chapterId(i).equals(target.optString("chapter"))){LibrarySync.acceptDeferred(library.getWritableDatabase(),bookId);open(i,target.optInt("offset"),true);return;}message("远端章节尚未出现在本地目录，请刷新目录",()->loadDirectory());});}
 @Override protected void onResume(){super.onResume();SyncEngine.activeBook=bookId;SyncEngine.listeners.add(remoteChanged);foreground=true;if(comments!=null)comments.resume();if(deferredLayout){deferredLayout=false;reflow();}refreshFontSelection();refreshDirectoryOnEntry();if(surface!=null)surface.resumeRendering();
  // Unlocking resumes the displayed page. Only a real chapter entry checks bubble expiry.
  if(!busy&&chapter!=null){prepare(index+1);prepare(index-1);}warmUpcoming();if(revisions!=null){revisions.enter();revisions.apply();}showRemoteProgress();}
 public ReaderSurface.Frame adjacent(int dir){if(busy||surface.frame==null)return null;ReaderSurface.Frame f=surface.frame;int p=f.pageIndex+dir;if(p>=0&&p<f.layout.pages.size())return new ReaderSurface.Frame(f.id,f.title,index,directory.length(),f.layout,p);int target=index+dir;if(target<0||target>=directory.length())return null;ReaderPaginator l=layouts.get(target);JSONObject data=chapters.get(target);if(l==null||data==null||!chapterId(target).equals(data.optString("id")))return null;
  ParagraphSnapshot selected=comments.prepared(data);
  if(!comments.ready(data,l,selected))return null;
  return new ReaderSurface.Frame(data.optString("id"),data.optString("title"),target,directory.length(),l,dir>0?0:l.pages.size()-1,selected);}
 public void commit(ReaderSurface.Frame frame){
  boolean changedChapter=index!=frame.chapterIndex;
  if(frame.chapterIndex<0||frame.chapterIndex>=directory.length()||!frame.id.equals(chapterId(frame.chapterIndex)))return;
  JSONObject body=chapters.get(frame.chapterIndex);
  if(body==null||!frame.id.equals(body.optString("id"))||layouts.get(frame.chapterIndex)!=frame.layout)return;
  // The gesture owns the chosen snapshot. Expiry during settlement cannot undo its choice.
  ParagraphSnapshot selected=frame.selected!=null?frame.selected:comments.prepared(body);
  if(changedChapter&&!comments.ready(body,frame.layout,selected)){
   open(frame.chapterIndex,frame.chapterIndex>index?0:Integer.MAX_VALUE);return;
  }
  pendingChapter=null;loadToken++;layoutJob++;cancelLoadingNotice();index=frame.chapterIndex;chapter=chapters.get(index);anchor=frame.offset();if(changedChapter)comments.enter(chapter,selected,frame.layout.reserved);if(bookPages!=null&&frame.chapterIndex<bookPages.counts.length)bookPages.record(frame.id,frame.layout);displayFrame(frame,true);save();prepareNeighbors(changedChapter);}
 public void needChapter(int dir){if(busy||directory==null)return;int target=index+dir;if(target>=directory.length()&&dir>0){checkForNewChapter();return;}if(target<0){message("已经是第一页",null);handler.postDelayed(()->clearMessage(),1600);return;}open(target,dir>0?0:Integer.MAX_VALUE);}
 void applyDirectory(JSONArray data){recent.clear();String current=chapter==null?"":chapter.optString("id");int found=-1;for(int i=0;i<data.length();i++)if(current.equals(data.optJSONObject(i).optString("id"))){found=i;break;}if(found<0)throw new IllegalStateException("新目录中未找到当前章节，请稍后重试");bookPages=null;pageIndexKey="";pageIndexToken++;directory=data;index=found;revision++;chapters.clear();layouts.clear();chapters.put(index,chapter);ReaderSurface.Frame f=surface.frame;if(f!=null){layouts.put(index,f.layout);surface.setFrame(new ReaderSurface.Frame(f.id,f.title,index,data.length(),f.layout,f.pageIndex));}startBookPages();save();prepareNeighbors();}
 void checkForNewChapter(){if(refreshingDirectory||chapter==null||surface.frame==null)return;refreshingDirectory=true;final int token=loadToken,page=surface.frame.pageIndex;final String current=chapter.optString("id");message("正在检查新章节…",null);NovelApi.async(()->directorySource.fetch(bookId,true),(data,error)->{refreshingDirectory=false;if(destroyed||token!=loadToken||chapter==null||!current.equals(chapter.optString("id"))||surface.frame==null||surface.frame.pageIndex!=page){if(!destroyed&&!busy&&notice!=null&&"正在检查新章节…".contentEquals(notice.getText()))clearMessage();return;}if(error!=null){message("检查新章节失败："+error,()->checkForNewChapter());return;}try{applyDirectory(data);}catch(Exception e){message(e.getMessage(),()->checkForNewChapter());return;}if(index+1<directory.length()){open(index+1,0);}else{message("已是最新章节，暂无更新",null);handler.postDelayed(()->{if(!destroyed&&token==loadToken&&retry==null)clearMessage();},2200);}});}

 public void center(){if(!panelKind.isEmpty()){closePanel();return;}if(menuVisible)hideOverlays();else showMenu();}
 String savedChapter="";int savedOffset=-1;
 void save(){if(chapter==null||surface.frame==null||busy)return;String current=chapter.optString("id");if(current.equals(savedChapter)&&anchor==savedOffset)return;savedChapter=current;savedOffset=anchor;library.progress(bookId,chapter.optString("id"),revisions.savedOffset(chapter,anchor),index,directory.length(),chapter.optString("title"));}
 TextView label(String value){TextView t=text(this,value,13,muted());t.setGravity(Gravity.CENTER_VERTICAL);return t;}
 OfflinePanel downloads;
 Book shelfBook;TextView shelfAction;boolean addingToShelf;
 Book currentShelfBook(){
  if(shelfBook!=null)return shelfBook;
  shelfBook=library.book(bookId);
  if(shelfBook==null){try{String raw=getIntent().getStringExtra("book");if(raw!=null){Book supplied=new Book(new JSONObject(raw));if(bookId.equals(supplied.id))shelfBook=supplied;}}catch(Exception ignored){}}
  return shelfBook;
 }
 void updateShelfAction(){
  if(shelfAction==null)return;
  boolean added=library.contains(bookId);
  shelfAction.setText(added?"✓ 已在书架":addingToShelf?"加入中…":"＋ 加入书架");
  shelfAction.setTextColor(added?muted():accent());
  shelfAction.setBackground(added?bg(this,Color.TRANSPARENT,6):bg(this,settings.night?0xff3c4833:0xffe6ebde,6));
  shelfAction.setEnabled(!added&&!addingToShelf);
  shelfAction.setContentDescription(added?"已在书架":addingToShelf?"正在加入书架":"加入书架");
 }
 void addCurrentToShelf(){
  if(addingToShelf||library.contains(bookId))return;
  Book book=currentShelfBook();
  if(book!=null){finishShelfAdd(book);return;}
  addingToShelf=true;updateShelfAction();
  NovelApi.async(()->api.detail(bookId),(value,error)->{
   if(destroyed||isFinishing())return;
   addingToShelf=false;
   if(error!=null||value==null||!bookId.equals(value.id)){updateShelfAction();Toast.makeText(this,"加入失败，请重试",Toast.LENGTH_SHORT).show();return;}
   finishShelfAdd(value);
  });
 }
 void finishShelfAdd(Book book){
  try{library.add(book);if(!library.contains(bookId))throw new IllegalStateException("Shelf insert failed");shelfBook=book;save();Toast.makeText(this,"已加入书架",Toast.LENGTH_SHORT).show();}
  catch(Exception error){Toast.makeText(this,"加入失败，请重试",Toast.LENGTH_SHORT).show();}
  updateShelfAction();
 }
 void addShelfAction(LinearLayout parent){
  FrameLayout hit=new FrameLayout(this);hit.setPadding(d(4),d(6),d(4),d(6));
  shelfAction=text(this,"",13,accent());shelfAction.setGravity(Gravity.CENTER);shelfAction.setSingleLine();shelfAction.setEllipsize(android.text.TextUtils.TruncateAt.END);shelfAction.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
  shelfAction.setOnClickListener(v->addCurrentToShelf());hit.setOnClickListener(v->addCurrentToShelf());
  hit.addView(shelfAction,new FrameLayout.LayoutParams(-1,-1));parent.addView(hit,new LinearLayout.LayoutParams(d(100),d(44)));updateShelfAction();
 }
 void showMore(){
  List<String> actions=new ArrayList<>(Arrays.asList(marked()?"移除本页书签":"添加本页书签","查看书签",settings.comments?"隐藏段评":"显示段评","刷新当前章节"));
  if(library.contains(bookId))actions.add("移出书架");
  new AlertDialog.Builder(this).setItems(actions.toArray(new String[0]),(dialog,which)->{
   if(which==0)toggleBookmark();
   else if(which==1)catalog(true);
   else if(which==2){settings.comments=!settings.comments;comments.retry();settingChanged();hideOverlays();}
   else if(which==3){hideOverlays();revisions.check(true,true);}
   else {try{currentShelfBook();library.remove(bookId);updateShelfAction();Toast.makeText(this,"已移出书架，阅读进度保留",Toast.LENGTH_SHORT).show();}catch(Exception error){Toast.makeText(this,"移出失败，请重试",Toast.LENGTH_SHORT).show();}}
  }).show();
 }
 TextView item(String label,Runnable action){TextView v=button(this,label,action);v.setTextColor(ink());v.setBackgroundColor(Color.TRANSPARENT);return v;}
 void showMenu(){surface.cancelAnimation();menuVisible=true;panelKind="";overlay.removeAllViews();overlay.setVisibility(View.VISIBLE);View dismiss=new View(this);dismiss.setOnClickListener(v->hideOverlays());overlay.addView(dismiss,new FrameLayout.LayoutParams(-1,-1));topMenu=row(this);topMenu.setPadding(d(8),d(20),d(8),d(8));topMenu.setBackgroundColor(settings.surface());topMenu.addView(icon(this,"返回",ink(),44,()->finish()));TextView title=text(this,name,15,ink());title.setSingleLine();title.setEllipsize(android.text.TextUtils.TruncateAt.END);topMenu.addView(title,new LinearLayout.LayoutParams(0,-2,1));addShelfAction(topMenu);downloads=new OfflinePanel(this);topMenu.addView(icon(this,"更多",ink(),44,()->showMore()));overlay.addView(topMenu,new FrameLayout.LayoutParams(-1,-2,Gravity.TOP));bottomMenu=col(this);bottomMenu.setPadding(d(16),d(10),d(16),d(16));bottomMenu.setBackgroundColor(settings.paper());LinearLayout progress=row(this);progress.addView(item("上一章",()->open(index-1,0)));SeekBar seek=new SeekBar(this);seek.setMax(Math.max(1,directory==null?1:directory.length()-1));seek.setProgress(index);seek.setProgressTintList(android.content.res.ColorStateList.valueOf(accent()));seek.setThumbTintList(android.content.res.ColorStateList.valueOf(accent()));seek.setContentDescription("按章节调整阅读进度");seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){public void onProgressChanged(SeekBar s,int p,boolean user){}public void onStartTrackingTouch(SeekBar s){}public void onStopTrackingTouch(SeekBar s){open(s.getProgress(),0);}});progress.addView(seek,new LinearLayout.LayoutParams(0,d(48),1));progress.addView(item("下一章",()->open(index+1,0)));bottomMenu.addView(progress);bottomMenu.addView(readerTools(false));overlay.addView(bottomMenu,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));overlay.bringToFront();}
 void hideOverlays(){menuVisible=false;panelKind="";overlay.removeAllViews();overlay.setVisibility(View.GONE);immersive();idle();}
 void closePanel(){panelKind="";showMenu();}
 boolean marked(){return chapter!=null&&library.bookmark(bookId,chapter.optString("id"),anchor);}
 void toggleBookmark(){if(chapter==null)return;library.toggleBookmark(bookId,chapter.optString("id"),anchor,chapter.optString("title"));message(marked()?"已添加书签":"已移除书签",null);handler.postDelayed(()->clearMessage(),1500);}
 LinearLayout beginPanel(String kind,String title){menuVisible=true;panelKind=kind;overlay.removeAllViews();overlay.setVisibility(View.VISIBLE);View dim=new View(this);dim.setBackgroundColor(0x18000000);dim.setOnClickListener(v->closePanel());overlay.addView(dim,new FrameLayout.LayoutParams(-1,-1));panel=col(this);panel.setPadding(d(20),d(10),d(20),d(22));panel.setBackground(bg(this,settings.surface(),18));LinearLayout head=row(this);TextView heading=text(this,title,17,ink());heading.setGravity(Gravity.CENTER_VERTICAL);head.addView(heading,new LinearLayout.LayoutParams(0,d(48),1));head.addView(item("完成",()->closePanel()));panel.addView(head);overlay.bringToFront();return panel;}
 void options(LinearLayout parent,String label,String[] choices,int selected,java.util.function.IntConsumer change){LinearLayout row=row(this);row.addView(label(label),new LinearLayout.LayoutParams(d(48),d(45)));for(int i=0;i<choices.length;i++){final int n=i;TextView option=item(choices[i],()->change.accept(n));option.setTextSize(13);if(i==selected){option.setTextColor(settings.night?accent():ink());option.setBackground(bg(this,settings.night?0xff354033:SOFT,8));}row.addView(option,new LinearLayout.LayoutParams(0,d(40),1));}parent.addView(row,new LinearLayout.LayoutParams(-1,d(52)));}
 Dialog fontDialog;LinearLayout fontChoices;
 final Runnable fontsChanged=()->{refreshFontSelection();renderFontChoices();};
 void refreshFontSelection(){if(settings==null)return;String before=settings.fontKey;settings.refreshTypeface();if(!before.equals(settings.fontKey)){if(surface!=null&&surface.frame!=null)settingChanged();else settings.save();}}
 void closeFontPicker(){if(settings!=null)settings.fonts.remove(fontsChanged);if(fontDialog!=null){fontDialog.dismiss();fontDialog=null;}fontChoices=null;}
 void showFontPicker(){
  closeFontPicker();fontDialog=new Dialog(this);fontDialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
  LinearLayout box=col(this);box.setPadding(d(20),d(16),d(20),d(12));box.setBackground(bg(this,settings.paper(),18));
  TextView heading=text(this,"阅读字体",18,ink());heading.setTypeface(null,Typeface.BOLD);box.addView(heading);gap(box,8);
  TextView intro=text(this,"系统字体无需下载。可选字体下载完成后可离线使用。",12,muted());intro.setLineSpacing(d(3),1);box.addView(intro);gap(box,12);
  ScrollView scroll=new ScrollView(this);fontChoices=col(this);scroll.addView(fontChoices);box.addView(scroll,new LinearLayout.LayoutParams(-1,-2));
  TextView done=PaperUi.button(this,"完成",this::closeFontPicker);done.setTextColor(ink());box.addView(done,new LinearLayout.LayoutParams(-1,d(48)));
  fontDialog.setContentView(box);fontDialog.setOnDismissListener(dialog->{settings.fonts.remove(fontsChanged);fontDialog=null;fontChoices=null;});fontDialog.show();Window w=fontDialog.getWindow();if(w!=null){w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));w.setLayout(Math.min(getResources().getDisplayMetrics().widthPixels-d(32),d(420)),-2);}
  settings.fonts.observe(fontsChanged);
 }
 TextView fontAction(String label,Runnable click){TextView view=text(this,label,13,accent());view.setGravity(Gravity.CENTER);view.setMinHeight(d(48));view.setPadding(d(8),0,d(8),0);view.setOnClickListener(v->click.run());return view;}
 void renderFontChoices(){
  if(fontChoices==null)return;fontChoices.removeAllViews();
  TextView system=fontAction("系统字体"+(ReaderFonts.SYSTEM.equals(settings.fontFamily)?" · 已选用":" · 使用"),()->{selectReaderFont(ReaderFonts.SYSTEM);renderFontChoices();});system.setContentDescription("使用系统字体");fontChoices.addView(system,new LinearLayout.LayoutParams(-1,d(48)));
  for(String id:settings.fonts.ids()){
   ReaderFonts.State state=settings.fonts.state(id);boolean ready=settings.fonts.available(id);boolean selected=id.equals(settings.fontFamily);
   LinearLayout block=col(this);block.setPadding(0,d(8),0,d(6));TextView title=text(this,state.font.name,16,ink());title.setTypeface(null,Typeface.BOLD);block.addView(title);
   String detail=state.downloading?"正在下载 "+(state.received*100/state.font.size)+"% · "+UpdateRelease.bytes(state.received)+" / "+UpdateRelease.bytes(state.font.size):ready?selected?"已下载 · 正在使用":"已下载 · 可离线使用":state.error.isEmpty()?"可选下载 · "+UpdateRelease.bytes(state.font.size):state.error;
   TextView status=text(this,detail,12,muted());status.setContentDescription(state.font.name+"下载状态："+detail);status.setPadding(0,d(6),0,d(4));block.addView(status);
   if(state.downloading){ProgressBar progress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);progress.setMax(100);progress.setProgress((int)(state.received*100/state.font.size));progress.setProgressTintList(android.content.res.ColorStateList.valueOf(accent()));block.addView(progress,new LinearLayout.LayoutParams(-1,d(6)));}
   LinearLayout actions=row(this);TextView use=fontAction(state.downloading?"下载中…":ready?selected?"已选用":"使用":state.error.isEmpty()?"下载字体":"重试下载",()->{if(settings.fonts.available(id)){selectReaderFont(id);renderFontChoices();}else settings.fonts.download(id);});use.setContentDescription(state.font.name+"："+(ready?"使用":"下载"));use.setEnabled(!state.downloading&&!selected);actions.addView(use,new LinearLayout.LayoutParams(0,d(48),1));
   if(ready||state.downloading){TextView remove=fontAction(state.downloading?"取消":"删除",()->{if(state.downloading){deleteReaderFont(id);return;}new AlertDialog.Builder(this).setTitle("删除"+state.font.name+"？").setMessage("删除后可重新下载。正在使用该字体时将切回系统字体。").setPositiveButton("删除",(dialog,which)->deleteReaderFont(id)).setNegativeButton("取消",null).show();});remove.setContentDescription(state.font.name+"：删除或取消下载");actions.addView(remove,new LinearLayout.LayoutParams(0,d(48),1));}
   TextView link=fontAction("下载链接",()->{((android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText(state.font.name+"下载链接",state.font.url));Toast.makeText(this,"独立下载链接已复制",Toast.LENGTH_SHORT).show();});actions.addView(link,new LinearLayout.LayoutParams(0,d(48),1));block.addView(actions);View rule=new View(this);rule.setBackgroundColor(settingTrack());block.addView(rule,new LinearLayout.LayoutParams(-1,d(1)));fontChoices.addView(block);
  }
 }
 void deleteReaderFont(String id){try{settings.fonts.delete(id);refreshFontSelection();renderFontChoices();}catch(java.io.IOException e){Toast.makeText(this,e.getMessage(),Toast.LENGTH_SHORT).show();}}
 void selectReaderFont(String id){if(settings.selectFont(id)){settingChanged();}}
 void settingChanged(){bookPages=null;pageIndexKey="";pageIndexToken++;surface.invalidatePageImages();settings.save();surface.settings=settings;layouts.clear();revision++;reflow();}
 int settingTrack(){return settings.night?0xff343a34:0xffdad7c3;}
 int settingSelected(){return settings.night?0xff515a50:0xfffaf4df;}
 TextView settingLabel(String title){TextView t=text(this,title,13,ink());t.setGravity(Gravity.CENTER_VERTICAL);return t;}
 LinearLayout settingRow(String title,int height){LinearLayout r=row(this);r.addView(settingLabel(title),new LinearLayout.LayoutParams(d(40),d(height)));panel.addView(r,new LinearLayout.LayoutParams(-1,d(height)));return r;}
 TextView settingPill(String title,int size,Runnable action){TextView t=text(this,title,size,ink());t.setGravity(Gravity.CENTER);t.setPadding(d(5),0,d(5),0);t.setBackground(bg(this,settingTrack(),24));t.setOnClickListener(v->action.run());return t;}
 void showSettings(){showMenu();LinearLayout settingsTop=topMenu;beginPanel("settings","阅读设置");overlay.getChildAt(0).setBackgroundColor(Color.TRANSPARENT);settingsTop.setBackgroundColor(settings.paper());overlay.addView(settingsTop,new FrameLayout.LayoutParams(-1,-2,Gravity.TOP));panel.removeAllViews();panel.setPadding(d(16),d(14),d(16),d(16));panel.setBackgroundColor(settings.paper());
 LinearLayout bright=settingRow("亮度",54);SeekBar brightness=new SeekBar(this);brightness.setMax(95);brightness.setProgress(settings.brightness<0?45:Math.round(settings.brightness*100)-5);brightness.setContentDescription("应用内亮度");android.graphics.drawable.GradientDrawable track=bg(this,settingTrack(),20);android.graphics.drawable.ClipDrawable fill=new android.graphics.drawable.ClipDrawable(bg(this,settings.night?0xff616b60:0xffc5c1ac,20),Gravity.LEFT,android.graphics.drawable.ClipDrawable.HORIZONTAL);android.graphics.drawable.LayerDrawable layers=new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{track,fill});layers.setId(0,android.R.id.background);layers.setId(1,android.R.id.progress);brightness.setProgressDrawable(layers);android.graphics.drawable.GradientDrawable thumb=bg(this,settingSelected(),20);thumb.setSize(d(30),d(30));brightness.setThumb(thumb);brightness.setThumbOffset(d(15));brightness.setPadding(d(15),d(8),d(15),d(8));brightness.setSplitTrack(false);brightness.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){public void onStartTrackingTouch(SeekBar b){}public void onStopTrackingTouch(SeekBar b){}public void onProgressChanged(SeekBar b,int v,boolean user){if(user){settings.brightness=(v+5)/100f;settings.save();applyBrightness();}}});bright.addView(brightness,new LinearLayout.LayoutParams(0,d(44),1));TextView automatic=settingLabel("自动");automatic.setGravity(Gravity.CENTER);automatic.setOnClickListener(v->{settings.brightness=-1;settings.save();applyBrightness();});bright.addView(automatic,new LinearLayout.LayoutParams(d(48),d(44)));
 LinearLayout fonts=settingRow("字号",60);TextView smaller=settingPill("A−",23,()->{if(settings.font>ReaderSettings.FONT_MIN){settings.font--;settingChanged();showSettings();}});smaller.setEnabled(settings.font>ReaderSettings.FONT_MIN);smaller.setAlpha(smaller.isEnabled()?1f:.4f);fonts.addView(smaller,new LinearLayout.LayoutParams(0,d(34),1));TextView size=text(this,Integer.toString(settings.font),13,ink());size.setGravity(Gravity.CENTER);fonts.addView(size,new LinearLayout.LayoutParams(d(36),d(34)));TextView larger=settingPill("A＋",23,()->{if(settings.font<ReaderSettings.FONT_MAX){settings.font++;settingChanged();showSettings();}});larger.setEnabled(settings.font<ReaderSettings.FONT_MAX);larger.setAlpha(larger.isEnabled()?1f:.4f);fonts.addView(larger,new LinearLayout.LayoutParams(0,d(34),1));LinearLayout.LayoutParams face=new LinearLayout.LayoutParams(d(92),d(34));face.leftMargin=d(12);fonts.addView(settingPill(settings.fontLabel()+" ›",14,this::showFontPicker),face);
 fontWeightControl();
 LinearLayout colors=settingRow("颜色",58);String[] names={"纸白","米黄","护眼","夜间"};for(int i=0;i<4;i++){final int choice=i;FrameLayout holder=new FrameLayout(this);View swatch=new View(this);android.graphics.drawable.GradientDrawable circle=bg(this,ReaderSettings.PAPERS[i],24);boolean selected=(settings.night?3:settings.theme)==i;circle.setStroke(d(selected?1.5f:.8f),selected?ink():(settings.night?0xff6c756b:0xffbcbcad));swatch.setBackground(circle);swatch.setContentDescription("阅读背景："+names[i]+(selected?"，已选择":""));swatch.setSelected(selected);swatch.setOnClickListener(v->{if(choice==3)settings.night=true;else{settings.theme=choice;settings.night=false;}settings.save();surface.invalidatePageImages();surface.invalidate();showSettings();});holder.addView(swatch,new FrameLayout.LayoutParams(d(34),d(34),Gravity.CENTER));colors.addView(holder,new LinearLayout.LayoutParams(0,d(48),1));}
 lineSpacingControl();pageTurnOptions();
 Switch volume=new Switch(this);volume.setText("音量键翻页");volume.setTextColor(ink());volume.setTextSize(14);volume.setChecked(settings.volumeKeys);volume.setContentDescription("音量键翻页：减号下一页，加号上一页");volume.setOnCheckedChangeListener((button,checked)->{settings.volumeKeys=checked;settings.save();});panel.addView(volume,new LinearLayout.LayoutParams(-1,d(42)));
 Switch commentAhead=new Switch(this);commentAhead.setText("提前缓存段评内容");commentAhead.setTextColor(ink());commentAhead.setTextSize(14);commentAhead.setChecked(settings.commentPrefetch);commentAhead.setContentDescription("提前缓存段评内容，默认开启");commentAhead.setOnCheckedChangeListener((button,checked)->{settings.commentPrefetch=checked;settings.save();if(comments!=null)comments.contentPrefetchChanged();});panel.addView(commentAhead,new LinearLayout.LayoutParams(-1,d(48)));

 View line=new View(this);line.setBackgroundColor(settings.night?0xff3a4139:0xffd5d1bc);LinearLayout.LayoutParams border=new LinearLayout.LayoutParams(-1,d(.5f));border.topMargin=d(12);panel.addView(line,border);panel.addView(readerTools(true));overlay.addView(panel,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));}
 void applyLineSpacing(int value){value=Math.max(0,Math.min(100,value));if(settings.legacyLineSpacing||settings.spacingPercent!=value){settings.legacyLineSpacing=false;settings.spacingPercent=value;settingChanged();}}
 void lineSpacingControl(){
  LinearLayout row=settingRow("间距",56);SeekBar slider=new SeekBar(this);slider.setMax(100);slider.setProgress(settings.spacingPercent);
  slider.setProgressTintList(android.content.res.ColorStateList.valueOf(accent()));slider.setThumbTintList(android.content.res.ColorStateList.valueOf(accent()));
  TextView value=settingLabel(Integer.toString(settings.spacingPercent));value.setGravity(Gravity.CENTER);
  TextView minus=settingPill("−",23,()->{slider.setProgress(Math.max(0,slider.getProgress()-1));applyLineSpacing(slider.getProgress());});minus.setContentDescription("文字行间距减一档");
  TextView plus=settingPill("＋",23,()->{slider.setProgress(Math.min(slider.getMax(),slider.getProgress()+1));applyLineSpacing(slider.getProgress());});plus.setContentDescription("文字行间距加一档");
  slider.setContentDescription("文字行间距："+value.getText());minus.setEnabled(slider.getProgress()>0);plus.setEnabled(slider.getProgress()<slider.getMax());
  slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){boolean tracking;
   public void onStartTrackingTouch(SeekBar bar){tracking=true;}
   public void onProgressChanged(SeekBar bar,int progress,boolean user){String label=Integer.toString(progress);value.setText(label);bar.setContentDescription("文字行间距："+label);minus.setEnabled(progress>0);plus.setEnabled(progress<bar.getMax());if(user&&!tracking)applyLineSpacing(progress);}
   public void onStopTrackingTouch(SeekBar bar){tracking=false;applyLineSpacing(bar.getProgress());}
  });
  row.addView(minus,new LinearLayout.LayoutParams(d(40),d(40)));row.addView(slider,new LinearLayout.LayoutParams(0,d(48),1));row.addView(plus,new LinearLayout.LayoutParams(d(40),d(40)));row.addView(value,new LinearLayout.LayoutParams(d(42),d(40)));
 }
 final Set<Integer> readingKeys=new HashSet<>();
 boolean volumeReading(){return settings!=null&&settings.volumeKeys&&foreground&&hasWindowFocus()&&!menuVisible&&panelKind.isEmpty()&&(comments==null||comments.layer==null);}
 @Override public boolean dispatchKeyEvent(KeyEvent event){
  int code=event.getKeyCode();if(code!=KeyEvent.KEYCODE_VOLUME_UP&&code!=KeyEvent.KEYCODE_VOLUME_DOWN)return super.dispatchKeyEvent(event);
  if(event.getAction()==KeyEvent.ACTION_UP&&readingKeys.remove(code))return true;
  if(event.getAction()==KeyEvent.ACTION_DOWN){if(readingKeys.contains(code))return true;if(event.getRepeatCount()==0&&volumeReading()){readingKeys.add(code);surface.turn(code==KeyEvent.KEYCODE_VOLUME_DOWN?1:-1);return true;}}
  return super.dispatchKeyEvent(event);
 }
 void applyFontWeight(int value){value=ReaderSettings.normalizeFontWeight(value);if(settings.fontWeight!=value){settings.fontWeight=value;settingChanged();}}
 void fontWeightControl(){
  LinearLayout row=settingRow("粗细",56);
  SeekBar slider=new SeekBar(this);slider.setMax(ReaderSettings.FONT_WEIGHT_MAX/ReaderSettings.FONT_WEIGHT_STEP);slider.setProgress(settings.fontWeight/ReaderSettings.FONT_WEIGHT_STEP);
  slider.setProgressTintList(android.content.res.ColorStateList.valueOf(accent()));slider.setThumbTintList(android.content.res.ColorStateList.valueOf(accent()));
  slider.setContentDescription("文字粗细："+settings.fontWeight);
  TextView minus=settingPill("−",23,()->{slider.setProgress(Math.max(0,slider.getProgress()-1));applyFontWeight(slider.getProgress()*ReaderSettings.FONT_WEIGHT_STEP);});minus.setContentDescription("文字粗细减一档");
  TextView plus=settingPill("＋",23,()->{slider.setProgress(Math.min(slider.getMax(),slider.getProgress()+1));applyFontWeight(slider.getProgress()*ReaderSettings.FONT_WEIGHT_STEP);});plus.setContentDescription("文字粗细加一档");
  TextView value=settingLabel(Integer.toString(settings.fontWeight));value.setGravity(Gravity.CENTER);
  minus.setEnabled(settings.fontWeight>0);plus.setEnabled(settings.fontWeight<ReaderSettings.FONT_WEIGHT_MAX);
  slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
   boolean tracking;
   public void onStartTrackingTouch(SeekBar bar){tracking=true;}
   public void onProgressChanged(SeekBar bar,int progress,boolean user){int amount=progress*ReaderSettings.FONT_WEIGHT_STEP;value.setText(Integer.toString(amount));bar.setContentDescription("文字粗细："+amount);minus.setEnabled(progress>0);plus.setEnabled(progress<bar.getMax());if(user&&!tracking)applyFontWeight(amount);}
   public void onStopTrackingTouch(SeekBar bar){tracking=false;applyFontWeight(bar.getProgress()*ReaderSettings.FONT_WEIGHT_STEP);}
  });
  row.addView(minus,new LinearLayout.LayoutParams(d(40),d(40)));row.addView(slider,new LinearLayout.LayoutParams(0,d(48),1));row.addView(plus,new LinearLayout.LayoutParams(d(40),d(40)));row.addView(value,new LinearLayout.LayoutParams(d(34),d(40)));
 }
 // Keep the three Tomato reader actions in the same columns in both panels.
 LinearLayout readerTools(boolean inSettings){
  LinearLayout tools=row(this);
  for(String label:new String[]{"目录",settings.night?"日间":"夜间","设置","书签"}){
   TextView tool=text(this,label,10,ink());tool.setGravity(Gravity.CENTER);
   tool.setIncludeFontPadding(false);tool.setCompoundDrawablePadding(d(5));
   tool.setContentDescription(label);tool.setPadding(0,d(13),0,0);
   tool.setCompoundDrawablesWithIntrinsicBounds(null,new SettingsToolIcon(label,ink(),d(20),inSettings&&label.equals("设置")),null,null);
   tool.setOnClickListener(v->{if(label.equals("目录"))catalog(false);else if(label.equals("书签"))catalog(true);else if(label.equals("设置")){if(inSettings)closePanel();else showSettings();}else{settings.night=!settings.night;settings.save();surface.invalidatePageImages();surface.invalidate();if(inSettings)showSettings();else showMenu();}});
   tools.addView(tool,new LinearLayout.LayoutParams(0,d(56),1));
  }
  return tools;
 }
 void segmented(LinearLayout parent,String[] labels,int selected,java.util.function.IntConsumer change){LinearLayout segment=row(this);segment.setPadding(d(2),d(2),d(2),d(2));segment.setBackground(bg(this,settingTrack(),24));for(int i=0;i<labels.length;i++){final int at=i;TextView option=text(this,labels[i],14,ink());option.setGravity(Gravity.CENTER);option.setPadding(0,0,0,0);option.setSelected(i==selected);if(i==selected){option.setTypeface(android.graphics.Typeface.DEFAULT,android.graphics.Typeface.BOLD);option.setBackground(bg(this,settingSelected(),23));}option.setOnClickListener(v->change.accept(at));segment.addView(option,new LinearLayout.LayoutParams(0,d(32),1));}parent.addView(segment,new LinearLayout.LayoutParams(0,d(36),1));}
 void changePageTurn(PageTurnMode mode){settings.pageTurnMode=mode;settings.save();surface.modeChanged();showSettings();}
 void pageTurnOptions(){LinearLayout r=settingRow("翻页",56);PageTurnMode[] modes=PageTurnMode.values();String[] labels=new String[modes.length];for(int i=0;i<modes.length;i++)labels[i]=modes[i].label;segmented(r,labels,settings.pageTurnMode.ordinal(),n->changePageTurn(modes[n]));}
 int catalogIndex(int position){return settings.catalogDescending?directory.length()-1-position:position;}
 void catalog(boolean bookmarks){catalog(bookmarks,false);}
 void catalog(boolean bookmarks,boolean fromStart){if(directory==null){loadDirectory();return;}beginPanel("catalog",name);if(!bookmarks){LinearLayout head=(LinearLayout)panel.getChildAt(0);TextView sort=item(settings.catalogDescending?"正序":"倒序",()->{settings.catalogDescending=!settings.catalogDescending;settings.save();catalog(false,true);});sort.setContentDescription(settings.catalogDescending?"切换为正序排列章节":"切换为倒序排列章节");head.addView(sort,1);}LinearLayout tabs=row(this);tabs.addView(item("目录 · "+directory.length(),()->catalog(false)),new LinearLayout.LayoutParams(0,d(44),1));tabs.addView(item("书签",()->catalog(true)),new LinearLayout.LayoutParams(0,d(44),1));tabs.addView(item("刷新",()->{message("正在刷新目录…",null);NovelApi.async(()->directorySource.fetch(bookId,true),(data,error)->{if(destroyed)return;if(error!=null)message(error,()->catalog(bookmarks));else{try{applyDirectory(data);clearMessage();catalog(bookmarks);}catch(Exception e){message(e.getMessage(),()->catalog(bookmarks));}}});}));panel.addView(tabs);List<JSONObject> marks=library.bookmarks(bookId);ListView list=new ListView(this);list.setDividerHeight(d(1));list.setAdapter(new BaseAdapter(){public int getCount(){return bookmarks?marks.size():directory.length();}public Object getItem(int p){return bookmarks?marks.get(p):directory.optJSONObject(catalogIndex(p));}public long getItemId(int p){return p;}public View getView(int p,View convert,ViewGroup parent){JSONObject entry=(JSONObject)getItem(p);TextView t=text(ReaderActivity.this,entry.optString("title"),14,settings.night&&!bookmarks&&catalogIndex(p)==index?accent():ink());t.setPadding(d(6),d(17),d(6),d(17));if(!bookmarks&&catalogIndex(p)==index)t.setBackground(bg(ReaderActivity.this,settings.night?0xff354033:SOFT,8));return t;}});list.setOnItemClickListener((p,v,n,id)->{if(bookmarks){JSONObject mark=marks.get(n);for(int i=0;i<directory.length();i++)if(chapterId(i).equals(mark.optString("chapter"))){open(i,mark.optInt("offset"));break;}}else open(catalogIndex(n),0);});list.setOnItemLongClickListener((parent,v,n,id)->{if(!bookmarks)return false;JSONObject mark=marks.get(n);new AlertDialog.Builder(this).setMessage("移除此书签？").setPositiveButton("移除",(dialog,which)->{library.toggleBookmark(bookId,mark.optString("chapter"),mark.optInt("offset"),mark.optString("title"));catalog(true);}).setNegativeButton("取消",null).show();return true;});panel.addView(list,new LinearLayout.LayoutParams(-1,0,1));if(bookmarks&&marks.isEmpty())panel.addView(text(this,"还没有书签，可从顶部“更多”添加。",13,muted()));FrameLayout.LayoutParams size=new FrameLayout.LayoutParams(-1,(int)(height*.74),Gravity.BOTTOM);overlay.addView(panel,size);if(!bookmarks)list.setSelection(fromStart?0:catalogIndex(index));}
 public void onBackPressed(){if(comments!=null&&comments.back())return;if(!panelKind.isEmpty())closePanel();else if(menuVisible)hideOverlays();else super.onBackPressed();}
 protected void onPause(){rememberTail();if(revisions!=null)revisions.pause();neighborGeneration++;cancelLoadingNotice();if(bodyPreview!=null){bodyPreview.dismiss();bodyPreview=null;}closeFontPicker();readingKeys.clear();foreground=false;stopEntryDirectoryRefresh();if(comments!=null)comments.pause();if(prefetcher!=null)prefetcher.cancel();surface.suspendRendering();save();SyncEngine.listeners.remove(remoteChanged);SyncEngine.activeBook="";LibrarySync.acceptDeferred(library.getWritableDatabase(),bookId);SyncEngine.schedule(this,0);super.onPause();}protected void onSaveInstanceState(Bundle state){if(chapter!=null){state.putString("chapter",chapter.optString("id"));state.putInt("index",index);state.putInt("offset",revisions.savedOffset(chapter,anchor));}super.onSaveInstanceState(state);}protected void onDestroy(){destroyed=true;if(revisions!=null)revisions.close();if(missingDialog!=null)missingDialog.dismiss();if(surface!=null)surface.images.close();stopEntryDirectoryRefresh();directoryWorker.shutdownNow();loadToken++;if(comments!=null)comments.close();if(prefetcher!=null)prefetcher.close();entryWorker.shutdownNow();neighborGeneration++;neighborTypesetter.shutdownNow();typesetter.shutdownNow();handler.removeCallbacksAndMessages(null);super.onDestroy();}
}
