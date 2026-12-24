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
  // Start all requests asynchronously. Limit only HTML parsing on the small server heap.
  private static final ExecutorService parsers=Executors.newFixedThreadPool(2,r->{
    Thread t=new Thread(r,"shelf-parser");t.setDaemon(true);return t;
  });
  static CompletableFuture<JSONObject> fetch(NovelApi api,String id){
    HttpRequest.Builder request=HttpRequest.newBuilder(URI.create("https://fanqienovel.com/page/"+id)).timeout(Duration.ofSeconds(12));
    NovelApi.webHeaders(id).forEach(request::setHeader);
    request.setHeader("Accept-Encoding","gzip");
    return client.sendAsync(request.build(),HttpResponse.BodyHandlers.ofByteArray()).thenApplyAsync(response->{
      if(response.statusCode()!=200)throw new IllegalStateException();
      try(InputStream raw=new ByteArrayInputStream(response.body());
          InputStream in="gzip".equalsIgnoreCase(response.headers().firstValue("Content-Encoding").orElse(""))?new GZIPInputStream(raw):raw){
        return api.parseDetail(id,new String(in.readAllBytes(),StandardCharsets.UTF_8)).raw;
      }catch(Exception e){throw new CompletionException(e);}
    },parsers);
  }
  static JSONObject check(JSONObject books,Function<String,CompletableFuture<JSONObject>> lookup){
    for(String id:books.keySet()){
      NovelApi.id(id);
      books.getBoolean(id);
    }
    Map<String,CompletableFuture<JSONObject>> jobs=new HashMap<>();
    for(String id:books.keySet()){
      try{jobs.put(id,lookup.apply(id));}catch(RuntimeException ignored){}
    }
    CompletableFuture.allOf(jobs.values().toArray(new CompletableFuture<?>[0]))
        .exceptionally(error->null).completeOnTimeout(null,14,TimeUnit.SECONDS).join();
    JSONObject results=new JSONObject();
    for(var job:jobs.entrySet()){
      String id=job.getKey();
      CompletableFuture<JSONObject> f=job.getValue();
      if(!f.isDone()||f.isCompletedExceptionally())continue;
      JSONObject book=f.join();
      if(book==null||!id.equals(book.optString("book_id")))continue;
      results.put(id,books.getBoolean(id)?book:new JSONObject(book,"book_id","chapter_count","last_chapter_title","creation_status"));
    }
    return results;
  }
}
