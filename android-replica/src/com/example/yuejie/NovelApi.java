package com.example.yuejie;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.io.InputStream;
import org.json.*;
import java.io.IOException;
import java.net.URLEncoder;
import java.util.*;
import java.util.concurrent.*;

/** All novel traffic goes through the self-hosted backend. No upstream URL or credential is used here. */
final class NovelApi {
 static final ExecutorService IO=Executors.newFixedThreadPool(4);
 static final Handler MAIN=new Handler(Looper.getMainLooper());
 interface Work<T>{T run()throws Exception;}
 interface Result<T>{void done(T value,String error);}
 static <T> void async(Work<T> w,Result<T> cb){async(IO,w,cb);}
 static <T> void async(Executor executor,Work<T> w,Result<T> cb){executor.execute(()->{try{T v=w.run();MAIN.post(()->cb.done(v,null));}catch(Exception e){Log.w("ReadingDogApi","request failed",e);String m=e.getMessage();MAIN.post(()->cb.done(null,m==null?"请求失败，请重试":m));}});}
 static final class EmptyResponse extends IOException{EmptyResponse(){super("服务返回空响应，请重试");}}
 interface Transport{String request(String url,Map<String,String> headers,JSONObject body)throws Exception;}
 interface ChapterFetcher{JSONObject fetch(String book,String chapter)throws Exception;}
 final Context context;final LocalLibrary store;
 ChapterFetcher chapterFetcher;
 byte[] sessionKey;String keyIdentity="";
 NovelApi(Context c,LocalLibrary s){context=c.getApplicationContext();store=s;}
 // Kept for test-source compatibility. Production code never calls a third-party transport.
 NovelApi(Context c,LocalLibrary s,Transport ignored){this(c,s);}
 JSONObject asset(String name)throws Exception{try(InputStream in=context.getAssets().open(name)){return new JSONObject(new String(ProtocolCrypto.read(in),"UTF-8"));}}
 static String http(String url,Map<String,String> headers,JSONObject body)throws Exception{throw new IOException("第三方请求已迁移到后端");}
 static String encode(String s)throws Exception{return URLEncoder.encode(s,"UTF-8").replace("+","%20");}
 static void id(String s){if(s==null||!s.matches("[0-9]+"))throw new IllegalArgumentException("书籍或章节标识不可用");}
 static final class SearchPage{final List<Book> books=new ArrayList<>();boolean more;int next;String searchId,passback;}
 SearchPage search(String keyword,int offset,String searchId)throws Exception{return search(keyword,offset,searchId,"0");}
 SearchPage search(String keyword,int offset,String searchId,String passback)throws Exception{
   JSONObject r=BackendClient.get(context,"/api/v1/search?keyword="+encode(keyword)+"&offset="+offset+"&search_id="+encode(searchId==null?"":searchId)+"&passback="+encode(passback==null?"0":passback));
   SearchPage p=new SearchPage();p.more=r.optBoolean("more");p.next=r.optInt("next",offset+20);p.searchId=r.optString("search_id");p.passback=r.optString("passback","0");JSONArray a=r.optJSONArray("books");for(int i=0;a!=null&&i<a.length();i++)p.books.add(new Book(a.getJSONObject(i)));return p;
 }
 Book detail(String book)throws Exception{id(book);Book b=new Book(BackendClient.get(context,"/api/v1/books/"+book));store.updateBook(b);return b;}
 JSONArray directory(String book,boolean force)throws Exception{id(book);JSONArray cached=store.directory(book);if(cached!=null&&!force)return cached;
   NetworkWork.readingRequests.incrementAndGet();
   try{
    JSONArray out=BackendClient.get(context,"/api/v1/books/"+book+"/directory?force="+force).getJSONArray("items");
    store.directory(book,out);return out;
   }finally{NetworkWork.readingRequests.decrementAndGet();}
 }
 JSONArray pageMetadata(String book,JSONArray directory)throws Exception{
   JSONObject body=new JSONObject().put("book",book).put("directory",directory);JSONArray out=BackendClient.request(context,"/api/v1/books/"+book+"/page-metadata",body).getJSONArray("items");return out;
 }
 static boolean metadataCovers(JSONArray metadata,JSONArray directory){if(metadata==null||directory==null)return false;Set<String> ids=new HashSet<>();for(int i=0;i<metadata.length();i++)ids.add(metadata.optJSONObject(i).optString("id"));for(int i=0;i<directory.length();i++)if(!ids.contains(directory.optJSONObject(i).optString("id")))return false;return true;}
 JSONObject chapter(String book,String chapter)throws Exception{return chapter(book,chapter,false);}
 JSONObject chapter(String book,String chapter,boolean force)throws Exception{return chapter(book,chapter,force,false);}
 // The reader and its prefetcher share this instance. Serialize only the same chapter,
 // including forced refreshes, and recheck disk after the earlier writer finishes.
 private static final class ChapterLock { int users; }
 private final Map<String,ChapterLock> loading=new HashMap<>();
 JSONObject chapter(String book,String chapter,boolean force,boolean entry)throws Exception{
   String key=book+":"+chapter;
   ChapterLock lock;
   synchronized(loading){
    lock=loading.get(key);
    if(lock==null){lock=new ChapterLock();loading.put(key,lock);}
    lock.users++;
   }
   try{
    synchronized(lock){return loadChapter(book,chapter,force,entry);}
   }finally{
    synchronized(loading){if(--lock.users==0)loading.remove(key);}
   }
 }
 private JSONObject loadChapter(String book,String chapter,boolean force,boolean entry)throws Exception{
   id(book);id(chapter);JSONObject cached=store.chapter(book,chapter);if(!force&&cached!=null&&!BodyImages.needsUpgrade(cached))return cached;
   JSONObject result=fetchChapter(book,chapter,entry);
   if(entry&&result.optBoolean("paragraph_mapping")&&!result.optString("item_version").isEmpty())
    result.put("entry_mapping_version",result.getString("item_version"));
   store.chapter(book,chapter,result);return result;
 }
 JSONObject fetchChapter(String book,String chapter)throws Exception{return fetchChapter(book,chapter,false);}
 JSONObject fetchChapter(String book,String chapter,boolean entry)throws Exception{
   id(book);id(chapter);
   NetworkWork.readingRequests.incrementAndGet();
   try{
    return chapterFetcher==null?BackendClient.get(context,"/api/v1/books/"+book+"/chapters/"+chapter+(entry?"?entry=true":"")):chapterFetcher.fetch(book,chapter);
   }finally{NetworkWork.readingRequests.decrementAndGet();}
 }
 // No direct upstream request remains. These methods exist only to make old test fixtures fail loudly if reused.
 JSONObject profile(String kind)throws Exception{throw new IOException("上游身份只允许在后端使用");}
 boolean refreshContentProfile(JSONObject ignored)throws Exception{throw new IOException("上游身份只允许在后端使用");}
}
