package com.example.yuejie;

import java.io.*;
import java.net.HttpURLConnection;
import java.util.concurrent.*;
import org.json.*;

/** Network waits never occupy a parsing slot. Keep queued responses off the Java heap. */
final class ShelfCatalogs implements AutoCloseable {
 private final ExecutorService transfers=Executors.newCachedThreadPool();
 private final Semaphore parsing=new Semaphore(2,true);
 Future<?> submit(Callable<Void> work){return transfers.submit(work);}
 <T> T parse(Callable<T> work)throws Exception{
  parsing.acquire();
  try{return work.call();}finally{parsing.release();}
 }
 interface Apply {boolean save(JSONArray items)throws Exception;}
 boolean download(File cache,String id,HttpURLConnection connection,Apply apply)throws Exception{
  File file=null;
  try{
   if(connection.getResponseCode()!=200)throw new IOException("目录请求失败");
   file=File.createTempFile("shelf-", ".tmp",cache);
   try(InputStream in=connection.getInputStream();OutputStream out=new FileOutputStream(file)){
    byte[] buffer=new byte[16384];
    int total=0;
    for(int n;(n=in.read(buffer))!=-1;){
     if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
     if((total+=n)>16*1024*1024)throw new IOException("目录过大");
     out.write(buffer,0,n);
    }
   }
   final File response=file;
   return parse(()->{
    try(InputStream in=new FileInputStream(response)){
     byte[] data=new byte[(int)response.length()];
     new DataInputStream(in).readFully(data);
     JSONObject result=new JSONObject(new String(data,"UTF-8"));
     JSONArray items=result.getJSONArray("items");
     if(!id.equals(result.getString("book_id"))||items.length()==0)throw new IOException("目录不匹配");
     return apply.save(items);
    }
   });
  }finally{
   if(file!=null)file.delete();
   connection.disconnect();
  }
 }
 public void close(){transfers.shutdownNow();}
}
