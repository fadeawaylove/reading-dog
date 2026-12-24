package com.example.yuejie;

import org.json.*;

final class ShelfPolicy {
 static final long DAY=86_400_000L;
 static boolean due(Book book,long last,long now){
  return last<=0||now<last||now-last>=("0".equals(book.raw.optString("creation_status"))?DAY:300_000L);
 }
 static boolean needsDirectory(JSONArray local,JSONObject summary){
  if(local==null||local.length()==0||local.length()!=summary.optInt("chapter_count"))return true;
  JSONObject tail=local.optJSONObject(local.length()-1);
  String title=summary.optString("last_chapter_title");
  return tail==null||title.trim().isEmpty()||!title.equals(tail.optString("title"));
 }
 static boolean visibleChange(Book a,Book b){
  return !a.title.equals(b.title)||!a.cover.equals(b.cover)||!a.author.equals(b.author);
 }
}
