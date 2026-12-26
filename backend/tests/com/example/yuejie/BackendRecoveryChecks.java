package com.example.yuejie;
import java.nio.file.*;import java.util.*;import java.util.concurrent.*;import java.util.concurrent.atomic.AtomicInteger;import org.json.*;
/** Migrated Android protocol recovery checks; runs against the actual backend implementation. */
public final class BackendRecoveryChecks {
 int checks;
 void ok(boolean yes,String label){if(!yes)throw new AssertionError(label);checks++;}
 void record(String label,Object value){}
 public static void main(String[] args)throws Exception{BackendRecoveryChecks c=new BackendRecoveryChecks();c.runChecks();System.out.println("PASS "+c.checks+" backend upstream recovery checks");}
 JSONObject fakeProfile(NovelApi client,String iid)throws Exception{JSONObject p=client.asset("content-defaults.json");JSONArray a=new JSONArray().put(new JSONArray().put("iid").put(iid)).put(new JSONArray().put("device_id").put("987654321001"));JSONArray original=p.getJSONArray("query_defaults");for(int i=0;i<original.length();i++)a.put(original.get(i));p.put("query_defaults",a);return p;}
 ParagraphCommentApi.Stats settled(ParagraphCommentApi api,String book,String chapter,String version)throws Exception{
  long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(6);
  while(System.nanoTime()<end){
   var result=api.stats(book,chapter,version);
   if(result.status().equals("HIT"))return result;
   Thread.sleep(20);
  }
  throw new AssertionError("no confirmed cache");
 }
 void runChecks()throws Exception{
  BackendContext ctx=new BackendContext(Files.createTempDirectory("reading-dog-retry-"),Path.of("backend/assets"));
  LocalLibrary db=new LocalLibrary();
  ctx.getBackendPrefs("api_profiles",0).edit().putString("content",fakeProfile(new NovelApi(ctx,db),"1111").toString()).commit();
  AtomicInteger calls=new AtomicInteger();
  CountDownLatch failed=new CountDownLatch(1),retried=new CountDownLatch(1);
  ParagraphCommentApi api=new ParagraphCommentApi(ctx,db,(url,h,b)->{
   int n=calls.incrementAndGet();
   if(n==2){failed.countDown();throw new java.io.IOException("temporary failure");}
   if(n==3)retried.countDown();
   JSONObject raw=new JSONObject().put(n==1?"1":"2",new JSONObject().put("count",n));
   return new JSONObject().put("code",0).put("data",new JSONObject().put("data",raw)).toString();
  });
  api.stats("123","777","v1");
  ok(failed.await(4,TimeUnit.SECONDS),"confirmation failed as simulated");
  ok(api.stats("123","777","v1").counts().optInt("1")==1,"keep first response during retry delay");
  progressiveReferences();slowReferences();exactReferences();movedThreads();contentRecovery();firstRead();statsCache();partialStats();
  ok(retried.await(35,TimeUnit.SECONDS),"background retry without reader traffic");
  JSONObject merged=settled(api,"123","777","v1").counts();
  ok(calls.get()==3&&merged.optInt("1")==1&&merged.optInt("2")==3,"retry merges original response once");
 }
 // One slow thread used to discard every good bubble with a 502 at 4.5 seconds.
 void progressiveReferences()throws Exception{
  BackendContext ctx=new BackendContext(Files.createTempDirectory("reading-dog-stream-"),Path.of("backend/assets"));
  LocalLibrary db=new LocalLibrary();
  ctx.getBackendPrefs("api_profiles",0).edit().putString("content",fakeProfile(new NovelApi(ctx,db),"1111").toString()).commit();
  JSONObject mapping=ChapterContent.parse("777","test","<p idx='1'>甲</p><p idx='2'>乙</p><p idx='3'>丙</p>").put("item_version","v1");
  CountDownLatch gate=new CountDownLatch(1);
  AtomicInteger full=new AtomicInteger();
  ParagraphCommentApi api=new ParagraphCommentApi(ctx,db,(url,h,request)->{
   int id=request.getJSONObject("business_param").getInt("para_index");
   boolean probe=request.getInt("count")==2;
   if(!probe)full.incrementAndGet();
   if(id==2){
    if(!gate.await(4,TimeUnit.SECONDS))throw new AssertionError("no early result");
    Thread.sleep(5400);
   }
   String text=id==1?"甲":id==2&&!probe?"乙":"旧文";
   JSONObject common=new JSONObject().put("group_id","777").put("content",new JSONObject())
       .put("user_info",new JSONObject().put("base_info",new JSONObject()));
   JSONObject expand=new JSONObject().put("book_id","123").put("para_src_content",text)
       .put("comment_pos",new JSONObject().put("start_para_index",id).put("end_para_index",id));
   JSONObject item=new JSONObject().put("comment_id","a").put("common",common).put("expand",expand);
   JSONObject data=new JSONObject().put("common_list_info",new JSONObject().put("total",9).put("has_more",true).put("cursor","next"))
       .put("data_list",new JSONArray().put(new JSONObject().put("comment",item)));
   return new JSONObject().put("code",0).put("data",data).toString();
  });
  api.cache.put(ParagraphCommentApi.key("mapping","123","777","","",""),mapping);
  api.cache.put(ParagraphCommentApi.key("stats","123","777","v1","",""),new JSONObject().put("1",9).put("2",9).put("3",9));
  List<ParagraphCommentApi.Stats> batches=new ArrayList<>();
  long start=System.nanoTime();
  api.stream("123","777","v1",0,15000,true,batch->{batches.add(batch);gate.countDown();});
  ok(System.nanoTime()-start>TimeUnit.SECONDS.toNanos(5),"new stream remains open past five seconds");
  ok(batches.size()==2&&batches.get(0).status().equals("PARTIAL")&&batches.get(0).counts().similar(new JSONObject().put("1",9)),
      "independent native quote reaches the client before slow verification");
  ok(!batches.get(1).verifying()&&batches.get(1).status().equals("HIT")&&batches.get(1).counts().similar(new JSONObject().put("1",9).put("2",9)),
      "full fallback accepts newly proven thread and rejects obsolete quote");
  ok(full.get()==2&&api.cache.get(ParagraphCommentApi.key("page","123","777","v1","1",""))==null,
      "probe is not the normal first page");
  // Each successful partial advances the idle deadline. Reuse the fixture, without upstream calls.
  AtomicInteger emitted=new AtomicInteger();
  String k=ParagraphCommentApi.key("reference","123","777","v1","2","");
  api.cache.put(k,new JSONObject().put("count",9).put("retry",true));
  api.stream("123","777","v1",0,450,true,batch->{
   if(emitted.incrementAndGet()==1){
    try{Thread.sleep(510);}catch(InterruptedException e){throw new java.io.IOException(e);}
    api.cache.put(k,new JSONObject().put("count",9).put("dest","2").put("visible",9));
    api.signalStats();
   }
  });
  ok(emitted.get()==2,"verified delivery renews the silence deadline");
  api.comments("123","777","v1","1","","甲");
  ok(full.get()==3,"click fetches a real first page");
 }
 void slowReferences()throws Exception{
  BackendContext ctx=new BackendContext(Files.createTempDirectory("reading-dog-slow-"),Path.of("backend/assets"));
  LocalLibrary db=new LocalLibrary();
  ctx.getBackendPrefs("api_profiles",0).edit().putString("content",fakeProfile(new NovelApi(ctx,db),"1111").toString()).commit();
  JSONObject mapping=ChapterContent.parse("777","test","<p idx='1'>正确</p><p idx='2'>稍慢</p><p idx='3'>新版</p>").put("item_version","v1");
  CountDownLatch release=new CountDownLatch(1);
  AtomicInteger calls=new AtomicInteger();
  ParagraphCommentApi api=new ParagraphCommentApi(ctx,db,(url,h,body)->{
   if(url.contains("idea/list")){
    JSONObject counts=new JSONObject();
    for(String id:List.of("1","2","3"))counts.put(id,new JSONObject().put("count",9));
    return new JSONObject().put("code",0).put("data",new JSONObject().put("data",counts)).toString();
   }
   int id=body.getJSONObject("business_param").getInt("para_index");
   calls.incrementAndGet();
   if(id==2&&!release.await(8,TimeUnit.SECONDS))throw new AssertionError("test gate expired");
   String quote=id==1?"正确":id==2?"稍慢":"旧版";
   JSONObject common=new JSONObject().put("group_id","777").put("content",new JSONObject().put("text","回复"))
     .put("user_info",new JSONObject().put("base_info",new JSONObject()));
   JSONObject expand=new JSONObject().put("book_id","123").put("para_src_content",quote)
     .put("comment_pos",new JSONObject().put("start_para_index",id).put("end_para_index",id));
   JSONObject item=new JSONObject().put("comment_id","c"+id).put("common",common).put("expand",expand);
   JSONObject data=new JSONObject().put("common_list_info",new JSONObject().put("total",1))
     .put("data_list",new JSONArray().put(new JSONObject().put("comment",item)));
   return new JSONObject().put("code",0).put("data",data).toString();
  });
  api.cache.put(ParagraphCommentApi.key("mapping","123","777","","",""),mapping);
  // v0.55 includes the previous metadata request in its 5s timer.
  long started=System.nanoTime();
  api.cache.put(ParagraphCommentApi.key("entry-start","123","777","v1","",""),
      new JSONObject().put("start",started-TimeUnit.MILLISECONDS.toNanos(2750)));
  try{
   var ready=api.confirmed("123","777","v1");
   long ms=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started);
   ok(!ready.verifying()&&ready.counts().similar(new JSONObject().put("1",1)),
      "only independently confirmed visible count returned while slow, never raw or obsolete");
   ok(ms<2050&&ready.status().equals("PARTIAL"),"remaining client budget and partial status, ms="+ms);
   ok(ready.response(true).optBoolean("partial")&&!ready.response(true).getBoolean("verifying"),
      "v0.55 accepts individually verified results, completeness stays explicit");
   List<ParagraphCommentApi.Stats> batches=new ArrayList<>();
   api.stream("123","777","v1",3,420,batches::add);
   ok(batches.size()==1&&batches.get(0).status().equals("PARTIAL")&&batches.get(0).counts().similar(ready.counts()),
      "stream timeout keeps only the verified native route and never signals completion");
   JSONObject stats=new JSONObject().put("1",9).put("2",9).put("3",9).put("4",1);
   api.cache.put(ParagraphCommentApi.key("reference","123","777","v1","4",""),
       new JSONObject().put("count",1).put("dest","2").put("visible",1));
   var pendingSample=new ParagraphCommentApi.Stats(stats,"VERIFYING",true);
   ok(api.references.resolve("123","777","v1",mapping,pendingSample,true).verifying(),
      "statistics still under verification cannot be finalized");
   var moved=api.references.resolve("123","777","v1",mapping,new ParagraphCommentApi.Stats(stats,"HIT"),true);
   ok(moved.counts().similar(ready.counts()),"moved route waits for possible native thread");
   ok(api.comments("123","777","v1","1","","正确").getJSONArray("items").length()==1,"verified result opens exact thread");
  }finally{release.countDown();}
  List<ParagraphCommentApi.Stats> completed=new ArrayList<>();
  api.stream("123","777","v1",0,1800,completed::add);
  ok(!completed.isEmpty()&&!"PARTIAL".equals(completed.get(completed.size()-1).status())
     &&completed.get(completed.size()-1).counts().length()==2,"stream complete excludes obsolete text");
  var full=api.confirmed("123","777","v1");
  ok(!full.verifying()&&full.counts().similar(new JSONObject().put("1",1).put("2",1))&&calls.get()==3,
     "later request sees completed verification without repeating slow work or adding obsolete text");
 }
 void exactReferences()throws Exception{
  BackendContext ctx=new BackendContext(Files.createTempDirectory("reading-dog-refs-"),Path.of("backend/assets"));
  LocalLibrary db=new LocalLibrary();
  ctx.getBackendPrefs("api_profiles",0).edit().putString("content",fakeProfile(new NovelApi(ctx,db),"1111").toString()).commit();
  JSONObject mapping=ChapterContent.parse("777","test","<p idx='0'>新版</p><p idx='1'>保留</p><p idx='2'>重复</p><p idx='3'>重复</p><p idx='4'>移动</p><p idx='8'>前文和原文</p><p idx='9'>局部原文</p>").put("item_version","v1");
  JSONObject range=new JSONObject().put("start_word_pos",2).put("end_word_pos",4);
  ok(!ParagraphReferences.matches("原文其他","原文",range),"wrong offset rejected even for an exact substring");
  ok(!ParagraphReferences.matches("局部原文","原文",null),"unlocated fragments rejected");
  ok(!ParagraphReferences.matches("局部原文","原文",range.put("end_word_pos",5)),"wrong end rejected");
  AtomicInteger lookups=new AtomicInteger(),empty=new AtomicInteger();
  ParagraphCommentApi api=new ParagraphCommentApi(ctx,db,(url,h,body)->{
   if(url.contains("idea/list")){
    JSONObject counts=new JSONObject();
    for(int n:new int[]{0,1,8,9,29,42,50,60})counts.put(""+n,new JSONObject().put("count",n==1||n==8?2:1));
    return new JSONObject().put("code",0).put("data",new JSONObject().put("data",counts)).toString();
   }
   if(!url.contains("comment/list"))throw new AssertionError("unexpected route");
   int pid=body.getJSONObject("business_param").getInt("para_index");
   lookups.incrementAndGet();
   String text=switch(pid){case 0->"旧版";case 1->"保留\n";case 8,9->"原文";case 29->"移动";case 42->"重复";case 50->"消失";default->"新版";};
   JSONObject common=new JSONObject().put("group_id",pid==60?"888":"777")
     .put("content",new JSONObject().put("text","评论")).put("user_info",new JSONObject().put("base_info",new JSONObject()));
   JSONObject expand=new JSONObject().put("book_id","123").put("para_src_content",text)
     .put("comment_pos",new JSONObject().put("start_para_index",pid).put("end_para_index",pid));
   JSONObject comment=new JSONObject().put("comment_id","comment-"+pid).put("common",common).put("expand",expand);
   JSONObject data=new JSONObject().put("extra",new JSONObject().put("para_content",text))
     .put("common_list_info",new JSONObject().put("total",1))
     .put("data_list",new JSONArray().put(new JSONObject().put("comment",comment)));
   if(pid==8||pid==9){
    // A thread summary can quote only the suffix, while a second comment quotes the whole paragraph.
    expand.getJSONObject("comment_pos").put("start_word_pos",pid==8?3:2).put("end_word_pos",4);
    if(pid==8){
     JSONObject full=new JSONObject(comment.toString()).put("comment_id","full");
     full.getJSONObject("expand").put("para_src_content","前文和原文").getJSONObject("comment_pos")
        .put("start_word_pos",0).put("end_word_pos",5);
     data.getJSONArray("data_list").put(new JSONObject().put("comment",full));
     data.getJSONObject("common_list_info").put("total",2);
    }
   }
   if(pid==1){
    JSONObject wrong=new JSONObject(comment.toString()).put("comment_id","unrelated");
    wrong.getJSONObject("expand").put("para_src_content","另一段");
    data.getJSONArray("data_list").put(new JSONObject().put("comment",wrong));
    data.getJSONObject("common_list_info").put("total",2);
   }
   if(pid==29&&empty.getAndIncrement()==0)data.put("data_list",new JSONArray());
   return new JSONObject().put("code",0).put("data",data).toString();
  });
  api.cache.put(ParagraphCommentApi.key("mapping","123","777","","",""),mapping);
  ParagraphCommentApi.Stats result=api.confirmed("123","777","v1");
  ok(result.counts().similar(api.verifiedStats("123","777","v1").counts()),"final counts match legacy verification");
  JSONObject counts=result.counts();
  ok(!result.verifying()&&counts.length()==4&&counts.optLong("8")==2&&counts.optLong("9")==1&&counts.optLong("1")==1&&counts.optLong("4")==1,
     "only exact references, including unique moves, reach bubbles: "+counts);
  ok(api.comments("123","777","v1","8","","前文和原文").getJSONArray("items").length()==2,
     "mixed whole and partial quotes both open");
  ok(lookups.get()==9,"verification shared across polls, retry only the empty list");
  JSONObject mixed=api.comments("123","777","v1","1","","保留");
  ok(mixed.getJSONArray("items").length()==1&&mixed.getLong("total")==1,"mixed historical comments excluded");
  JSONObject page=api.comments("123","777","v1","4","","移动");
  ok(page.getJSONArray("items").getJSONObject(0).getString("id").equals("comment-29"),"open moved paragraph with original scope");
  try{api.comments("123","777","v1","0","","新版");throw new AssertionError("stale text accepted");}
  catch(java.io.IOException expected){ok(true,"reject stale cached client request");}
 }
 ParagraphCommentApi.Stats confirmed(ParagraphCommentApi api,String book,String chapter,String version)throws Exception{
  long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(7);
  while(System.nanoTime()<deadline){
   var stats=api.verifiedStats(book,chapter,version);
   if(!stats.verifying())return stats;
   Thread.sleep(40);
  }
  throw new AssertionError("reference verification timed out");
 }
 void movedThreads()throws Exception{
  BackendContext ctx=new BackendContext(Files.createTempDirectory("reading-dog-moved-"),Path.of("backend/assets"));
  LocalLibrary db=new LocalLibrary();
  ctx.getBackendPrefs("api_profiles",0).edit().putString("content",fakeProfile(new NovelApi(ctx,db),"1111").toString()).commit();
  String a="长段原文甲".repeat(15),b="长段原文乙".repeat(16),c="测试工资 800元的场景".repeat(6),d="这是被另外两段明确定位的一段文字。",e="这段 LY 科技文字不同".repeat(15);
  String[] quotes={a,b,c,d,e,"短句","被重复的原文".repeat(12)};
  int[] ids={5,8,12,15,19,21,22};
  NovelApi.Transport wire=(url,h,body)->{
   JSONObject data=new JSONObject();
   if(url.contains("idea/list")){
    JSONObject counts=new JSONObject();
    if(body.getString("chapter_id").equals("739"))for(int id:ids)counts.put(""+id,new JSONObject().put("count",id==15?2:1));
    data.put("data",counts);
   }else{
    int id=body.getJSONObject("business_param").getInt("para_index");
    String q=quotes[Arrays.binarySearch(ids,id)];
    JSONArray rows=new JSONArray();
    for(int n=0;n<(id==15?2:1);n++){
     JSONObject common=new JSONObject().put("group_id","739").put("content",new JSONObject().put("text","评论")).put("user_info",new JSONObject().put("base_info",new JSONObject()));
     JSONObject expand=new JSONObject().put("book_id","123").put("item_version","historical").put("para_src_content",q)
       .put("comment_pos",new JSONObject().put("start_para_index",id).put("end_para_index",id).put("start_word_pos",0).put("end_word_pos",q.length()));
     rows.put(new JSONObject().put("comment",new JSONObject().put("comment_id",id+"-"+n).put("common",common).put("expand",expand)));
    }
    data.put("common_list_info",new JSONObject().put("total",rows.length())).put("data_list",rows);
   }
   return new JSONObject().put("code",0).put("data",data).toString();
  };
  ParagraphCommentApi api=new ParagraphCommentApi(ctx,db,wire);
  api.cache.put(ParagraphCommentApi.key("mapping","123","739","","",""),ChapterContent.parse("739","old","<p idx='5'>坐。</p>").put("item_version","v1"));
  ok(confirmed(api,"123","739","v1").counts().isEmpty(),"never display by obsolete index");
  api=new ParagraphCommentApi(ctx,db,wire);
  String html="<p idx='2'>"+b+"</p><p idx='6'>"+c.replace(" ","")+"</p><p idx='9'>"+d+"</p><p idx='13'>"+e.replace(" ","")+"</p><p idx='15'>短句</p><p idx='16'>"+quotes[6]+"</p><p idx='17'>"+quotes[6]+"</p>";
  api.cache.put(ParagraphCommentApi.key("mapping","123","865","","",""),ChapterContent.parse("865","first","<p idx='22'>"+a+"</p>").put("item_version","v2"));
  api.cache.put(ParagraphCommentApi.key("mapping","123","866","","",""),ChapterContent.parse("866","second",html).put("item_version","v3"));
  ok(confirmed(api,"123","865","v2").counts().optInt("22")==1,"long unique original recovered across chapters after restart");
  JSONObject counts=confirmed(api,"123","866","v3").counts();
  ok(counts.length()==4&&counts.optInt("2")==1&&counts.optInt("6")==1&&counts.optInt("9")==2&&counts.optInt("13")==1,"six comments recovered without short or repeated text: "+counts);
  ok(api.comments("123","866","v3","9","",d).getJSONArray("items").length()==2,"thread opens from its original chapter");
  api=new ParagraphCommentApi(ctx,db,wire);
  api.cache.put(ParagraphCommentApi.key("mapping","123","865","","",""),ChapterContent.parse("865","first","<p idx='22'>"+a+"</p>").put("item_version","v2"));
  ok(confirmed(api,"123","865","v2").counts().optInt("22")==1,"refresh route before duplicate arrives");
  api.cache.put(ParagraphCommentApi.key("mapping","123","866","","",""),ChapterContent.parse("866","second",html).put("item_version","v3"));
  ok(api.comments("123","866","v3","9","",d).getJSONArray("items").length()==2,"cached phone bubble opens after server restart");
  JSONObject updated=ChapterContent.parse("866","edited",html.replace(b,"替换后的正文")).put("item_version","v4");
  api.cache.put(ParagraphCommentApi.key("mapping","123","866","","",""),updated);
  ok(confirmed(api,"123","866","v4").counts().isEmpty(),"without the long anchor neither shorter nor space-only matches stand alone");
  try{api.comments("123","866","v3","9","",d);throw new AssertionError("old text accepted after revision");}
  catch(java.io.IOException expected){ok(true,"obsolete client version rejected after revision");}
  ok(api.references.moves.find("999","888","v2",updated.getJSONArray("paragraph_meta")).isEmpty(),"book isolation");
  api.cache.put(ParagraphCommentApi.key("mapping","123","867","","",""),ChapterContent.parse("867","duplicate","<p idx='3'>"+a+"</p>").put("item_version","v4"));
  ok(confirmed(api,"123","867","v4").counts().isEmpty()&&confirmed(api,"123","865","v2").counts().isEmpty(),"duplicate across chapters invalidates both routes");
  try{api.comments("123","865","v2","22","",a);throw new AssertionError("ambiguous cached route accepted");}
  catch(java.io.IOException expected){ok(true,"cached page cannot bypass duplicate detection");}
 }
 void firstRead()throws Exception{
  BackendContext ctx=new BackendContext(Files.createTempDirectory("reading-dog-first-"),Path.of("backend/assets"));
  LocalLibrary db=new LocalLibrary();
  ctx.getBackendPrefs("api_profiles",0).edit().putString("content",fakeProfile(new NovelApi(ctx,db),"1111").toString()).commit();
  AtomicInteger calls=new AtomicInteger();
  CountDownLatch started=new CountDownLatch(1),release=new CountDownLatch(1);
  long[] times=new long[2];
  ParagraphCommentApi api=new ParagraphCommentApi(ctx,db,(url,headers,body)->{
   int n=calls.incrementAndGet();
   JSONObject raw=new JSONObject();
   if(n==1){
    raw.put("1",new JSONObject().put("count",7)).put("2",new JSONObject().put("count",3)).put("3",new JSONObject().put("count",5));
    times[0]=System.nanoTime();
   }else{
    times[1]=System.nanoTime();started.countDown();
    if(!release.await(5,TimeUnit.SECONDS))throw new AssertionError("foreground waiting on verification");
    raw.put("1",new JSONObject().put("count",4)).put("2",new JSONObject().put("count",0)).put("4",new JSONObject().put("count",9));
   }
   return new JSONObject().put("code",0).put("data",new JSONObject().put("data",raw)).toString();
  });
  var cold=api.stats("123","777","v1");
  JSONObject first=cold.counts();
  ok(cold.verifying()&&cold.response(true).getBoolean("verifying")&&cold.response(true).getJSONObject("counts").similar(first),"cold miss reports scheduled verification");
  ok(cold.response(false).similar(first)&&!first.has("verifying"),"legacy count response unchanged");
  try{
   ok(first.optInt("1")==7&&calls.get()==1,"first result returned directly");
   ok(started.await(4,TimeUnit.SECONDS),"cold chapter schedules second fetch");
   ok(times[1]-times[0]>=TimeUnit.MILLISECONDS.toNanos(990),"wait one second before confirmation");
   for(int i=0;i<10;i++)ok(api.stats("123","777","v1").counts().similar(first),"no extra fetch while verifying");
  }finally{release.countDown();}
  var ready=settled(api,"123","777","v1");
  ok(!ready.response(true).getBoolean("verifying"),"merged counts stop page checks");
  JSONObject merged=ready.counts();
  ok(merged.optInt("1")==4&&merged.optInt("2")==3&&merged.optInt("3")==5&&merged.optInt("4")==9,"merge union using latest positive counts");
  ok(first.optInt("1")==7&&!first.has("4")&&calls.get()==2,"first response unchanged and exactly two requests");
 }
 void statsCache()throws Exception{
  BackendContext ctx=new BackendContext(Files.createTempDirectory("reading-dog-stats-"),Path.of("backend/assets"));
  LocalLibrary db=new LocalLibrary();
  ctx.getBackendPrefs("api_profiles",0).edit().putString("content",fakeProfile(new NovelApi(ctx,db),"1111").toString()).commit();
  AtomicInteger calls=new AtomicInteger();
  CountDownLatch started=new CountDownLatch(1),release=new CountDownLatch(1);
  int[] count={7};
  NovelApi.Transport wire=(url,headers,body)->{
   if(!url.contains("commentapi/idea/list/"))throw new AssertionError("unexpected request");
   calls.incrementAndGet();
   if(url.contains("/888/")){
    started.countDown();
    if(!release.await(5,TimeUnit.SECONDS))throw new AssertionError("concurrent load timed out");
   }
   if(count[0]==-1)throw new java.io.IOException("offline");
   JSONObject raw=new JSONObject();
   if(count[0]!=-2)raw.put("1",new JSONObject().put("count",count[0]));
   return new JSONObject().put("code",0).put("data",new JSONObject().put("data",raw)).toString();
  };
  ParagraphCommentApi api=new ParagraphCommentApi(ctx,db,wire);
  String key=ParagraphCommentApi.key("stats","123","777","v1","","");
  ok(api.stats("123","777","v1").status().equals("MISS"),"first load");
  settled(api,"123","777","v1");
  long written=System.currentTimeMillis()-599000;
  api.cache.times.put(key,written);
  for(int i=0;i<19;i++)ok(api.stats("123","777","v1").counts().getLong("1")==7,"repeat count");
  ok(calls.get()==2&&api.cache.times.get(key)==written,"20 reads share two cold fetches without extending TTL");
  api.stats("123","777","v2");api.stats("456","777","v1");api.stats("123","778","v1");
  settled(api,"123","777","v2");settled(api,"456","777","v1");settled(api,"123","778","v1");
  ok(calls.get()==8,"version book and chapter isolated");
  long expired=System.currentTimeMillis()-600000;
  api.cache.times.put(key,expired);
  ok(!api.cache.get(key).stale,"other cache types retain 30 minute lifetime");
  for(int invalid:new int[]{-1,-2,0,-3}){
   count[0]=invalid;
   var result=api.stats("123","777","v1");
   ok(result.status().equals("STALE")&&result.counts().getLong("1")==7&&api.cache.times.get(key)==expired,"stale fallback without renewal "+invalid);
  }
  count[0]=12;
  ok(api.stats("123","777","v1").counts().getLong("1")==12&&calls.get()==13,"refresh succeeds after outage");
  count[0]=-1;
  try{api.stats("123","999","v1");throw new AssertionError("cold failure masked");}
  catch(java.io.IOException expected){ok(true,"cold failure propagates");}
  count[0]=-2;
  ok(api.stats("123","999","v1").counts().length()==0&&settled(api,"123","999","v1").counts().length()==0,"legitimate empty chapter cached");
  count[0]=17;
  int before=calls.get();
  ExecutorService pool=Executors.newFixedThreadPool(4);
  try{
   List<Future<ParagraphCommentApi.Stats>> reads=new ArrayList<>();
   for(int i=0;i<4;i++)reads.add(pool.submit(()->api.stats("123","888","v1")));
   ok(started.await(3,TimeUnit.SECONDS),"concurrent request started");
   ok(api.stats("123","777","v1").status().equals("HIT"),"other chapters remain available");
   release.countDown();
   for(var read:reads)ok(read.get(5,TimeUnit.SECONDS).verifying()&&read.get().counts().getLong("1")==17,"shared responses retain verification status");
   ok(calls.get()==before+1,"concurrent devices share one fetch");
   settled(api,"123","888","v1");
   ok(calls.get()==before+2,"one confirmation across concurrent devices");
  }finally{release.countDown();pool.shutdownNow();}
 }
 void partialStats()throws Exception{
  BackendContext ctx=new BackendContext(Files.createTempDirectory("reading-dog-partial-"),Path.of("backend/assets"));
  LocalLibrary db=new LocalLibrary();
  ctx.getBackendPrefs("api_profiles",0).edit().putString("content",fakeProfile(new NovelApi(ctx,db),"1111").toString()).commit();
  String key=ParagraphCommentApi.key("stats","123","777","v1","","");
  for(String mode:List.of("confirm","failure","empty")){
   AtomicInteger calls=new AtomicInteger();
   CountDownLatch started=new CountDownLatch(1),release=new CountDownLatch(1);
   ParagraphCommentApi api=new ParagraphCommentApi(ctx,db,(url,headers,body)->{
    int n=calls.incrementAndGet();
    JSONObject data=new JSONObject();
    if(n==1){
     data.put("1",new JSONObject().put("count",4)).put("2",new JSONObject().put("count",0))
         .put("4",new JSONObject().put("count",9));
    }else{
     started.countDown();
     if(!release.await(5,TimeUnit.SECONDS))throw new AssertionError("blocked foreground response");
     if(mode.equals("failure"))throw new java.io.IOException("private upstream detail");
     if(mode.equals("confirm"))data.put("1",new JSONObject().put("count",5)).put("3",new JSONObject().put("count",8));
    }
    return new JSONObject().put("code",0).put("data",new JSONObject().put("data",data)).toString();
   });
   api.cache.put(key,new JSONObject().put("1",6).put("2",2).put("3",3));
   api.cache.times.put(key,System.currentTimeMillis()-600001);
   try{
    var first=api.stats("123","777","v1");
    JSONObject out=first.counts();
    ok(first.verifying()&&first.status().equals("VERIFYING"),"provisional response marked");
    ok(out.optInt("2")==2&&out.optInt("3")==3,"protect both zero and omitted counts");
    ok(out.optInt("1")==4&&out.optInt("4")==9,"decreases and additions visible immediately");
    ok(started.await(4,TimeUnit.SECONDS),"confirmation runs in background");
    for(int n=0;n<10;n++)ok(api.stats("123","777","v1").counts().similar(out),"consistent provisional stats");
    ok(calls.get()==2,"one confirmation for every suspect in the chapter");
   }finally{release.countDown();}
   long limit=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);
   while(api.stats("123","777","v1").status().equals("VERIFYING")&&System.nanoTime()<limit)Thread.sleep(10);
   var result=api.stats("123","777","v1");
   ok(result.status().equals("HIT")&&calls.get()==2,"confirmation finished without another fetch");
   JSONObject current=result.counts();
   if(mode.equals("confirm")){
    ok(current.optInt("2")==0&&current.optInt("3")==8,"confirmed loss removed and temporary omission restored");
    ok(current.optInt("1")==5&&current.optInt("4")==9,"second response cannot erase newly missing paragraphs");
   }else{
    ok(current.optInt("2")==2&&current.optInt("3")==3&&current.optInt("4")==9,"failed or empty check preserves counts");
    api.cache.times.put(key,api.cache.times.get(key)-31000);
    ok(api.cache.get(key,ParagraphCommentApi.STATS_TTL).stale,"failed verification eligible for retry after 30 seconds");
   }
  }
 }
 void contentRecovery()throws Exception{
 BackendContext ctx=new BackendContext(Files.createTempDirectory("reading-dog-recovery-"),Path.of("backend/assets"));BackendPrefs profiles=ctx.getBackendPrefs("api_profiles",0);LocalLibrary db=new LocalLibrary();NovelApi helper=new NovelApi(ctx,db);JSONObject original=fakeProfile(helper,"1111");String savedSearch="search-kept";profiles.edit().putString("content",original.toString()).putString("search",savedSearch).commit();
 final int[] registrations={0},keys={0},batches={0};final boolean[] alwaysEmpty={false},registerEmpty={false};byte[] key=ProtocolCrypto.hex("000102030405060708090a0b0c0d0e0f"),iv=new byte[16];
 NovelApi.Transport wire=(url,headers,body)->{
 if(url.contains("device_register")){registrations[0]++;return new JSONObject().put("install_id_str",Integer.toString(2222+registrations[0])).put("device_id_str","987654321001").toString();}
 if(url.contains("registerkey")){keys[0]++;if(registerEmpty[0]){registerEmpty[0]=false;throw new NovelApi.EmptyResponse();}return new JSONObject().put("code",0).put("data",new JSONObject().put("key",ProtocolCrypto.b64(ProtocolCrypto.cat(iv,ProtocolCrypto.aes(key,ProtocolCrypto.REGISTER_KEY,iv,false))))).toString();}
 if(url.contains("directory/all_items"))return new JSONObject().put("code",0).put("data",new JSONObject().put("item_data_list",
     new JSONArray().put(new JSONObject().put("item_id","777").put("version","v1")))).toString();
 if(url.contains("batch_full")){batches[0]++;if(alwaysEmpty[0]||url.contains("iid=1111&"))throw new NovelApi.EmptyResponse();String cid=url.substring(url.indexOf("item_ids=")+9).split("&")[0];String content=ProtocolCrypto.b64(ProtocolCrypto.cat(iv,ProtocolCrypto.aes(ProtocolCrypto.utf("<p idx='1'>恢复后的正文。</p>"),key,iv,false)));return new JSONObject().put("code",0).put("data",new JSONObject().put(cid,new JSONObject().put("title","测试章节").put("content",content))).toString();}
 throw new AssertionError("Unexpected transport path");};
 NovelApi client=new NovelApi(ctx,db,wire);JSONObject result=client.chapter("123","111");ok(result.getString("text").equals("恢复后的正文。"),"empty content recovered");ok(registrations[0]==1&&keys[0]==2&&batches[0]==2,"one initialization and one retry");ok(profiles.getString("search","").equals(savedSearch),"content refresh leaves search intact");record("content_empty_response_recovered_once",true);
 int before=registrations[0];ok(client.refreshContentProfile(original),"concurrent old profile reuses newer identity");ok(registrations[0]==before,"no duplicate initialization");
 NovelApi stale=new NovelApi(ctx,db,wire);stale.sessionKey=key;stale.keyIdentity="1111";int oldKeys=keys[0];stale.chapter("123","222");ok(keys[0]==oldKeys+1&&!stale.keyIdentity.equals("1111"),"stale client rebinds key to new identity");record("content_identity_key_binding",true);
 profiles.edit().putString("content",original.toString()).remove("content_reinitialized_at").commit();alwaysEmpty[0]=true;registrations[0]=0;keys[0]=0;batches[0]=0;try{new NovelApi(ctx,db,wire).chapter("123","333");throw new AssertionError("expected persistent empty failure");}catch(NovelApi.EmptyResponse expected){}ok(registrations[0]==1&&batches[0]==2,"persistent failure bounded to one retry");int oldBatches=batches[0];try{new NovelApi(ctx,db,wire).chapter("123","444");throw new AssertionError("expected cooldown failure");}catch(NovelApi.EmptyResponse expected){}ok(registrations[0]==1&&batches[0]==oldBatches+1,"cooldown prevents repeated initialization");record("content_recovery_bounded_and_rate_limited",true);
 alwaysEmpty[0]=false;registerEmpty[0]=true;profiles.edit().putString("content",original.toString()).remove("content_reinitialized_at").commit();registrations[0]=0;new NovelApi(ctx,db,wire).chapter("123","555");ok(registrations[0]==1,"registerkey empty recovers");record("registerkey_empty_response_recovered",true);
 // Downloaded chapters go straight to metadata, without a normal chapter GET to repair the profile.
 profiles.edit().putString("content",original.toString()).remove("content_reinitialized_at").commit();
 registrations[0]=0;batches[0]=0;
 ParagraphCommentApi offline=new ParagraphCommentApi(ctx,new LocalLibrary(),wire);
 ExecutorService readers=Executors.newFixedThreadPool(3);
 try{
  List<Future<JSONObject>> mappings=new ArrayList<>();
  for(int i=0;i<3;i++)mappings.add(readers.submit(()->offline.metadata("123","777")));
  for(var mapping:mappings){
   JSONObject resolved=mapping.get(8,TimeUnit.SECONDS);
   ok(resolved.getString("item_version").equals("v1")&&resolved.getString("text").equals("恢复后的正文。"),"offline mapping recovers without loading body first");
  }
  ok(registrations[0]==1&&batches[0]==3,"concurrent readers reuse one recovery and verified mapping");
 }finally{readers.shutdownNow();}
 profiles.edit().remove("content_reinitialized_at").commit();
 registrations[0]=0;batches[0]=0;alwaysEmpty[0]=true;
 ParagraphCommentApi outage=new ParagraphCommentApi(ctx,new LocalLibrary(),wire);
 for(int i=0;i<2;i++){
  try{outage.metadata("123","777");throw new AssertionError("expected mapping failure");}
  catch(NovelApi.EmptyResponse expected){
   ok(registrations[0]==1&&batches[0]==3+2*i,"persistent mapping failure bounded by shared cooldown");
  }
 }
 alwaysEmpty[0]=false;
 ok(outage.metadata("123","777").getString("item_version").equals("v1"),"failed mapping never cached");
 final int[] lookups={0},pages={0};
 NovelApi.Transport intermittent=(url,headers,body)->{
  if(url.contains("directory/all_items")&&++lookups[0]==1)throw new NovelApi.EmptyResponse();
  if(url.contains("commentapi/comment/list")){
   if(++pages[0]==1)throw new NovelApi.EmptyResponse();
   return new JSONObject().put("code",0).put("data",new JSONObject().put("common_list_info",new JSONObject().put("total",0)).put("data_list",new JSONArray())).toString();
  }
  return wire.request(url,headers,body);
 };
 ParagraphCommentApi transientApi=new ParagraphCommentApi(ctx,new LocalLibrary(),intermittent);
 transientApi.metadata("123","777");
 ok(lookups[0]==3&&registrations[0]==1,"transient metadata failure retried without reinitialization");
 transientApi.comments("123","777","v1","1","","恢复后的正文。");
 transientApi.comments("123","777","v1","1","","恢复后的正文。");
 ok(pages[0]==2,"empty page retried, validated page reused");
 LocalLibrary cold=new LocalLibrary();
 ParagraphCommentApi comments=new ParagraphCommentApi(ctx,cold,wire);
 int initial=batches[0];
 JSONObject mapping=comments.metadata("123","777");
 ok(mapping.getString("item_version").equals("v1")&&batches[0]==initial+1,"downloaded chapter metadata works without a server body");
 cold.cache.clear();
 comments.validateParagraph("123","777","v1","1","恢复后的正文。");
 ok(batches[0]==initial+1,"mapping survives body eviction");
 ParagraphCommentApi restarted=new ParagraphCommentApi(ctx,new LocalLibrary(),wire);
 restarted.validateParagraph("123","777","v1","1","恢复后的正文。");
 ok(batches[0]==initial+2,"cached client opens comment page after server restart");
 for(String[] bad:new String[][]{{"v0","1","恢复后的正文。"},{"v1","2","恢复后的正文。"},{"v1","1","不同正文"}}){
  try{restarted.validateParagraph("123","777",bad[0],bad[1],bad[2]);throw new AssertionError("incorrect paragraph accepted");}
  catch(java.io.IOException expected){ok(expected.getMessage().contains("映射不一致"),"reject mismatched version, paragraph ID or text");}
 }
 // Existing identical revisions share a verified body. A manual refresh always checks upstream.
 int beforeRevision=batches[0];
 ok(restarted.revision("123","777",false).getString("item_version").equals("v1")&&batches[0]==beforeRevision,"reuse verified body");
 restarted.revision("123","777",true);
 ok(batches[0]==beforeRevision+1,"manual revision bypasses body cache");
 AtomicInteger snapshots=new AtomicInteger();
 ParagraphCommentApi changing=new ParagraphCommentApi(ctx,new LocalLibrary(),(url,h,b)->{
  String raw=wire.request(url,h,b);
  return url.contains("directory/all_items")&&snapshots.incrementAndGet()>1?raw.replace("v1","v2"):raw;
 });
 try{changing.revision("123","777",true);throw new AssertionError("mixed revision");}
 catch(java.io.IOException expected){ok(expected.getMessage().contains("正文版本已更新"),"mid-fetch change rejected");}
 // Exercise cold entry using the same controlled chapter and directory fixtures.
 CountDownLatch counting=new CountDownLatch(1);
 AtomicInteger samples=new AtomicInteger(),reads=new AtomicInteger(),versions=new AtomicInteger();
 NovelApi.Transport opening=(url,h,b)->{
  if(url.contains("idea/list")){
   samples.incrementAndGet();counting.countDown();
   return new JSONObject().put("code",0).put("data",new JSONObject().put("data",new JSONObject())).toString();
  }
  if(url.contains("batch_full")){
   reads.incrementAndGet();
   if(!counting.await(2,TimeUnit.SECONDS))throw new AssertionError("statistics started too late");
  }
  if(url.contains("directory/all_items"))versions.incrementAndGet();
  return wire.request(url,h,b);
 };
 LocalLibrary entryDb=new LocalLibrary();
 ParagraphCommentApi entryApi=new ParagraphCommentApi(ctx,entryDb,opening);
 NovelApi reader=new NovelApi(ctx,entryDb,opening);
 JSONObject entered=entryApi.entry(reader,"123","777");
 ok(entered.getString("item_version").equals("v1")&&entered.optBoolean("paragraph_mapping"),"versioned entry");
 ok(versions.get()==2&&reads.get()==1,"one body bracketed by two version checks");
 var zero=entryApi.confirmed("123","777","v1");
 ok(!zero.verifying()&&zero.counts().length()==0&&samples.get()==2,"cold zero confirmed");
 ok(entryApi.entry(reader,"123","777").similar(entered)&&reads.get()==1,"warm entry reuses verified body");
 CountDownLatch began=new CountDownLatch(1);
 ParagraphCommentApi offlineStart=new ParagraphCommentApi(ctx,new LocalLibrary(),(url,h,b)->{
  if(url.contains("idea/list"))began.countDown();
  if(url.contains("batch_full")&&!began.await(2,TimeUnit.SECONDS))throw new AssertionError("mapping blocked count startup");
  return opening.request(url,h,b);
 });
 ok(offlineStart.entryMetadata("123","777").getString("item_version").equals("v1")
    &&offlineStart.cache.get(ParagraphCommentApi.key("entry-start","123","777","v1","",""))!=null,
    "metadata overlaps statistics and hands timing to the same edition");
 AtomicInteger changes=new AtomicInteger();
 ParagraphCommentApi changedApi=new ParagraphCommentApi(ctx,entryDb,(url,h,b)->{
  String raw=opening.request(url,h,b);
  if(url.contains("directory/all_items")&&changes.incrementAndGet()>1)return raw.replace("v1","v2");
  return raw;
 });
 JSONObject unstable=changedApi.entry(reader,"123","777");
 ok(!unstable.has("item_version")&&unstable.getString("text").equals(entered.getString("text")),"version race keeps body unmarked");
 ok(changedApi.cache.get(ParagraphCommentApi.key("mapping","123","777","","",""))==null,"mixed mapping never cached");
 ParagraphCommentApi broken=new ParagraphCommentApi(ctx,entryDb,(url,h,b)->{throw new java.io.IOException("version unavailable");});
 ok(broken.entry(reader,"123","777").getString("text").equals(entered.getString("text")),"version error cannot block reading");
 // Upstream returned HTTP 200 and a business error only on the chapter request.
 AtomicInteger failures=new AtomicInteger(1),attempts=new AtomicInteger();
 NovelApi.Transport errors=(url,h,body)->{
  if(url.contains("batch_full")){
   attempts.incrementAndGet();
   if(failures.getAndDecrement()>0)return "{\"code\":110,\"message\":\"ERROR\"}";
  }
  return wire.request(url,h,body);
 };
 profiles.edit().remove("content_reinitialized_at").commit();
 registrations[0]=0;
 ParagraphCommentApi transientError=new ParagraphCommentApi(ctx,new LocalLibrary(),errors);
 ok(transientError.metadata("123","777").getBoolean("paragraph_mapping")&&registrations[0]==0&&attempts.get()==2,
    "transient 110 retries without resetting the profile");
 failures.set(2);
 ParagraphCommentApi recover=new ParagraphCommentApi(ctx,new LocalLibrary(),errors);
 ok(recover.metadata("123","777").getString("item_version").equals("v1")&&registrations[0]==1,
    "repeated chapter 110 recovers once and verifies the version");
 failures.set(20);
 attempts.set(0);
 profiles.edit().remove("content_reinitialized_at").remove("content_110_at").commit();
 long[] clock={0};
 ctx.nanoTime=()->clock[0];
 ParagraphCommentApi blocked=new ParagraphCommentApi(ctx,new LocalLibrary(),errors);
 for(int i=0;i<3;i++){
  try{blocked.metadata("123","777");throw new AssertionError("persistent 110 accepted");}
  catch(java.io.IOException expected){ok(expected.getMessage().contains("110"),"preserve error code");}
 }
 ok(attempts.get()==3&&registrations[0]==2,"cooldown limits repeat traffic");
 clock[0]=TimeUnit.SECONDS.toNanos(61);
 profiles.edit().remove("content_reinitialized_at").putLong("content_110_at",System.currentTimeMillis()-7200000).remove("content_ok_at").commit();
 try{new NovelApi(new BackendContext(ctx.data,ctx.assets),new LocalLibrary(),errors).chapter("123","777");throw new AssertionError();}
 catch(java.io.IOException expected){ok(attempts.get()==5&&registrations[0]==2,"restart cannot loop through session repairs");}
 failures.set(0);
 ok(blocked.metadata("123","777").getBoolean("paragraph_mapping"),"recheck after cooldown uses fresh verified data");
 NovelApi.Transport unrelated=(url,h,body)->url.contains("directory/all_items")?"{\"code\":110}":wire.request(url,h,body);
 try{new ParagraphCommentApi(ctx,new LocalLibrary(),unrelated).metadata("123","777");throw new AssertionError();}
 catch(java.io.IOException expected){ok(registrations[0]==2,"no recovery for unrelated route");}
 profiles.edit().remove("content_reinitialized_at").commit();

 }
}
