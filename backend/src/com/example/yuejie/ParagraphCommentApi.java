package com.example.yuejie;
import org.json.*;import java.io.*;import java.util.*;import java.util.concurrent.*;
/** Read-only paragraph comments. Endpoints, body digest and sort=0 verified independently. */
final class ParagraphCommentApi {
 final ParagraphReferences references;
 final NovelApi api;final LocalLibrary library;final CommentStore cache;
 ParagraphCommentApi(BackendContext c,LocalLibrary l){this(c,l,NovelApi::http);}
 ParagraphCommentApi(BackendContext c,LocalLibrary l,NovelApi.Transport transport){api=new NovelApi(c,l,transport);library=l;cache=new CommentStore(c);references=new ParagraphReferences(this);}
 static String key(String kind,String book,String chapter,String version,String para,String cursor){return (kind.equals("page")?"page-v2":kind)+":"+book+":"+chapter+":"+version+":"+para+":"+cursor;}
 JSONObject request(String path,JSONObject body)throws Exception{
  JSONObject p=api.profile("content");
  try{return request(path,body,p);}
  catch(NovelApi.EmptyResponse failure){
   // A single transient empty reply should not invalidate the shared reading profile.
   Thread.sleep(750);
   try{return request(path,body,api.profile("content"));}
   catch(NovelApi.EmptyResponse repeated){
    if(!api.refreshContentProfile(p))throw repeated;
    return request(path,body,api.profile("content"));
   }
  }
 }
 JSONObject request(String path,JSONObject body,JSONObject p)throws Exception{
  Map<String,String> defaults=new HashMap<>();JSONArray a=p.getJSONArray("query_defaults");for(int i=0;i<a.length();i++){JSONArray v=a.getJSONArray(i);defaults.put(v.getString(0),v.getString(1));}
  String query="aid=1967&iid="+defaults.get("iid")+"&device_platform=android&compliance_status=0&device_id="+defaults.get("device_id");long ms=System.currentTimeMillis(),ts=ms/1000;Map<String,String> h=new HashMap<>();h.put("User-Agent","Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36");h.put("Accept-Encoding","gzip");h.put("X-Argus",ProtocolCrypto.argus(query,ts,ProtocolCrypto.RANDOM.nextInt(0x7fffffff),ProtocolCrypto.utf(body.toString())));h.put("X-Ladon",ProtocolCrypto.ladon(ts,ProtocolCrypto.random(4)));h.put("X-Helios",ProtocolCrypto.ladon(ts,ProtocolCrypto.random(4)));h.put("X-Khronos",Long.toString(ts));h.put("x-ss-req-ticket",Long.toString(ms));String raw=api.transport.request(NovelApi.BASE+path+"?"+query,h,body);if(raw==null||raw.trim().isEmpty())throw new NovelApi.EmptyResponse();JSONObject r=new JSONObject(raw);if(r.optInt("code",-1)!=0)throw new IOException("段评请求失败（"+r.optString("code")+"）");return r.getJSONObject("data");
 }
 synchronized JSONObject versions(String book,boolean force)throws Exception{String key=key("versions",book,"","","","");CommentStore.Entry old=cache.get(key,TimeUnit.MINUTES.toMillis(2));if(!force&&old!=null&&!old.stale)return old.value;JSONObject p=api.profile("content");List<String[]> pairs=api.contentPairs(p);pairs.add(new String[]{"book_id",book});pairs.add(new String[]{"book_type","0"});pairs.add(new String[]{"need_version","true"});JSONObject data=api.signed("/reading/bookapi/directory/all_items/v",pairs,p,null).getJSONObject("data"),out=new JSONObject();JSONArray items=data.getJSONArray("item_data_list");for(int i=0;i<items.length();i++){JSONObject x=items.getJSONObject(i);String v=x.optString("version");if(!v.isEmpty())out.put(x.getString("item_id"),v);}cache.put(key,out);return out;}
 // Only explicit chapter entry may start statistics. Neighbour, download and revision reads stay body-only.
 private static final ExecutorService entryWork=new ThreadPoolExecutor(0,6,30,TimeUnit.SECONDS,new SynchronousQueue<>(),r->{
  Thread t=new Thread(r,"chapter-entry");t.setDaemon(true);return t;
 });
 private String entryVersion(String book,String chapter,boolean force)throws InterruptedException{
  Future<String> task;
  try{task=entryWork.submit(()->versions(book,force).optString(chapter));}
  catch(RejectedExecutionException busy){return "";}
  try{return task.get(500,TimeUnit.MILLISECONDS);}
  catch(TimeoutException|ExecutionException unavailable){task.cancel(true);return "";}
 }
 private CompletableFuture<Stats> startStats(String book,String chapter,String version){
  CompletableFuture<Stats> sample=new CompletableFuture<>();
  try{
   entryWork.execute(()->{
    try{sample.complete(stats(book,chapter,version));}
    catch(Exception unavailable){sample.completeExceptionally(unavailable);}
   });
  }catch(RejectedExecutionException busy){sample.cancel(false);}
  return sample;
 }
 JSONObject entry(NovelApi reader,String book,String chapter)throws Exception{
  NovelApi.id(book);NovelApi.id(chapter);
  String version=entryVersion(book,chapter,false);
  if(version.isEmpty())return reader.chapter(book,chapter);
  CompletableFuture<Stats> sample=startStats(book,chapter,version);
  String k=key("mapping",book,chapter,"","","");
  CommentStore.Entry old=cache.get(k);
  JSONObject prior=library.chapter(book,chapter);
  if(old!=null&&!old.stale&&version.equals(old.value.optString("item_version"))
     &&(prior==null||prior.optString("text").equals(old.value.optString("text"))))return old.value;
  JSONObject body;
  try{body=reader.chapter(book,chapter,true);}
  catch(Exception failure){
   if(ChapterContent.current(prior))return prior;
   throw failure;
  }
  if(!body.optBoolean("paragraph_mapping")||!version.equals(entryVersion(book,chapter,true)))return body;
  JSONObject latest=library.chapter(book,chapter);
  if(latest!=null&&!latest.optString("text").equals(body.optString("text")))return body;
  body.put("item_version",version);
  cache.put(k,body);
  sample.thenAccept(initial->references.prime(book,chapter,version,body,initial));
  return body;
 }
 // A download may have no comment mapping. Revision checks still work for it.
 synchronized JSONObject revision(String book,String chapter,boolean manual)throws Exception{
  NovelApi.id(book);NovelApi.id(chapter);
  String k=key("mapping",book,chapter,"","","");
  String before=versions(book,manual).optString(chapter);
  if(before.isEmpty())throw new IOException("无法确认章节版本");
  CommentStore.Entry prior=cache.get(k);
  if(!manual&&prior!=null&&!prior.stale&&before.equals(prior.value.optString("item_version")))return prior.value;
  JSONObject fresh=api.chapterRequest(book,chapter,api.profile("content"));
  if(!before.equals(versions(book,true).optString(chapter)))
   throw new IOException("正文版本已更新，请稍后重试");
  fresh.put("item_version",before);
  if(fresh.optBoolean("paragraph_mapping"))cache.put(k,fresh);
  return fresh;
 }
 JSONObject metadata(String book,String chapter)throws Exception{return metadata(book,chapter,()->true);}
 // v0.55 may have the text locally, then ask for its mapping before requesting counts.
 // Only this HTTP entry path overlaps statistics with a fresh mapping.
 JSONObject entryMetadata(String book,String chapter)throws Exception{
  long start=System.nanoTime();
  JSONObject result=metadata(book,chapter,()->true,true);
  cache.put(key("entry-start",book,chapter,result.getString("item_version"),"",""),
      new JSONObject().put("start",start));
  return result;
 }
 JSONObject metadata(String book,String chapter,java.util.function.BooleanSupplier active)throws Exception{
  return metadata(book,chapter,active,false);
 }
 private synchronized JSONObject metadata(String book,String chapter,java.util.function.BooleanSupplier active,boolean opening)throws Exception{
  NovelApi.id(book);NovelApi.id(chapter);
  if(!active.getAsBoolean())throw new IOException("Cancelled");
  // Offline readers do not GET the chapter first. The versioned mapping contains
  // its own body; eviction from the independent chapter cache is not a revision.
  String mappingKey=key("mapping",book,chapter,"","","");
  CommentStore.Entry cached=cache.get(mappingKey);
  JSONObject existing=library.chapter(book,chapter);
  CommentStore.Entry known=cache.get(key("versions",book,"","","",""));
  if(cached!=null&&!cached.stale&&(known==null||known.value.optString(chapter).equals(cached.value.optString("item_version")))&&(existing==null||
      cached.value.optString("text").equals(existing.optString("text"))))return cached.value;

  api.context.checkChapter(chapter);
  // Offline readers may never issue the chapter GET that normally repairs an expired profile.
  JSONObject prior=api.profile("content");
  try{return refreshMapping(book,chapter,active,mappingKey,opening);}
  catch(NovelApi.EmptyResponse failure){
   if(!active.getAsBoolean())throw failure;
   Thread.sleep(750);
   if(!active.getAsBoolean())throw failure;
   try{return refreshMapping(book,chapter,active,mappingKey,opening);}
   catch(NovelApi.EmptyResponse repeated){
    // Reuse any concurrent recovery and the same cooldown as ordinary reading.
    if(!active.getAsBoolean()||!api.refreshContentProfile(prior))throw repeated;
    if(!active.getAsBoolean())throw new IOException("Cancelled");
    return refreshMapping(book,chapter,active,mappingKey,opening);
   }
  }
 }
 private JSONObject refreshMapping(String book,String chapter,java.util.function.BooleanSupplier active,String mappingKey,boolean opening)throws Exception{
  String version=versions(book,true).optString(chapter);
  if(version.isEmpty())throw new IOException("无法确认正文版本，暂不显示段评");
  if(!active.getAsBoolean())throw new IOException("Cancelled");
  CompletableFuture<Stats> sample=opening?startStats(book,chapter,version):null;
  JSONObject fresh=api.chapterRequest(book,chapter,api.profile("content"));
  if(!active.getAsBoolean())throw new IOException("Cancelled");
  if(!version.equals(versions(book,true).optString(chapter)))
   throw new IOException("正文版本已更新，请重试段评");
  if(!fresh.optBoolean("paragraph_mapping"))throw new IOException("无法确认段落位置，暂不显示段评");
  if(!active.getAsBoolean())throw new IOException("Cancelled");
  JSONObject latest=library.chapter(book,chapter);
  if(latest!=null&&!fresh.optString("text").equals(latest.optString("text")))
   throw new IOException("正文已更新，请重试段评");
  // The Android client compares the returned text with its actual local copy.
  fresh.put("item_version",version);
  cache.put(mappingKey,fresh);
  if(sample!=null)sample.thenAccept(initial->references.prime(book,chapter,version,fresh,initial));
  return fresh;
 }
 static final long STATS_TTL=TimeUnit.MINUTES.toMillis(10);
 record Stats(JSONObject counts,String status,boolean verifying){
  Stats(JSONObject counts,String status){this(counts,status,false);}
  JSONObject response(boolean includeVerification){
   if(!includeVerification)return counts;
   JSONObject result=new JSONObject().put("counts",counts).put("verifying",verifying);
   if("PARTIAL".equals(status))result.put("partial",true);
   return result;
  }
 }
 private final ConcurrentMap<String,FutureTask<Stats>> pendingStats=new ConcurrentHashMap<>();

 private final Object changes=new Object();
 private long sequence;
 void signalStats(){synchronized(changes){sequence++;changes.notifyAll();}}
 interface Output {void send(Stats result)throws IOException;}
 // Stream only native, independently verified routes until the whole resolution is stable.
 // The UI never needs to retract a moved route when a native thread wins.
 void stream(String book,String chapter,String version,int offset,int budget,Output output)throws Exception{
  stream(book,chapter,version,offset,budget,false,output);
 }
 // v0.56 sends an absolute budget. A new client instead limits silence between verified batches.
 void stream(String book,String chapter,String version,int offset,int millis,boolean sliding,Output output)throws Exception{
  long interval=TimeUnit.MILLISECONDS.toNanos(Math.max(0,Math.min(sliding?15000:4750,millis)));
  long deadline=System.nanoTime()+interval;
  JSONObject mapping=metadata(book,chapter);
  if(!version.equals(mapping.optString("item_version")))throw new IOException("正文版本已更新");
  int sent=0;
  while(System.nanoTime()<deadline){
   long observed;
   synchronized(changes){observed=sequence;}
   Stats input=stats(book,chapter,version);
   references.prioritize(book,chapter,version,mapping,input,offset);
   if(!input.verifying()){
    Stats result=references.resolve(book,chapter,version,mapping,input,true);
    if(!result.verifying()){
     CommentStore.Entry versions=cache.get(key("versions",book,"","","",""));
     if(versions!=null&&!version.equals(versions.value.optString(chapter)))throw new IOException("正文版本已更新");
     boolean partial="PARTIAL".equals(result.status());
     if(!partial||result.counts().length()>sent){
      output.send(result);
      if(!partial)return;
      sent=result.counts().length();
      if(sliding)deadline=System.nanoTime()+interval;
     }
    }
   }
   // Batch worker notifications to keep rendering and thread resolution bounded.
   int delay=input.verifying()?350:references.checking(book,chapter,version)?160:1000;
   long next=Math.min(deadline,System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(delay));
   synchronized(changes){
    long left;
    while((left=next-System.nanoTime())>0){
     if(sequence!=observed&&(input.verifying()?!verifying.containsKey(key("stats",book,chapter,version,"","")):
         !references.checking(book,chapter,version)))break;
     observed=sequence;
     TimeUnit.NANOSECONDS.timedWait(changes,left);
    }
   }
  }
 }
 Stats confirmed(String book,String chapter,String version)throws Exception{
  // The phone's five seconds also cover metadata and transport. Leave room for both.
  long start=System.nanoTime();
  // A recent mapping for this edition is a timing hint only, never an identity or verification shortcut.
  CommentStore.Entry hint=cache.take(key("entry-start",book,chapter,version,"",""),1500);
  long since=hint!=null&&!hint.stale?Math.min(start,hint.value.getLong("start")):start;
  long partialAt=since+TimeUnit.MILLISECONDS.toNanos(4050);
  long deadline=Math.max(start+TimeUnit.MILLISECONDS.toNanos(500),since+TimeUnit.MILLISECONDS.toNanos(4550));
  JSONObject mapping=metadata(book,chapter);
  if(!version.equals(mapping.optString("item_version")))throw new IOException("正文版本已更新，请重试段评");
  while(true){
   long observed;
   synchronized(changes){observed=sequence;}
   Stats sample=stats(book,chapter,version);
   boolean partialWindow=System.nanoTime()>=partialAt;
   Stats resolved=references.resolve(book,chapter,version,mapping,sample,partialWindow);
   long now=System.nanoTime();
   if(!resolved.verifying()){
    CommentStore.Entry versions=cache.get(key("versions",book,"","","",""));
    if(versions!=null&&!version.equals(versions.value.optString(chapter)))throw new IOException("正文版本已更新");
    if("PARTIAL".equals(resolved.status()))anomaly(key("stats",book,chapter,version,"",""),
       "event=reference_partial shown="+resolved.counts().length()+" ms="+TimeUnit.NANOSECONDS.toMillis(now-since));
    return resolved;
   }
   long left=deadline-now;
   if(left<=0){
    anomaly(key("stats",book,chapter,version,"",""),"event=reference_timeout sampling="+sample.verifying());
    throw new IOException("段评尚未确认");
   }
   synchronized(changes){
    // Coalesce completions: avoid rebuilding the cross-chapter index for each single quote.
    // Retryable empty pages can expire without signalling.
    long until=Math.min(partialWindow?deadline:partialAt,System.nanoTime()+TimeUnit.SECONDS.toNanos(1));
    String k=key("stats",book,chapter,version,"","");
    while((left=until-System.nanoTime())>0){
     if(sequence!=observed){
      if(sample.verifying()&&!verifying.containsKey(k))break;
      if(!sample.verifying()&&!references.checking(book,chapter,version))break;
      observed=sequence;
     }
     TimeUnit.NANOSECONDS.timedWait(changes,left);
    }
   }
  }
 }
 Stats verifiedStats(String book,String chapter,String version)throws Exception{
  JSONObject mapping=metadata(book,chapter);
  if(!version.equals(mapping.optString("item_version")))throw new IOException("正文版本已更新，请重试段评");
  return references.resolve(book,chapter,version,mapping,stats(book,chapter,version));
 }
 Stats stats(String book,String chapter,String version)throws Exception{
  String k=key("stats",book,chapter,version,"","");
  // Share both success and failure for overlapping requests, without locking other chapters.
  FutureTask<Stats> work=new FutureTask<>(()->refreshStats(k,chapter,version));
  FutureTask<Stats> active=pendingStats.putIfAbsent(k,work);
  try{
   if(active==null){work.run();return work.get();}
   Stats result=active.get();
   return new Stats(result.counts(),"SHARED",result.verifying());
  }catch(ExecutionException e){
   if(e.getCause() instanceof Exception failure)throw failure;
   throw e;
  }finally{
   if(active==null)pendingStats.remove(k,work);
  }
 }
 private static boolean positive(JSONObject counts){
  for(String id:counts.keySet())if(counts.optLong(id)>0)return true;
  return false;
 }
 // Bound outstanding work, including delayed retries, without sleeping on the network worker.
 private static final Semaphore confirmationSlots=new Semaphore(17);
 private static final ScheduledExecutorService confirmations=Executors.newSingleThreadScheduledExecutor(task->{
  Thread t=new Thread(task,"paragraph-confirmation");t.setDaemon(true);return t;
 });
 private final ConcurrentMap<String,Stats> verifying=new ConcurrentHashMap<>();

 private JSONObject fetchStats(String chapter,String version)throws Exception{
  JSONObject out=new JSONObject();
  JSONObject result=request("/novel/commentapi/idea/list/"+chapter+"/v1",
      new JSONObject().put("chapter_id",chapter).put("item_version",version));
  if(!version.equals(result.optString("item_version",version)))throw new IOException("段评版本不一致");
  JSONObject raw=result.getJSONObject("data");
  for(String id:raw.keySet()){
   if(!id.matches("[0-9]+"))continue;
   long count=raw.getJSONObject(id).getLong("count");
   if(count<0)throw new IOException("段评数量无效");
   out.put(id,count);
  }
  if(raw.length()>0&&out.length()==0)throw new IOException("段评数量格式异常");
  return out;
 }
 private static void anomaly(String key,String event){
  // Never log credentials, URLs, upstream messages, content or raw book/chapter identifiers.
  System.err.println("paragraph_stats key="+Integer.toHexString(key.hashCode())+" "+event);
 }
 private Stats refreshStats(String k,String chapter,String version)throws Exception{
  Stats interim=verifying.get(k);
  if(interim!=null)return interim;
  CommentStore.Entry old=cache.get(k,STATS_TTL);
  if(old!=null&&!old.stale)return new Stats(old.value,"HIT");
  JSONObject out;
  try{
   out=fetchStats(chapter,version);
   if(old!=null&&positive(old.value)&&!positive(out)){
    anomaly(k,"event=whole_empty action=keep");
    return new Stats(old.value,"STALE");
   }
  }catch(InterruptedException e){
   Thread.currentThread().interrupt();throw e;
  }catch(Exception e){
   anomaly(k,"event=fetch_failed reason="+e.getClass().getSimpleName()+" cached="+(old!=null));
   if(old==null)throw e;
   return new Stats(old.value,"STALE");
  }
  Set<String> suspect=new TreeSet<>();
  int zeros=0;
  if(old!=null)for(String id:old.value.keySet()){
   if(old.value.optLong(id)<=0||out.optLong(id)>0)continue;
   if(out.has(id))zeros++;
   suspect.add(id);
   out.put(id,old.value.getLong(id));
  }
  if(old!=null&&suspect.isEmpty()){
   cache.put(k,out);
   return new Stats(out,"MISS");
  }
  boolean initial=old==null;
  if(!initial)anomaly(k,"event=partial missing="+(suspect.size()-zeros)+" zero="+zeros+" paragraphs="+suspect.stream().limit(16).toList());
  boolean scheduled=confirmationSlots.tryAcquire();
  Stats guarded=new Stats(out,scheduled?"VERIFYING":"STALE",scheduled);
  if(scheduled){
   verifying.put(k,guarded);
   confirmations.schedule(()->confirmStats(k,chapter,version,suspect,guarded,initial),initial?1000:750,TimeUnit.MILLISECONDS);
  }else deferConfirmation(k,guarded,"queue_full");
  return initial?new Stats(out,"MISS",scheduled):guarded;
 }
 private void deferConfirmation(String k,Stats guarded,String reason){
  anomaly(k,"event=confirmation_failed action=keep reason="+reason);
  cache.put(k,guarded.counts(),STATS_TTL-TimeUnit.SECONDS.toMillis(30));
 }
 private void confirmStats(String k,String chapter,String version,Set<String> suspect,Stats guarded,boolean allowRetry){
  boolean retryScheduled=false;
  try{
   JSONObject next=fetchStats(chapter,version);
   // An empty suspect set means there was no prior cache. Both samples can legitimately be empty.
   if(!suspect.isEmpty()&&!positive(next)){deferConfirmation(k,guarded,"whole_empty");return;}
   // Only two consecutive losses may remove a bubble. Do not mutate an in-flight HTTP response.
   JSONObject merged=new JSONObject(guarded.counts().toString());
   for(String id:next.keySet())if(next.getLong(id)>0)merged.put(id,next.getLong(id));
   if(suspect.isEmpty()){
    cache.put(k,merged);
    int added=0,kept=0;
    for(String id:merged.keySet())if(merged.optLong(id)>0){
     if(guarded.counts().optLong(id)==0)added++;
     if(next.optLong(id)==0)kept++;
    }
    if(added+kept>0)anomaly(k,"event=initial_merge added="+added+" retained="+kept);
    return;
   }
   List<String> removed=new ArrayList<>();
   for(String id:suspect)if(next.optLong(id)==0){merged.remove(id);removed.add(id);}
   cache.put(k,merged);
   anomaly(k,"event=confirmed restored="+(suspect.size()-removed.size())+" removed="+removed.size()+" removed_ids="+removed.stream().limit(16).toList());
  }catch(Exception e){
   if(e instanceof InterruptedException)Thread.currentThread().interrupt();
   if(allowRetry&&!(e instanceof InterruptedException)){
    anomaly(k,"event=initial_retry reason="+e.getClass().getSimpleName());
    confirmations.schedule(()->confirmStats(k,chapter,version,suspect,guarded,false),30,TimeUnit.SECONDS);
    retryScheduled=true;
   }else deferConfirmation(k,guarded,e.getClass().getSimpleName());
  }finally{
   if(!retryScheduled){verifying.remove(k);confirmationSlots.release();signalStats();}
  }
 }
 static String secure(String url){return url.startsWith("http://")?"https://"+url.substring(7):url;}
 // The list summary may include paragraph terminators absent from extracted <p> text.
 // Preserve all other whitespace and characters so a different paragraph is still rejected.
 static boolean sameParagraph(String left,String right){return withoutTerminators(left).equals(withoutTerminators(right));}
 static String withoutTerminators(String text){int end=text.length();while(end>0&&(text.charAt(end-1)=='\n'||text.charAt(end-1)=='\r'))end--;return text.substring(0,end);}
 JSONArray validateParagraph(String book,String chapter,String version,String para,String expected)throws Exception{
  // The phone may still have a valid mapping after the server has restarted.
  JSONObject mapping=metadata(book,chapter);
  if(version.equals(mapping.optString("item_version"))){
   JSONArray paragraphs=mapping.optJSONArray("paragraph_meta");
   for(int i=0;paragraphs!=null&&i<paragraphs.length();i++){
    JSONObject p=paragraphs.getJSONObject(i);
    if(para.equals(p.optString("id"))&&sameParagraph(expected,p.optString("text")))return paragraphs;
   }
  }
  throw new IOException("段落与当前章节映射不一致，请刷新章节");
 }
 // The version in a comment is its creation version, not the requested reading version.
 // The server carries historical comments forward; scope them by book/chapter/paragraph.
 static boolean belongsToParagraph(JSONObject common,JSONObject expand,String book,String chapter,int pid){
  JSONObject pos=expand.optJSONObject("comment_pos");return book.equals(expand.optString("book_id"))&&chapter.equals(common.optString("group_id"))&&pos!=null&&pos.optInt("start_para_index",-1)==pid&&pos.optInt("end_para_index",-1)==pid;
 }
 JSONObject comments(String book,String chapter,String version,String para,String cursor,String expected)throws Exception{
  JSONArray paragraphs=validateParagraph(book,chapter,version,para,expected);
  MovedParagraphs.Link moved=references.route(book,chapter,version,para,paragraphs);
  if(moved!=null)return references.open(book,chapter,version,para,cursor,paragraphs,moved);
  String source=references.source(book,chapter,version,para);
  String pageKey=key("page",book,chapter,version,source,cursor);
  CommentStore.Entry previous=cache.get(pageKey,STATS_TTL);
  JSONObject page=previous!=null&&!previous.stale?previous.value:readPage(book,chapter,version,source,cursor,paragraphs);
  if(page.optBoolean("rejected"))throw new IOException("无法确认段评与正文对应关系");
  if(page.has("quote")&&!sameParagraph(expected,page.getString("quote")))
   throw new IOException("评论引用的文字已变化，暂不显示");
  if(previous==null||previous.stale)cache.put(pageKey,page);
  page.remove("quote");
  return page;
 }
 JSONObject readPage(String book,String chapter,String version,String para,String cursor,JSONArray paragraphs)throws Exception{
  return readPage(book,chapter,version,para,cursor,paragraphs,null);
 }
 JSONObject readPage(String book,String chapter,String version,String para,String cursor,JSONArray paragraphs,MovedParagraphs.Link moved)throws Exception{
  return readPage(book,chapter,version,para,cursor,paragraphs,moved,20);
 }
 JSONObject readPage(String book,String chapter,String version,String para,String cursor,JSONArray paragraphs,MovedParagraphs.Link moved,int limit)throws Exception{
  int pid=Integer.parseInt(para);JSONObject business=new JSONObject().put("book_id",book).put("item_version",version).put("para_index",pid);JSONObject body=new JSONObject().put("business_param",business).put("chapter_id",chapter).put("comment_source",2).put("comment_type",1).put("count",limit).put("group_type",15).put("sort",0);if(!cursor.isEmpty())body.put("cursor",cursor);
  JSONObject raw=request("/novel/commentapi/comment/list/"+chapter+"/v1",body),info=raw.getJSONObject("common_list_info");JSONArray data=raw.optJSONArray("data_list"),items=new JSONArray();
  JSONObject extra=raw.optJSONObject("extra");
  String summary=extra==null?"":withoutTerminators(extra.optString("para_content"));
  String current="",quote="";
  for(int i=0;i<paragraphs.length();i++){
   JSONObject p=paragraphs.getJSONObject(i);
   if(para.equals(p.optString("id"))){current=p.getString("text");break;}
  }
  if(data!=null)for(int i=0;i<data.length();i++){JSONObject comment=data.getJSONObject(i).getJSONObject("comment"),common=comment.getJSONObject("common"),expand=comment.getJSONObject("expand");if(!belongsToParagraph(common,expand,book,chapter,pid))continue;
   String original=withoutTerminators(expand.optString("para_src_content"));
   // The thread summary is only one selection. Other comments can cover
   // different ranges of the same paragraph, including the complete text.
   JSONObject position=expand.optJSONObject("comment_pos");
   if(moved!=null){
    // Never infer an individual comment's selection from the thread summary.
    if(!MovedParagraphs.matches(moved,expand.optString("item_version"),original,position))continue;
    quote=moved.text();
   }else{
    boolean ownQuote=!original.isEmpty();
    if(!ownQuote)original=summary;
    boolean nativeMatch=ParagraphReferences.matches(current,original,position);
    if(nativeMatch){
     if(!quote.isEmpty()&&!sameParagraph(quote,current))items=new JSONArray();
     quote=current;
    }else{
     if(!quote.isEmpty()&&!sameParagraph(quote,original))continue;
     if(ParagraphReferences.target(paragraphs,para,original).isEmpty()){
      if(cursor.isEmpty()&&ownQuote&&MovedParagraphs.whole(original,position))
       references.moves.remember(book,chapter,version,para,expand.optString("item_version"),original);
      continue;
     }
     quote=original;
    }
   }
   JSONObject user=common.getJSONObject("user_info").getJSONObject("base_info"),content=common.getJSONObject("content"),stat=comment.optJSONObject("stat");JSONArray images=new JSONArray();JSONObject container=content.optJSONObject("image_data_list");JSONArray list=container==null?null:container.optJSONArray("image_data");if(list!=null)for(int j=0;j<list.length();j++){JSONObject image=list.getJSONObject(j);String url=secure(image.optString("web_uri"));if(url.startsWith("https://"))images.put(new JSONObject().put("url",url).put("width",image.optInt("width")).put("height",image.optInt("height")));}
   items.put(new JSONObject().put("id",comment.getString("comment_id")).put("name",user.optString("user_name","读者")).put("avatar",secure(user.optString("user_avatar"))).put("text",content.optString("text")).put("images",images).put("likes",stat==null?0:stat.optLong("digg_count")).put("create_timestamp",common.optLong("create_timestamp",0)));
  }
  String next=info.optString("cursor");boolean more=info.optBoolean("has_more")&&!next.isEmpty()&&!next.equals(cursor);JSONObject page=new JSONObject().put("schema",3).put("items",items).put("cursor",next).put("more",more).put("total",info.optLong("total"));if(!quote.isEmpty())page.put("quote",quote);
  if(data!=null&&items.length()!=data.length()){
   page.put("total",items.length());
   if(items.length()==0)page.put("rejected",true);
  }
  return page;
 }
}
