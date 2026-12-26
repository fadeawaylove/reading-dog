package com.example.yuejie;

import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.security.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;
import org.json.*;

public final class Server {
  final ShelfTasks shelfTasks=new ShelfTasks();
  final byte[] token;
  final Path data;
  final String origin;
  final SyncStore sync;
  final BackendContext upstreamContext;
  final LocalLibrary upstreamLibrary;
  final NovelApi novel;
  final ParagraphCommentApi comments;
  Server()throws Exception{
    String secret=System.getenv("ACCESS_TOKEN");if(secret==null||secret.length()<32)throw new IllegalStateException("ACCESS_TOKEN required");token=secret.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    origin=System.getenv().getOrDefault("PUBLIC_ORIGIN","https://reader.fadeaway.ltd");
    data=Paths.get(System.getenv().getOrDefault("DATA_DIR","data"));Files.createDirectories(data);
    sync=new SyncStore(data.resolve("library.db"));
    upstreamContext=new BackendContext(data,Paths.get(System.getenv().getOrDefault("ASSETS_DIR","assets")));
    upstreamLibrary=new LocalLibrary();
    novel=new NovelApi(upstreamContext,upstreamLibrary);
    comments=new ParagraphCommentApi(upstreamContext,upstreamLibrary);
  }
  public static void main(String[] args)throws Exception{
    Server server=new Server();HttpServer http=HttpServer.create(new InetSocketAddress("0.0.0.0",Integer.parseInt(System.getenv().getOrDefault("PORT","3000"))),32);
    // Keep long-lived shelf streams off the workers serving reading and directory requests.
    ExecutorService streams=new ThreadPoolExecutor(0,8,30,TimeUnit.SECONDS,new SynchronousQueue<>());
    http.createContext("/",x->{
      if(!x.getRequestURI().getPath().equals("/api/v1/shelf/stream")&&!x.getRequestURI().getPath().equals("/api/v1/comments/confirmed")){server.handle(x);return;}
      try{streams.execute(()->{try{server.handle(x);}catch(IOException ignored){x.close();}});}
      catch(RejectedExecutionException e){x.sendResponseHeaders(503,-1);x.close();}
    });http.setExecutor(new ThreadPoolExecutor(2,4,60,TimeUnit.SECONDS,new ArrayBlockingQueue<>(32),new ThreadPoolExecutor.CallerRunsPolicy()));http.start();
    ScheduledExecutorService backups=Executors.newSingleThreadScheduledExecutor();backups.scheduleWithFixedDelay(()->{try{Path folder=server.data.resolve("backups");Files.createDirectories(folder);Path file=folder.resolve("library-"+LocalDate.now(ZoneOffset.UTC)+".db");if(!Files.exists(file))server.sync.backup(file);try(var files=Files.list(folder)){List<Path> sorted=files.sorted(Comparator.reverseOrder()).toList();for(int i=7;i<sorted.size();i++)Files.deleteIfExists(sorted.get(i));}}catch(Exception e){System.err.println("backup failed: "+e.getClass().getSimpleName());}},60,86400,TimeUnit.SECONDS);
    Runtime.getRuntime().addShutdownHook(new Thread(()->{http.stop(3);streams.shutdownNow();backups.shutdown();try{server.sync.close();}catch(Exception ignored){}}));System.out.println("Reading Dog backend ready");
  }
  // Keep slow response sockets off the parsers and normal reading workers.
  private final ExecutorService catalogResponses=Executors.newCachedThreadPool(r->{
    Thread t=new Thread(r,"catalog-response");t.setDaemon(true);return t;
  });
  void handle(HttpExchange x)throws IOException{
    boolean deferred=false;
    String path=x.getRequestURI().getPath();
    try{
      if(path.equals("/health")&&x.getRequestMethod().equals("GET")){json(x,200,new JSONObject().put("status","ok"));return;}
      if(path.startsWith("/fonts/")){
        boolean head=x.getRequestMethod().equals("HEAD");if(!head&&!x.getRequestMethod().equals("GET")){json(x,405,new JSONObject().put("error","请求方法无效"));return;}
        Path file=FontFiles.resolve(data,path);if(file==null){json(x,404,new JSONObject().put("error","字体文件不存在"));return;}
        x.getResponseHeaders().set("Content-Type",path.endsWith(".ttf")?"font/ttf":"application/json; charset=utf-8");
        if(path.endsWith(".ttf"))x.getResponseHeaders().set("Content-Disposition","attachment; filename=\""+file.getFileName()+"\"");
        x.getResponseHeaders().set("X-Content-Type-Options","nosniff");x.getResponseHeaders().set("Cache-Control","no-cache");x.getResponseHeaders().set("Content-Length",Long.toString(Files.size(file)));x.sendResponseHeaders(200,head?-1:Files.size(file));if(!head)try(OutputStream out=x.getResponseBody()){Files.copy(file,out);}return;
      }
      if(path.startsWith("/install/")){
        boolean head=x.getRequestMethod().equals("HEAD");
        if(!head&&!x.getRequestMethod().equals("GET")){json(x,405,new JSONObject().put("error","请求方法无效"));return;}
        Path apk=InstallLinks.resolve(data,path);
        if(apk==null){json(x,404,new JSONObject().put("error","下载链接无效"));return;}
        x.getResponseHeaders().set("Content-Type","application/vnd.android.package-archive");
        x.getResponseHeaders().set("Content-Disposition","attachment; filename=\""+apk.getFileName()+"\"");
        x.getResponseHeaders().set("Cache-Control","private, no-store");
        x.getResponseHeaders().set("X-Content-Type-Options","nosniff");
        x.getResponseHeaders().set("Content-Length",Long.toString(Files.size(apk)));
        x.sendResponseHeaders(200,head?-1:Files.size(apk));
        if(!head)try(OutputStream out=x.getResponseBody()){Files.copy(apk,out);}return;
      }
      String auth=x.getRequestHeaders().getFirst("Authorization");byte[] supplied=(auth!=null&&auth.startsWith("Bearer ")?auth.substring(7):"").getBytes(java.nio.charset.StandardCharsets.UTF_8);
      if(!MessageDigest.isEqual(token,supplied)){json(x,401,new JSONObject().put("error","需要有效的应用凭据"));return;}
      if(x.getRequestMethod().equals("GET")){
        Matcher catalog=Pattern.compile("^/api/v1/shelf/directory/([0-9]+)$").matcher(path);
        if(catalog.matches()){
          ShelfTasks.Scope scope=shelfTasks.get(x.getRequestHeaders().getFirst("X-Shelf-Round"));
          if(scope.cancelled()){json(x,409,new JSONObject().put("error","刷新已取消"));return;}
          ShelfBatch.directory(novel,catalog.group(1),scope).whenCompleteAsync((result,error)->{
            try{
              if(scope.cancelled())json(x,409,new JSONObject().put("error","刷新已取消"));
              else if(error==null)json(x,200,result);
              else json(x,502,new JSONObject().put("error","目录加载失败"));
            }catch(IOException disconnected){
              // The phone disconnected before delivery.
            }finally{x.close();}
          },catalogResponses);
          deferred=true;
          return;
        }
        if(path.equals("/api/v1/search")){Map<String,String> q=query(x.getRequestURI().getRawQuery());String keyword=q.getOrDefault("keyword","").trim();int offset=Integer.parseInt(q.getOrDefault("offset","0"));NovelApi.SearchPage page=novel.search(keyword,offset,q.getOrDefault("search_id",""),q.getOrDefault("passback","0"));JSONArray books=new JSONArray();for(Book b:page.books)books.put(publicJson(b.raw));json(x,200,new JSONObject().put("books",books).put("more",page.more).put("next",page.next).put("search_id",page.searchId).put("passback",page.passback));return;}
        Matcher detail=Pattern.compile("^/api/v1/books/([0-9]+)$").matcher(path);if(detail.matches()){json(x,200,publicJson(novel.detail(detail.group(1)).raw));return;}
        Matcher directory=Pattern.compile("^/api/v1/books/([0-9]+)/directory$").matcher(path);if(directory.matches()){Map<String,String> q=query(x.getRequestURI().getRawQuery());json(x,200,new JSONObject().put("items",novel.directory(directory.group(1),"true".equals(q.get("force")))));return;}
        Matcher versions=Pattern.compile("^/api/v1/books/([0-9]+)/versions$").matcher(path);
        if(versions.matches()){json(x,200,comments.versions(versions.group(1),false));return;}
        Matcher chapter=Pattern.compile("^/api/v1/books/([0-9]+)/chapters/([0-9]+)$").matcher(path);if(chapter.matches()){String book=chapter.group(1),id=chapter.group(2);
          boolean entry="true".equals(query(x.getRequestURI().getRawQuery()).get("entry"));
          json(x,200,publicJson(entry?comments.entry(novel,book,id):novel.chapter(book,id)));return;}
        if(path.equals("/api/v1/media")){Map<String,String> q=query(x.getRequestURI().getRawQuery());sendMedia(x,q.get("url"));return;}
        if(path.equals("/api/v1/time")){json(x,200,new JSONObject().put("server_time",System.currentTimeMillis()));return;}
        if(path.equals("/api/v1/updates/latest")){Path latest=data.resolve("releases/latest.json");if(!Files.isRegularFile(latest)){json(x,404,new JSONObject().put("error","暂未发布安装包"));return;}json(x,200,new JSONObject(Files.readString(latest)));return;}
        if(path.startsWith("/releases/")){if(!path.matches("/releases/[0-9]+(?:\\.[0-9]+){0,3}/(?:reading-dog-[0-9]+(?:\\.[0-9]+){0,3}\\.apk|SHA256SUMS\\.txt)"))throw new IllegalArgumentException("下载地址无效");Path f=data.resolve(path.substring(1));if(!Files.isRegularFile(f)){json(x,404,new JSONObject().put("error","文件不存在"));return;}x.getResponseHeaders().set("Content-Type",path.endsWith(".apk")?"application/vnd.android.package-archive":"text/plain; charset=utf-8");x.getResponseHeaders().set("Cache-Control","private, max-age=31536000, immutable");x.sendResponseHeaders(200,Files.size(f));try(OutputStream out=x.getResponseBody()){Files.copy(f,out);}return;}
        json(x,404,new JSONObject().put("error","接口不存在"));return;
      }
      if(!x.getRequestMethod().equals("POST")){json(x,405,new JSONObject().put("error","请求方法无效"));return;}
      JSONObject body=new JSONObject(new String(readLimited(x.getRequestBody(),2*1024*1024),java.nio.charset.StandardCharsets.UTF_8));
      if(path.equals("/api/v1/shelf/cancel")){
        shelfTasks.get(body.getString("round")).cancel();
        json(x,200,new JSONObject().put("cancelled",true));return;
      }
      if(path.equals("/api/v1/shelf/stream")){
        ShelfTasks.Scope scope=shelfTasks.get(x.getRequestHeaders().getFirst("X-Shelf-Round"));
        if(scope.cancelled()){json(x,409,new JSONObject().put("error","刷新已取消"));return;}
        JSONObject books=body.getJSONObject("books");
        ShelfBatch.validate(books);
        x.getResponseHeaders().set("Content-Type","application/x-ndjson; charset=utf-8");
        x.getResponseHeaders().set("Cache-Control","no-store");
        x.sendResponseHeaders(200,0);
        try(OutputStream out=x.getResponseBody()){
          ShelfBatch.deliver(books,id->ShelfBatch.fetch(novel,id,scope),book->{
            if(scope.cancelled())throw new IOException("刷新已取消");
            JSONObject safe;
            try{safe=publicJson(book);}catch(Exception malformed){return;}
            out.write((safe.toString()+"\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
            out.flush();
          });
        }catch(IOException disconnected){return;}
        return;
      }
      if(path.equals("/api/v1/shelf/check")){
        JSONObject books=ShelfBatch.check(body.getJSONObject("books"),id->ShelfBatch.fetch(novel,id));
        json(x,200,new JSONObject().put("books",publicJson(books)));return;
      }
      if(path.equals("/api/v1/sync")){json(x,200,sync.exchange(body));return;}
      if(path.equals("/api/v1/chapters/revision")){
        json(x,200,publicJson(comments.revision(body.getString("book"),body.getString("chapter"),body.optBoolean("manual"))));return;
      }
      if(path.equals("/api/v1/comments/metadata")){json(x,200,comments.entryMetadata(body.getString("book"),body.getString("chapter")));return;}
      if(path.equals("/api/v1/comments/confirmed")){
        if(body.optBoolean("stream")){
          String book=body.getString("book"),chapter=body.getString("chapter"),version=body.getString("version");
          x.getResponseHeaders().set("Content-Type","application/x-ndjson; charset=utf-8");
          x.getResponseHeaders().set("Cache-Control","no-store");
          x.sendResponseHeaders(200,0);
          try(OutputStream out=x.getResponseBody()){
            boolean sliding=body.has("idle_ms");
            int limit=sliding?body.getInt("idle_ms"):body.optInt("budget_ms",4750);
            comments.stream(book,chapter,version,body.optInt("offset"),limit,sliding,stats->{
              JSONObject record=stats.response(true).put("version",version).put("chapter",chapter);
              out.write((record.toString()+"\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
              out.flush();
            });
          }catch(Exception stopped){
            if(stopped instanceof InterruptedException)Thread.currentThread().interrupt();
            // EOF without a final record is an incomplete result, never an empty chapter.
          }
          return;
        }
        var stats=comments.confirmed(body.getString("book"),body.getString("chapter"),body.getString("version"));
        x.getResponseHeaders().set("X-Stats-Cache",stats.status());
        json(x,200,stats.response(true));return;
      }
      if(path.equals("/api/v1/comments/stats")){
        var stats=comments.verifiedStats(body.getString("book"),body.getString("chapter"),body.getString("version"));
        x.getResponseHeaders().set("X-Stats-Cache",stats.status());
        json(x,200,stats.response(body.optBoolean("include_verification")));return;
      }
      if(path.equals("/api/v1/comments/page")){json(x,200,publicJson(comments.comments(body.getString("book"),body.getString("chapter"),body.getString("version"),body.getString("paragraph"),body.optString("cursor"),body.getString("expected"))));return;}
      if(path.matches("^/api/v1/books/[0-9]+/page-metadata$")){json(x,200,new JSONObject().put("items",novel.pageMetadata(body.getString("book"),body.getJSONArray("directory"))));return;}
      json(x,404,new JSONObject().put("error","接口不存在"));
    }catch(CancellationException e){json(x,409,new JSONObject().put("error","刷新已取消"));}
    catch(IllegalArgumentException|JSONException e){json(x,400,new JSONObject().put("error","请求参数无效"));}
    catch(Exception e){System.err.println("request failed "+(path.startsWith("/install/")?"/install/[redacted]":path)+" "+e.getClass().getSimpleName());json(x,502,new JSONObject().put("error",e instanceof IOException&&e.getMessage()!=null&&!e.getMessage().contains("http")?e.getMessage():"服务暂不可用，请稍后重试"));}
    finally{if(!deferred)x.close();}
  }
  static Map<String,String> query(String raw){Map<String,String> out=new HashMap<>();if(raw!=null)for(String part:raw.split("&")){String[] p=part.split("=",2);out.put(URLDecoder.decode(p[0],java.nio.charset.StandardCharsets.UTF_8),p.length>1?URLDecoder.decode(p[1],java.nio.charset.StandardCharsets.UTF_8):"");}return out;}
  JSONObject publicJson(JSONObject value)throws Exception{return rewriteMedia(new JSONObject(value.toString()));}
  JSONObject rewriteMedia(JSONObject value)throws Exception{for(String key:new ArrayList<>(value.keySet())){Object v=value.get(key);if(v instanceof JSONObject)rewriteMedia((JSONObject)v);else if(v instanceof JSONArray){JSONArray a=(JSONArray)v;for(int i=0;i<a.length();i++)if(a.get(i) instanceof JSONObject)rewriteMedia(a.getJSONObject(i));}else if(v instanceof String&&(key.equals("url")||key.equals("thumb_url")||key.equals("cover_url")||key.equals("avatar"))){String s=(String)v;if(s.startsWith("http://")||s.startsWith("https://"))value.put(key,mediaUrl(s));}}return value;}
  String mediaUrl(String upstream)throws Exception{return origin+"/api/v1/media?url="+URLEncoder.encode(upstream,java.nio.charset.StandardCharsets.UTF_8);}
  void sendMedia(HttpExchange x,String address)throws Exception{if(address==null||address.isEmpty())throw new IllegalArgumentException("图片地址无效");byte[] bytes=UpstreamImages.read(address);x.getResponseHeaders().set("Content-Type","application/octet-stream");x.getResponseHeaders().set("Cache-Control","private, max-age=86400");x.getResponseHeaders().set("X-Content-Type-Options","nosniff");x.sendResponseHeaders(200,bytes.length);try(OutputStream out=x.getResponseBody()){out.write(bytes);}}
  static byte[] readLimited(InputStream in,int max)throws IOException{ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] b=new byte[8192];int n;while((n=in.read(b))!=-1){if(out.size()+n>max)throw new IOException("响应数据过大");out.write(b,0,n);}return out.toByteArray();}
  void json(HttpExchange x,int status,JSONObject value)throws IOException{byte[] b=value.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);x.getResponseHeaders().set("Content-Type","application/json; charset=utf-8");x.getResponseHeaders().set("Cache-Control","no-store");x.getResponseHeaders().set("X-Content-Type-Options","nosniff");x.sendResponseHeaders(status,b.length);try(OutputStream out=x.getResponseBody()){out.write(b);}}
  static boolean mediaHost(String h){return h!=null&&(h.endsWith(".byteimg.com")||h.endsWith(".pstatp.com")||h.endsWith(".toutiaoimg.com")||h.endsWith(".snssdk.com")||h.endsWith(".fqnovelpic.com")||h.endsWith(".fqnovel.com")||h.endsWith(".douyinpic.com")||h.endsWith(".ibytedtos.com"));}
}
