package com.example.yuejie;

import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.json.*;

// Compile with the real ShelfRefresher source and these host-only substitutes for Android storage/UI.
final class LocalLibrary {
 final List<Book> shelf=new ArrayList<>();
 android.content.Context context;
 List<Book> books(boolean recent){return new ArrayList<>(shelf);}
 boolean contains(String id){return book(id)!=null;}
 Book book(String id){for(Book b:shelf)if(b.id.equals(id))return b;return null;}
 final long lastCheck=System.currentTimeMillis();
 long checkedAt(String id){return lastCheck;}
 JSONArray directory(String id){throw new AssertionError();}
 void directory(String id,JSONArray data){throw new AssertionError();}
 void updateBook(Book book){throw new AssertionError();}
 void markChecked(String id){throw new AssertionError();}
}
final class NovelApi {
 static final NovelApi MAIN=new NovelApi();
 static void id(String id){}
 final Queue<Runnable> callbacks=new ConcurrentLinkedQueue<>();
 void post(Runnable task){callbacks.add(task);}
 void drain(){Runnable task;while((task=callbacks.poll())!=null)task.run();}
}
public final class ShelfPauseChecks {
 static void check(boolean value){if(!value)throw new AssertionError();}
 static class SocketProbe extends HttpURLConnection {
  final CountDownLatch disconnected=new CountDownLatch(1);
  SocketProbe()throws Exception{super(new URL("http://localhost/"));}
  public void disconnect(){disconnected.countDown();}
  public boolean usingProxy(){return false;}
  public void connect(){}
 }
 public static void main(String[] args)throws Exception{
  LocalLibrary library=new LocalLibrary();
  for(int i=1;i<=4;i++)library.shelf.add(new Book(new JSONObject().put("book_id",""+i)));
  CountDownLatch started=new CountDownLatch(2),stopped=new CountDownLatch(2);
  AtomicInteger callbacks=new AtomicInteger();
  ShelfRefresher.Listener listener=new ShelfRefresher.Listener(){
   public void changed(String id){callbacks.incrementAndGet();}
   public void complete(int updated,int failed){check(updated==2&&failed==0);callbacks.incrementAndGet();}
  };
  ShelfRefresher.Batch first=(books,force,submit)->{
   submit.add(books.get(0),book->true);
   submit.add(books.get(1),book->{throw new java.io.IOException();});
   submit.add(books.get(2),book->{started.countDown();try{new CountDownLatch(1).await();}finally{stopped.countDown();}return true;});
   started.countDown();
   try{new CountDownLatch(1).await();}finally{stopped.countDown();}
  };
  ShelfRound resume;
  AtomicInteger sends=new AtomicInteger();
  BlockingQueue<String> attempts=new LinkedBlockingQueue<>();
  try(ShelfRefresher service=new ShelfRefresher(library,first,id->{
   attempts.add(id);if(sends.incrementAndGet()==1)throw new java.io.IOException();
  })){
   SocketProbe stream=new SocketProbe(),directory=new SocketProbe(),finished=new SocketProbe();

   service.connections.add(finished);service.connections.remove(finished);
   check(service.refresh(true,listener));
   service.track(stream);service.track(directory);
   check(service.round.id.equals(stream.getRequestProperty("X-Shelf-Round")));
   check(service.round.id.equals(directory.getRequestProperty("X-Shelf-Round")));
   check(started.await(2,TimeUnit.SECONDS));
   long limit=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);
   while(NovelApi.MAIN.callbacks.isEmpty()&&System.nanoTime()<limit)Thread.sleep(5);
   check(!NovelApi.MAIN.callbacks.isEmpty());
   resume=service.pause();
   check(stopped.await(2,TimeUnit.SECONDS));
   check(resume.id.equals(attempts.poll(2,TimeUnit.SECONDS)));
   check(resume.id.equals(attempts.poll(2,TimeUnit.SECONDS)));
   check(stream.disconnected.await(2,TimeUnit.SECONDS)&&directory.disconnected.await(2,TimeUnit.SECONDS));
   check(finished.disconnected.getCount()==1);
   try{service.connections.add(finished);throw new AssertionError();}catch(CancellationException expected){}
   NovelApi.MAIN.drain();
   check(callbacks.get()==0&&resume.manual&&!resume.needs("1")&&resume.pending.size()==3);
  }
  library.shelf.remove(3);
  Set<String> checked=ConcurrentHashMap.newKeySet();
  try(ShelfRefresher next=new ShelfRefresher(library,(books,force,submit)->{
   check(force);for(Book b:books)submit.add(b,book->checked.add(book.id));
  })){
   check(next.refresh(resume.manual,resume,listener));
   check(!next.round.id.equals(resume.id));
   next.worker.submit(()->{}).get(3,TimeUnit.SECONDS);
   NovelApi.MAIN.drain();
   check(checked.equals(new HashSet<>(Arrays.asList("2","3")))&&callbacks.get()==3);
   check(!next.refresh(false,listener));
  }
  check(attempts.isEmpty()&&sends.get()==2);
  System.out.println("PASS round identity, cancel retry, stream and catalog cancellation, stale callbacks, retry, manual resume, removal and TTL");
 }
}
