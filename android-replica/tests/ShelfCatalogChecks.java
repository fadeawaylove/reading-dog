package com.example.yuejie;

import java.io.*;
import java.net.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import com.sun.net.httpserver.HttpServer;
import org.json.*;

public final class ShelfCatalogChecks {
 public static void main(String[] args)throws Exception{
  File cache=Files.createTempDirectory("shelf-check").toFile();
  HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
  ExecutorService pool=Executors.newCachedThreadPool();
  CountDownLatch slow=new CountDownLatch(2),release=new CountDownLatch(1);
  server.setExecutor(pool);
  server.createContext("/",x->{
   String id=x.getRequestURI().getPath().substring(1);
   try{
    if(id.equals("1")||id.equals("2")){slow.countDown();release.await(12,TimeUnit.SECONDS);}
    JSONObject response=new JSONObject().put("book_id",id.equals("9")?"1":id)
      .put("items",new JSONArray().put(new JSONObject().put("title","尾章"+id)));
    byte[] bytes=response.toString().getBytes("UTF-8");
    x.sendResponseHeaders(200,bytes.length);
    x.getResponseBody().write(bytes);
   }catch(InterruptedException e){Thread.currentThread().interrupt();}
   finally{x.close();}
  });
  server.start();
  try(ShelfCatalogs catalogs=new ShelfCatalogs()){
   String base="http://127.0.0.1:"+server.getAddress().getPort()+"/";
   Set<String> saved=Collections.synchronizedSet(new HashSet<>());
   List<Future<?>> tasks=new ArrayList<>();
   for(int i=1;i<=9;i++){
    if(i==3&&!slow.await(3,TimeUnit.SECONDS))throw new AssertionError("slow transfers never started");
    String id=""+i;
    tasks.add(catalogs.submit(()->{
     catalogs.download(cache,id,(HttpURLConnection)new URL(base+id).openConnection(),items->{
      if(!items.getJSONObject(0).getString("title").equals("尾章"+id))throw new AssertionError();
      return saved.add(id);
     });
     return null;
    }));
   }
   for(int i=2;i<8;i++)tasks.get(i).get(3,TimeUnit.SECONDS);
   try{tasks.get(8).get(2,TimeUnit.SECONDS);throw new AssertionError("wrong book accepted");}
   catch(ExecutionException e){if(!(e.getCause() instanceof IOException))throw e;}
   if(saved.size()!=6||saved.contains("1")||saved.contains("2"))throw new AssertionError(saved);
   release.countDown();
   for(int i=0;i<2;i++)tasks.get(i).get(2,TimeUnit.SECONDS);
   if(saved.size()!=8||cache.list().length!=0)throw new AssertionError("missing updates or temp leak");
   System.out.println("PASS six saved before first two, wrong book rejected, cache clean");
  }finally{release.countDown();server.stop(0);pool.shutdownNow();cache.delete();}
 }
}
