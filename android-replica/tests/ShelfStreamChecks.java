package com.example.yuejie;

import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

public final class ShelfStreamChecks {
 public static void main(String[] args)throws Exception{
  List<Book> books=new ArrayList<>();
  for(String id:Arrays.asList("1","2","3"))books.add(new Book(new JSONObject().put("book_id",id)));
  BlockingQueue<String> rows=new LinkedBlockingQueue<>();
  PipedInputStream input=new PipedInputStream();
  PipedOutputStream output=new PipedOutputStream(input);
  FutureTask<Void> reader=new FutureTask<>(()->{
   ShelfStream.read(input,books,(book,info)->rows.add(book.id+info.optString("last_chapter_title")));
   return null;
  });
  Thread thread=new Thread(reader);thread.setDaemon(true);thread.start();
  try{
   byte[] first="{\"book_id\":\"2\",\"last_chapter_title\":\"新章\"}\n".getBytes("UTF-8");
   output.write(first,0,first.length-4);output.flush();
   output.write(first,first.length-4,4);output.flush();
   if(!"2新章".equals(rows.poll(2,TimeUnit.SECONDS))||reader.isDone())throw new AssertionError("waited for EOF");
   output.write(("{\"book_id\":\"2\"}\ninvalid\n{\"book_id\":\"7\"}\n{\"book_id\":\"3\"}\n{\"book_id\":").getBytes("UTF-8"));
   output.flush();
   if(!"3".equals(rows.poll(2,TimeUnit.SECONDS)))throw new AssertionError("invalid or duplicate row");
  }finally{output.close();}
  reader.get(2,TimeUnit.SECONDS);
  if(!rows.isEmpty())throw new AssertionError("unexpected row");
  System.out.println("PASS streaming before EOF, split UTF-8, duplicate, malformed, unrelated and truncated rows");
 }
}
