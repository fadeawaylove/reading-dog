package com.example.yuejie;
import java.util.*;import java.util.concurrent.*;
public final class LaneChecks {
 static void cancellationChecks()throws Exception{
  ShelfTasks registry=new ShelfTasks();
  String id=UUID.randomUUID().toString();
  var first=registry.get(id);
  var other=registry.get(UUID.randomUUID().toString());
  var survivor=other.start(()->new CompletableFuture<String>());
  try(var server=new java.net.ServerSocket(0,4,java.net.InetAddress.getByName("127.0.0.1"))){
   server.setSoTimeout(4000);
   String url="http://127.0.0.1:"+server.getLocalPort()+"/";
   var a=ShelfBatch.fetch("1",url+"summary",12,org.json.JSONObject::new,first);
   var b=ShelfBatch.fetch("2",url+"directory",25,org.json.JSONObject::new,first);
   try(var one=server.accept();var two=server.accept()){
    for(var socket:List.of(one,two)){
     socket.setSoTimeout(3000);
     var reader=new java.io.BufferedReader(new java.io.InputStreamReader(socket.getInputStream()));
     while(!reader.readLine().isEmpty()){}
    }
    registry.get(id).cancel();
    for(var socket:List.of(one,two)){
     try{if(socket.getInputStream().read()!=-1)throw new AssertionError("upstream still connected");}
     catch(java.net.SocketException reset){}
    }
   }
   if(!a.isCompletedExceptionally()||!b.isCompletedExceptionally()||!first.idle())throw new AssertionError();
   try{ShelfBatch.fetch("3",url+"late",12,org.json.JSONObject::new,registry.get(id));throw new AssertionError();}
   catch(CancellationException expected){}
   registry.get(id).cancel();
   if(!survivor.complete("ok")||!other.idle())throw new AssertionError("other round interrupted");
   System.out.println("PASS two real upstream sockets closed, late requests refused, other round unaffected");
  }
 }
 static void catalogChecks()throws Exception{
  com.sun.net.httpserver.HttpServer upstream=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
  ExecutorService pool=Executors.newCachedThreadPool();
  CountDownLatch started=new CountDownLatch(8),release=new CountDownLatch(1);
  upstream.setExecutor(pool);
  upstream.createContext("/",exchange->{
   String id=exchange.getRequestURI().getPath().substring(1);
   started.countDown();
   try{
    if(Integer.parseInt(id)<=2)release.await(10,TimeUnit.SECONDS);
    byte[] body=new org.json.JSONObject().put("book_id",id).toString().getBytes("UTF-8");
    exchange.sendResponseHeaders(200,body.length);
    exchange.getResponseBody().write(body);
   }catch(InterruptedException e){Thread.currentThread().interrupt();}
   finally{exchange.close();}
  });
  upstream.start();
  try{
   Map<String,CompletableFuture<org.json.JSONObject>> jobs=new HashMap<>();
   for(int i=1;i<=8;i++){
    String id=""+i;
    jobs.put(id,ShelfBatch.fetch(id,"http://127.0.0.1:"+upstream.getAddress().getPort()+"/"+id,12,org.json.JSONObject::new));
   }
   if(!started.await(4,TimeUnit.SECONDS))throw new AssertionError("network requests queued");
   for(int i=3;i<=8;i++)if(!jobs.get(""+i).get(2,TimeUnit.SECONDS).getString("book_id").equals(""+i))throw new AssertionError();
   if(jobs.get("1").isDone()||jobs.get("2").isDone())throw new AssertionError("waited for slow responses");
   release.countDown();
   CompletableFuture.allOf(jobs.values().toArray(new CompletableFuture<?>[0])).get(2,TimeUnit.SECONDS);
   System.out.println("PASS eight HTTP requests active, six parsed before two slow responses");
  }finally{release.countDown();upstream.stop(0);pool.shutdownNow();}
 }
 public static void main(String[] args)throws Exception{org.json.JSONObject books=new org.json.JSONObject();
  Map<String,CompletableFuture<org.json.JSONObject>> pending=new ConcurrentHashMap<>();
  CountDownLatch started=new CountDownLatch(24);
  for(int i=1;i<=24;i++)books.put(""+i,i==1);
  CompletableFuture<org.json.JSONObject> results=CompletableFuture.supplyAsync(()->{
   try{return ShelfBatch.check(books,id->{
   CompletableFuture<org.json.JSONObject> job=new CompletableFuture<>();pending.put(id,job);started.countDown();return job;
   });}catch(java.io.IOException e){throw new CompletionException(e);}
  });
  if(!started.await(3,TimeUnit.SECONDS))throw new AssertionError("waited before starting all checks");
  pending.forEach((id,job)->{if(id.equals("3"))job.completeExceptionally(new RuntimeException());
    else job.complete(new org.json.JSONObject().put("book_id",id).put("abstract","details").put("chapter_count",10));});
  org.json.JSONObject out=results.get(2,TimeUnit.SECONDS);
  if(out.length()!=23||out.has("3")||out.getJSONObject("2").has("abstract")||!out.getJSONObject("1").has("abstract"))throw new AssertionError(out);
  System.out.println("Shelf fanout OK: 24 started before any response, partial failure isolated");
  CompletableFuture<org.json.JSONObject> slowBook=new CompletableFuture<>();
  BlockingQueue<String> delivered=new LinkedBlockingQueue<>();
  CompletableFuture<Void> stream=CompletableFuture.runAsync(()->{
   try{ShelfBatch.deliver(books,id->id.equals("1")?slowBook:
     CompletableFuture.completedFuture(new org.json.JSONObject().put("book_id",id)),
     item->delivered.add(item.getString("book_id")));
   }catch(java.io.IOException e){throw new CompletionException(e);}
  });
  Set<String> fast=new HashSet<>();
  for(int i=0;i<23;i++)fast.add(delivered.poll(1,TimeUnit.SECONDS));
  if(fast.size()!=23||fast.contains(null)||fast.contains("1")||stream.isDone())throw new AssertionError("blocked on first book");
  slowBook.completeExceptionally(new java.io.IOException());
  stream.get(1,TimeUnit.SECONDS);
  if(!delivered.isEmpty())throw new AssertionError("failed book emitted");
  System.out.println("PASS 23 shelf updates delivered before slow failure");
  catalogChecks();
  cancellationChecks();
  RequestLanes lanes=new RequestLanes();ExecutorService threads=Executors.newFixedThreadPool(4);List<String> order=Collections.synchronizedList(new ArrayList<>());
  try(RequestLanes.Lease slow=lanes.enter(true,2)){
   Future<?> body=threads.submit(()->{try(RequestLanes.Lease ignored=lanes.enter(false,0)){order.add("body");}catch(Exception e){throw new RuntimeException(e);}});body.get(1,TimeUnit.SECONDS);
   CountDownLatch queued=new CountDownLatch(2);
   Future<?> nearby=threads.submit(()->{queued.countDown();try(RequestLanes.Lease ignored=lanes.enter(true,2)){order.add("nearby");}catch(Exception e){throw new RuntimeException(e);}});
   Future<?> user=threads.submit(()->{queued.countDown();try(RequestLanes.Lease ignored=lanes.enter(true,0)){order.add("user");}catch(Exception e){throw new RuntimeException(e);}});
   if(!queued.await(1,TimeUnit.SECONDS))throw new AssertionError("workers not queued");
   long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(1);for(;;){lanes.comments.lock.lock();int size;try{size=lanes.comments.waiting.size();}finally{lanes.comments.lock.unlock();}if(size==2)break;if(System.nanoTime()>until)throw new AssertionError("lane queue did not fill");Thread.yield();}
   slow.close();user.get(1,TimeUnit.SECONDS);nearby.get(1,TimeUnit.SECONDS);
   if(!order.equals(Arrays.asList("body","user","nearby")))throw new AssertionError(order);
  }finally{threads.shutdownNow();}
  System.out.println("PASS body proceeds during slow comment; user overtakes queued lookahead");
  java.nio.file.Path folder=java.nio.file.Files.createTempDirectory("comment-lane-profiles-");ExecutorService bootstrap=Executors.newFixedThreadPool(2);CountDownLatch registering=new CountDownLatch(1),release=new CountDownLatch(1);
  try{
   NovelApi commentApi=new NovelApi(new BackendContext(folder.resolve("comments"),java.nio.file.Path.of("backend/assets")),new LocalLibrary(),(url,headers,body)->{registering.countDown();if(!release.await(3,TimeUnit.SECONDS))throw new AssertionError("registration timeout");return "{\"install_id_str\":\"10001\",\"device_id_str\":\"10002\"}";});
   NovelApi bodyApi=new NovelApi(new BackendContext(folder.resolve("reading"),java.nio.file.Path.of("backend/assets")),new LocalLibrary(),(url,headers,body)->"{\"install_id_str\":\"20001\",\"device_id_str\":\"20002\"}");
   Future<?> slowProfile=bootstrap.submit(()->{try{commentApi.profile("content");}catch(Exception e){throw new RuntimeException(e);}});if(!registering.await(1,TimeUnit.SECONDS))throw new AssertionError("comment bootstrap did not start");
   Future<?> bodyProfile=bootstrap.submit(()->{try{bodyApi.profile("content");}catch(Exception e){throw new RuntimeException(e);}});bodyProfile.get(1,TimeUnit.SECONDS);release.countDown();slowProfile.get(1,TimeUnit.SECONDS);
   System.out.println("PASS slow comment identity registration does not block reading identity");
  }finally{release.countDown();bootstrap.shutdownNow();}
 }
}
