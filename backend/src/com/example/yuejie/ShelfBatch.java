package com.example.yuejie;

import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;
import java.util.zip.GZIPInputStream;
import org.json.*;

final class ShelfBatch {
  private static final HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(6)).build();
  // Start network I/O asynchronously. Bound parsing on the small server heap.
  private static final ExecutorService parsers=Executors.newFixedThreadPool(2,r->{
    Thread t=new Thread(r,"shelf-parser");t.setDaemon(true);return t;
  });
  static CompletableFuture<JSONObject> fetch(NovelApi api,String id){
    return fetch(api,id,new ShelfTasks.Scope());
  }
  static CompletableFuture<JSONObject> fetch(NovelApi api,String id,ShelfTasks.Scope scope){
    return fetch(id,"https://fanqienovel.com/page/"+id,12,html->api.parseDetail(id,html).raw,scope);
  }
  static CompletableFuture<JSONObject> directory(NovelApi api,String id,ShelfTasks.Scope scope){
    return fetch(id,NovelApi.directoryUrl(id),25,json->new JSONObject().put("book_id",id).put("items",api.parseDirectory(id,json,scope)),scope);
  }
  interface Parser {JSONObject parse(String text)throws Exception;}
  static CompletableFuture<JSONObject> fetch(String id,String url,int seconds,Parser parser){
    return fetch(id,url,seconds,parser,new ShelfTasks.Scope());
  }
  static CompletableFuture<JSONObject> fetch(String id,String url,int seconds,Parser parser,ShelfTasks.Scope scope){
    HttpRequest.Builder request=HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(seconds));
    NovelApi.webHeaders(id).forEach(request::setHeader);
    request.setHeader("Accept-Encoding","gzip");
    var transfer=scope.start(()->client.sendAsync(request.build(),HttpResponse.BodyHandlers.ofByteArray()));
    var parsed=scope.start(()->transfer.thenApplyAsync(response->{
      scope.check();
      if(response.statusCode()!=200)throw new IllegalStateException();
      try(InputStream raw=new ByteArrayInputStream(response.body());
          InputStream in="gzip".equalsIgnoreCase(response.headers().firstValue("Content-Encoding").orElse(""))?new GZIPInputStream(raw):raw){
        String text=new String(in.readAllBytes(),StandardCharsets.UTF_8);
        scope.check();
        JSONObject result=parser.parse(text);
        scope.check();
        return result;
      }catch(Exception e){throw new CompletionException(e);}
    },parsers));
    parsed.whenComplete((value,error)->{if(parsed.isCancelled())transfer.cancel(true);});
    return parsed;
  }
  interface Sink {void send(JSONObject book)throws IOException;}

  static void validate(JSONObject books){
    for(String id:books.keySet()){
      NovelApi.id(id);
      books.getBoolean(id);
    }
  }

  static JSONObject check(JSONObject books,Function<String,CompletableFuture<JSONObject>> lookup)throws IOException{
    validate(books);
    JSONObject results=new JSONObject();
    deliver(books,lookup,book->results.put(book.getString("book_id"),book));
    return results;
  }

  // The exchange thread is the sole writer. Never block an HTTP client callback on a slow phone.
  static void deliver(JSONObject books,Function<String,CompletableFuture<JSONObject>> lookup,Sink sink)throws IOException{
    BlockingQueue<String> ready=new LinkedBlockingQueue<>();
    Map<String,CompletableFuture<JSONObject>> jobs=new HashMap<>();
    long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(14);
    for(String id:books.keySet()){
      try{
        CompletableFuture<JSONObject> job=lookup.apply(id);
        jobs.put(id,job);
        job.whenComplete((value,error)->ready.add(id));
      }catch(CancellationException stopped){break;}catch(RuntimeException ignored){}
    }
    try{
      while(!jobs.isEmpty()){
        String id=ready.poll(Math.max(0,deadline-System.nanoTime()),TimeUnit.NANOSECONDS);
        if(id==null)break;
        CompletableFuture<JSONObject> job=jobs.remove(id);
        if(job.isCompletedExceptionally())continue;
        JSONObject book=job.join();
        if(book==null||!id.equals(book.optString("book_id")))continue;
        sink.send(books.getBoolean(id)?book:new JSONObject(book,"book_id","chapter_count","last_chapter_title","creation_status"));
      }
    }catch(InterruptedException e){
      Thread.currentThread().interrupt();
      throw new InterruptedIOException();
    }finally{
      for(var job:jobs.values())job.cancel(true);
    }
  }
}
