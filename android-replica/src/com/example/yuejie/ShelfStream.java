package com.example.yuejie;

import java.io.*;
import java.util.*;
import org.json.*;

/** Each complete line is independent. Missing records count as failures at completion. */
final class ShelfStream {
 interface Sink {void accept(Book book,JSONObject info);}
 static void read(InputStream input,List<Book> requested,Sink sink)throws IOException{
  Map<String,Book> remaining=new HashMap<>();
  for(Book book:requested)remaining.put(book.id,book);
  BufferedReader reader=new BufferedReader(new InputStreamReader(input,"UTF-8"));
  int bytesRead=0;
  String line;
  while(!remaining.isEmpty()&&(line=reader.readLine())!=null){
   bytesRead+=line.length();
   if(bytesRead>16*1024*1024)throw new IOException("书架数据过大");
   JSONObject info;
   try{info=new JSONObject(line);}catch(JSONException invalid){continue;}
   Book book=remaining.remove(info.optString("book_id"));
   if(book!=null)sink.accept(book,info);
  }
 }
}
