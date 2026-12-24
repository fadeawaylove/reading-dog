package com.example.yuejie;
import java.util.*;import java.util.concurrent.*;
public final class LaneChecks {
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
