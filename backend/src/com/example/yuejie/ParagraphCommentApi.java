package com.example.yuejie;
import org.json.*;import java.io.*;import java.util.*;import java.util.concurrent.*;
/** Read-only paragraph comments. Endpoints, body digest and sort=0 verified independently. */
final class ParagraphCommentApi {
 final NovelApi api;final LocalLibrary library;final CommentStore cache;
 ParagraphCommentApi(BackendContext c,LocalLibrary l){this(c,l,NovelApi::http);}
 ParagraphCommentApi(BackendContext c,LocalLibrary l,NovelApi.Transport transport){api=new NovelApi(c,l,transport);library=l;cache=new CommentStore(c);}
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
 JSONObject versions(String book,boolean force)throws Exception{String key=key("versions",book,"","","","");CommentStore.Entry old=cache.get(key);if(!force&&old!=null&&!old.stale)return old.value;JSONObject p=api.profile("content");List<String[]> pairs=api.contentPairs(p);pairs.add(new String[]{"book_id",book});pairs.add(new String[]{"book_type","0"});pairs.add(new String[]{"need_version","true"});JSONObject data=api.signed("/reading/bookapi/directory/all_items/v",pairs,p,null).getJSONObject("data"),out=new JSONObject();JSONArray items=data.getJSONArray("item_data_list");for(int i=0;i<items.length();i++){JSONObject x=items.getJSONObject(i);String v=x.optString("version");if(!v.isEmpty())out.put(x.getString("item_id"),v);}cache.put(key,out);return out;}
 JSONObject metadata(String book,String chapter)throws Exception{return metadata(book,chapter,()->true);}
 synchronized JSONObject metadata(String book,String chapter,java.util.function.BooleanSupplier active)throws Exception{
  NovelApi.id(book);NovelApi.id(chapter);
  if(!active.getAsBoolean())throw new IOException("Cancelled");
  // Offline readers do not GET the chapter first. The versioned mapping contains
  // its own body; eviction from the independent chapter cache is not a revision.
  String mappingKey=key("mapping",book,chapter,"","","");
  CommentStore.Entry cached=cache.get(mappingKey);
  JSONObject existing=library.chapter(book,chapter);
  if(cached!=null&&!cached.stale&&(existing==null||
      cached.value.optString("text").equals(existing.optString("text"))))return cached.value;

  // Offline readers may never issue the chapter GET that normally repairs an expired profile.
  JSONObject prior=api.profile("content");
  try{return refreshMapping(book,chapter,active,mappingKey);}
  catch(NovelApi.EmptyResponse failure){
   if(!active.getAsBoolean())throw failure;
   Thread.sleep(750);
   if(!active.getAsBoolean())throw failure;
   try{return refreshMapping(book,chapter,active,mappingKey);}
   catch(NovelApi.EmptyResponse repeated){
    // Reuse any concurrent recovery and the same cooldown as ordinary reading.
    if(!active.getAsBoolean()||!api.refreshContentProfile(prior))throw repeated;
    if(!active.getAsBoolean())throw new IOException("Cancelled");
    return refreshMapping(book,chapter,active,mappingKey);
   }
  }
 }
 JSONObject refreshMapping(String book,String chapter,java.util.function.BooleanSupplier active,String mappingKey)throws Exception{
  String version=versions(book,true).optString(chapter);
  if(version.isEmpty())throw new IOException("无法确认正文版本，暂不显示段评");
  if(!active.getAsBoolean())throw new IOException("Cancelled");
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
  return fresh;
 }
 static final long STATS_TTL=TimeUnit.MINUTES.toMillis(10);
 record Stats(JSONObject counts,String status){}
 private final ConcurrentMap<String,FutureTask<Stats>> pendingStats=new ConcurrentHashMap<>();

 Stats stats(String book,String chapter,String version)throws Exception{
  String k=key("stats",book,chapter,version,"","");
  // Share both success and failure for overlapping requests, without locking other chapters.
  FutureTask<Stats> work=new FutureTask<>(()->refreshStats(k,chapter,version));
  FutureTask<Stats> active=pendingStats.putIfAbsent(k,work);
  try{
   if(active==null){work.run();return work.get();}
   Stats result=active.get();
   return new Stats(result.counts(),"SHARED");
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
 private Stats refreshStats(String k,String chapter,String version)throws Exception{
  CommentStore.Entry old=cache.get(k,STATS_TTL);
  if(old!=null&&!old.stale)return new Stats(old.value,"HIT");
  JSONObject out=new JSONObject();
  try{
   JSONObject result=request("/novel/commentapi/idea/list/"+chapter+"/v1",
       new JSONObject().put("chapter_id",chapter).put("item_version",version));
   JSONObject raw=result.getJSONObject("data");
   for(String id:raw.keySet()){
    if(!id.matches("[0-9]+"))continue;
    long count=raw.getJSONObject(id).getLong("count");
    if(count<0)throw new IOException("段评数量无效");
    out.put(id,count);
   }
   if(raw.length()>0&&out.length()==0)throw new IOException("段评数量格式异常");
   if(old!=null&&positive(old.value)&&!positive(out))return new Stats(old.value,"STALE");
  }catch(InterruptedException e){
   Thread.currentThread().interrupt();throw e;
  }catch(Exception e){
   if(old==null)throw e;
   return new Stats(old.value,"STALE");
  }
  cache.put(k,out);
  return new Stats(out,"MISS");
 }
 static String secure(String url){return url.startsWith("http://")?"https://"+url.substring(7):url;}
 // The list summary may include paragraph terminators absent from extracted <p> text.
 // Preserve all other whitespace and characters so a different paragraph is still rejected.
 static boolean sameParagraph(String left,String right){return withoutTerminators(left).equals(withoutTerminators(right));}
 static String withoutTerminators(String text){int end=text.length();while(end>0&&(text.charAt(end-1)=='\n'||text.charAt(end-1)=='\r'))end--;return text.substring(0,end);}
 void validateParagraph(String book,String chapter,String version,String para,String expected)throws Exception{
  // The phone may still have a valid mapping after the server has restarted.
  JSONObject mapping=metadata(book,chapter);
  if(version.equals(mapping.optString("item_version"))){
   JSONArray paragraphs=mapping.optJSONArray("paragraph_meta");
   for(int i=0;paragraphs!=null&&i<paragraphs.length();i++){
    JSONObject p=paragraphs.getJSONObject(i);
    if(para.equals(p.optString("id"))&&sameParagraph(expected,p.optString("text")))return;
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
  validateParagraph(book,chapter,version,para,expected);
  CommentStore.Entry previous=cache.get(key("page",book,chapter,version,para,cursor));
  if(previous!=null&&!previous.stale)return previous.value;
  int pid=Integer.parseInt(para);JSONObject business=new JSONObject().put("book_id",book).put("item_version",version).put("para_index",pid);JSONObject body=new JSONObject().put("business_param",business).put("chapter_id",chapter).put("comment_source",2).put("comment_type",1).put("count",20).put("group_type",15).put("sort",0);if(!cursor.isEmpty())body.put("cursor",cursor);
  JSONObject raw=request("/novel/commentapi/comment/list/"+chapter+"/v1",body),info=raw.getJSONObject("common_list_info");JSONArray data=raw.optJSONArray("data_list"),items=new JSONArray();
  if(data!=null)for(int i=0;i<data.length();i++){JSONObject comment=data.getJSONObject(i).getJSONObject("comment"),common=comment.getJSONObject("common"),expand=comment.getJSONObject("expand");if(!belongsToParagraph(common,expand,book,chapter,pid))continue;
   JSONObject user=common.getJSONObject("user_info").getJSONObject("base_info"),content=common.getJSONObject("content"),stat=comment.optJSONObject("stat");JSONArray images=new JSONArray();JSONObject container=content.optJSONObject("image_data_list");JSONArray list=container==null?null:container.optJSONArray("image_data");if(list!=null)for(int j=0;j<list.length();j++){JSONObject image=list.getJSONObject(j);String url=secure(image.optString("web_uri"));if(url.startsWith("https://"))images.put(new JSONObject().put("url",url).put("width",image.optInt("width")).put("height",image.optInt("height")));}
   items.put(new JSONObject().put("id",comment.getString("comment_id")).put("name",user.optString("user_name","读者")).put("avatar",secure(user.optString("user_avatar"))).put("text",content.optString("text")).put("images",images).put("likes",stat==null?0:stat.optLong("digg_count")).put("create_timestamp",common.optLong("create_timestamp",0)));
  }
  if(data!=null&&data.length()>0&&items.length()==0)throw new IOException("无法确认段评与正文对应关系");String next=info.optString("cursor");boolean more=info.optBoolean("has_more")&&!next.isEmpty()&&!next.equals(cursor);JSONObject page=new JSONObject().put("schema",3).put("items",items).put("cursor",next).put("more",more).put("total",info.optLong("total"));cache.put(key("page",book,chapter,version,para,cursor),page);return page;
 }
}
