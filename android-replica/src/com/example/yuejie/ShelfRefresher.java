package com.example.yuejie;

import android.content.SharedPreferences;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

final class ShelfRefresher implements AutoCloseable {
 interface Batch {Source check(List<Book> books,boolean force)throws Exception;}
 interface Source {boolean refresh(Book book)throws Exception;}
 interface Listener {void changed(String id);void complete(int updated,int failed);}
 final LocalLibrary library;
 final Batch batch;
 final ExecutorService worker=Executors.newSingleThreadExecutor();
 // Only large directory downloads and local writes use these workers.
 final ExecutorService catalogs=Executors.newFixedThreadPool(2);
 volatile boolean closed;
 boolean running;

 ShelfRefresher(LocalLibrary library,Batch batch){this.library=library;this.batch=batch;}
 ShelfRefresher(LocalLibrary library){
  this.library=library;
  batch=this::check;
 }
 Source check(List<Book> books,boolean force)throws Exception{
  SharedPreferences details=library.context.getSharedPreferences("shelf_details",0);
  Map<String,Long> initial=new HashMap<>();
  JSONObject request=new JSONObject();
  long now=System.currentTimeMillis();
  for(Book book:books){
   initial.put(book.id,library.checkedAt(book.id));
   long last=details.getLong(book.id,0);
   request.put(book.id,force||last<=0||last>now||now-last>=ShelfPolicy.DAY);
  }
  JSONObject results=BackendClient.request(library.context,"/api/v1/shelf/check",new JSONObject().put("books",request)).getJSONObject("books");
  return book->{
   String id=book.id;
   JSONObject info=results.getJSONObject(id);
   if(!id.equals(info.getString("book_id")))throw new IOException();
   long checked=initial.get(id);
   if(library.checkedAt(id)!=checked)return false;
   JSONArray local=library.directory(id);
   JSONArray fresh=null;
   if(ShelfPolicy.needsDirectory(local,info)||checked==0){
    NovelApi.id(id);
    fresh=BackendClient.get(library.context,"/api/v1/books/"+id+"/directory?force=true").getJSONArray("items");
    if(fresh.length()==0)throw new IOException();
   }
   synchronized(library){
    Book current=library.book(id);
    if(closed||current==null||library.checkedAt(id)!=checked)return false;
    boolean changed=fresh!=null&&(local==null||!fresh.toString().equals(local.toString()));
    if(changed||checked==0)library.directory(id,fresh);
    else library.markChecked(id);
    if(request.getBoolean(id)){
     Book next=new Book(info);
     if(!next.title.isEmpty()&&current.raw.toString().equals(book.raw.toString())){
      if(!current.raw.toString().equals(info.toString()))library.updateBook(next);
      details.edit().putLong(id,now).apply();
      changed|=ShelfPolicy.visibleChange(current,next);
     }
    }
    return changed;
   }
  };
 }
 synchronized boolean refresh(boolean force,Listener listener){
  if(closed||running)return false;
  List<Book> work=new ArrayList<>();
  long now=System.currentTimeMillis();
  for(Book b:library.books(true))if(force||ShelfPolicy.due(b,library.checkedAt(b.id),now))work.add(b);
  if(work.isEmpty())return false;
  running=true;
  worker.execute(()->run(work,force,listener));
  return true;
 }
 void run(List<Book> work,boolean force,Listener listener){
  int updated=0;
  try{
   Source source=batch.check(work,force);
   CompletionService<Boolean> queue=new ExecutorCompletionService<>(catalogs);
   for(Book book:work)queue.submit(()->{
    if(closed||!library.contains(book.id))return false;
    if(source.refresh(book)&&!closed)NovelApi.MAIN.post(()->{if(!closed)listener.changed(book.id);});
    return true;
   });
   for(int i=0;i<work.size();i++){
    try{queue.take().get();updated++;}catch(ExecutionException ignored){}
   }
  }catch(Exception ignored){
   // A failed batch leaves the last successful check time untouched.
  }finally{
   final int ok=updated;
   synchronized(this){running=false;}
   if(!closed)NovelApi.MAIN.post(()->{if(!closed)listener.complete(ok,work.size()-ok);});
  }
 }
 public synchronized void close(){closed=true;worker.shutdownNow();catalogs.shutdownNow();}
}
