package com.example.yuejie;

import android.content.SharedPreferences;
import java.io.*;
import java.net.HttpURLConnection;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

final class ShelfRefresher implements AutoCloseable {
 interface Batch {void check(List<Book> books,boolean force,Submit submit)throws Exception;}
 interface Submit {void add(Book book,Source source);}
 interface Source {boolean refresh(Book book)throws Exception;}
 interface Listener {void changed(String id);void complete(int updated,int failed);}
 final LocalLibrary library;
 final Batch batch;
 interface Cancel {void send(String id)throws Exception;}
 final Cancel cancel;
 final ExecutorService worker=Executors.newSingleThreadExecutor();
 final ShelfCatalogs catalogs=new ShelfCatalogs();
 final ShelfRound.Connections connections=new ShelfRound.Connections();
 ShelfRound round;
 volatile boolean closed;
 boolean running;

 ShelfRefresher(LocalLibrary library,Batch batch){this(library,batch,id->{});}
 ShelfRefresher(LocalLibrary library,Batch batch,Cancel cancel){
  this.library=library;this.batch=batch;this.cancel=cancel;
 }
 ShelfRefresher(LocalLibrary library){
  this.library=library;
  batch=this::check;
  cancel=id->BackendClient.request(library.context,"/api/v1/shelf/cancel",new JSONObject().put("round",id));
 }
 void track(HttpURLConnection connection){
  connection.setRequestProperty("X-Shelf-Round",round.id);
  connections.add(connection);
 }
 void check(List<Book> books,boolean force,Submit submit)throws Exception{
  SharedPreferences details=library.context.getSharedPreferences("shelf_details",0);
  Map<String,Long> initial=new HashMap<>();
  JSONObject request=new JSONObject();
  long now=System.currentTimeMillis();
  for(Book book:books){
   if(closed)throw new CancellationException();
   initial.put(book.id,library.checkedAt(book.id));
   long last=details.getLong(book.id,0);
   request.put(book.id,force||last<=0||last>now||now-last>=ShelfPolicy.DAY);
  }
  HttpURLConnection con=BackendClient.open(library.context,BackendClient.ORIGIN+"/api/v1/shelf/stream");
  track(con);
  try{
   con.setRequestMethod("POST");
   con.setDoOutput(true);
   con.setRequestProperty("Accept-Encoding","identity");
   con.setRequestProperty("Content-Type","application/json; charset=utf-8");
   try(OutputStream out=con.getOutputStream()){
    out.write(new JSONObject().put("books",request).toString().getBytes("UTF-8"));
   }
   if(con.getResponseCode()!=200)throw new IOException("书架检查失败");
   try(InputStream input=con.getInputStream()){
    ShelfStream.read(input,books,(target,info)->{
     if(closed)throw new CancellationException();
     submit.add(target,book->apply(book,info,initial.get(book.id),request.getBoolean(book.id),details,now));
    });
   }
  }finally{connections.remove(con);con.disconnect();}
 }
 boolean apply(Book book,JSONObject info,long checked,boolean full,SharedPreferences details,long now)throws Exception{
   String id=book.id;
   if(closed||library.checkedAt(id)!=checked)return false;
   boolean download=checked==0||catalogs.parse(()->ShelfPolicy.needsDirectory(library.directory(id),info));
   if(closed||library.checkedAt(id)!=checked)return false;
   if(!download)return save(book,info,checked,full,details,now,null);
   NovelApi.id(id);
   HttpURLConnection connection=BackendClient.open(library.context,BackendClient.ORIGIN+"/api/v1/shelf/directory/"+id);
   track(connection);
   try{
    return catalogs.download(library.context.getCacheDir(),id,connection,
      items->save(book,info,checked,full,details,now,items));
   }finally{connections.remove(connection);}
 }
 boolean save(Book book,JSONObject info,long checked,boolean full,SharedPreferences details,long now,JSONArray fresh)throws Exception{
   String id=book.id;
   synchronized(library){
    Book current=library.book(id);
    if(closed||current==null||library.checkedAt(id)!=checked)return false;
    JSONArray local=fresh==null?null:library.directory(id);
    boolean changed=fresh!=null&&(local==null||!fresh.toString().equals(local.toString()));
    if(closed)return false;
    if(changed||checked==0)library.directory(id,fresh);
    else library.markChecked(id);
    if(full){
     Book next=new Book(info);
     if(!next.title.isEmpty()&&current.raw.toString().equals(book.raw.toString())){
      if(!current.raw.toString().equals(info.toString()))library.updateBook(next);
      details.edit().putLong(id,now).apply();
      changed|=ShelfPolicy.visibleChange(current,next);
     }
    }
    round.completed(id);
    return changed;
   }
 }
 synchronized boolean refresh(boolean force,Listener listener){
  return refresh(force,null,listener);
 }
 synchronized boolean refresh(boolean force,ShelfRound resume,Listener listener){
  if(closed||running)return false;
  List<Book> work=new ArrayList<>();
  long now=System.currentTimeMillis();
  List<String> ids=new ArrayList<>();
  for(Book b:library.books(true)){
   boolean needed=resume!=null?resume.needs(b.id):force||ShelfPolicy.due(b,library.checkedAt(b.id),now);
   if(!needed)continue;
   work.add(b);ids.add(b.id);
  }
  if(work.isEmpty())return false;
  round=new ShelfRound(force,ids);
  running=true;
  worker.execute(()->run(work,force,listener));
  return true;
 }
 void run(List<Book> work,boolean force,Listener listener){
  int updated=0;
  try{
   List<Future<?>> submitted=new ArrayList<>();
   try{
    batch.check(work,force,(book,source)->submitted.add(catalogs.submit(()->{
     if(closed)throw new CancellationException();
     boolean changed=library.contains(book.id)&&source.refresh(book);
     if(closed)throw new CancellationException();
     round.completed(book.id);
     if(changed)NovelApi.MAIN.post(()->{if(!closed)listener.changed(book.id);});
     return null;
    })));
   }catch(Exception interruptedStream){
    // Keep already submitted work. Only missing or failed books need another check.
   }
   // This wait is for the final summary only. Each task posts its own row immediately.
   for(Future<?> task:submitted){
    try{task.get();updated++;}catch(ExecutionException ignored){}
   }
  }catch(InterruptedException interrupted){
   Thread.currentThread().interrupt();
  }finally{
   final int ok=updated;
   synchronized(this){running=false;}
   if(!closed)NovelApi.MAIN.post(()->{if(!closed)listener.complete(ok,work.size()-ok);});
  }
 }
 synchronized ShelfRound pause(){
  ShelfRound unfinished=running?round:null;
  close();
  return unfinished;
 }
 public synchronized void close(){
  if(closed)return;
  closed=true;
  if(running&&round!=null){
   final String id=round.id;
   ShelfRound.Connections.notifyServer(()->{
    for(int attempt=0;attempt<2;attempt++){
     try{cancel.send(id);return;}catch(Exception unavailable){/* best effort, never block entry */}
    }
   });
  }
  worker.shutdownNow();catalogs.close();connections.close();
 }
}
