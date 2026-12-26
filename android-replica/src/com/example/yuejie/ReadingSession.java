package com.example.yuejie;

import java.util.*;
import org.json.JSONObject;

/** Owned by one reading session. No Activity, View, or persistent progress references. */
final class ReadingSession {
 static final int CAPACITY=5;
 static final class Decision {
  final String text,version;
  final ParagraphSnapshot bubbles; // null is an intentional no-bubble presentation
  final boolean reserved;
  Decision(JSONObject body,ParagraphSnapshot value,boolean reserved){
   this.reserved=reserved;
   text=body.optString("text");version=body.optString("item_version");bubbles=value;
  }
  boolean matches(JSONObject body){
   return version.equals(body.optString("item_version"))&&text.equals(body.optString("text"))
       &&(bubbles==null||bubbles.matches(body));
  }
 }
 final String book;
 private final LinkedHashMap<String,Decision> shown=new LinkedHashMap<>();
 // A reclaimed page can still avoid a network wait. Never attach counts from a version alone.
 private static final class Record {
  final String version,mapping;
  final long confirmed;
  final boolean reserved;
  final int length,textHash;
  // Quick rejection only. Restoring counts always checks the full text in fromDisk().
  boolean matches(JSONObject body){
   String text=body.optString("text");
   return version.equals(body.optString("item_version"))&&text.length()==length&&text.hashCode()==textHash;
  }
  Record(Decision d){
   reserved=d.reserved;version=d.version;length=d.text.length();textHash=d.text.hashCode();
   mapping=d.bubbles==null?"":d.bubbles.metadata.optString("item_version");
   confirmed=d.bubbles==null?0:d.bubbles.updated;
  }
 }
 private final Map<String,Record> reclaimed=new HashMap<>();
 ReadingSession(String book){this.book=book;}
 synchronized Decision find(JSONObject body){
  String id=body.optString("id");
  Decision d=shown.get(id);
  if(d!=null)return d.matches(body)?d:null;
  Record record=reclaimed.get(id);
  return record!=null&&record.matches(body)?new Decision(body,null,record.reserved):null;
 }
 synchronized boolean canRestore(JSONObject body){
  Record old=reclaimed.get(body.optString("id"));
  return old!=null&&!old.mapping.isEmpty()&&old.matches(body);
 }
 // Worker only. A missing/evicted disk mapping is not permission to download new bubbles.
 void restore(JSONObject body,ParagraphCommentApi api){
  String id=body.optString("id");
  Record old;
  synchronized(this){
   if(!canRestore(body))return;
   old=reclaimed.get(id);
  }
  ParagraphSnapshot cached=ParagraphSnapshot.fromDisk(api,book,body);
  if(cached==null||cached.updated>old.confirmed||!old.mapping.equals(cached.metadata.optString("item_version")))return;
  synchronized(this){
   if(reclaimed.get(id)==old)remember(body,cached,old.reserved);
  }
 }
 synchronized void remember(JSONObject body,ParagraphSnapshot value){
  Decision previous=find(body);
  remember(body,value,previous!=null&&previous.reserved);
 }
 synchronized void remember(JSONObject body,ParagraphSnapshot value,boolean reserved){
  String id=body.optString("id");
  forget(id);
  shown.put(id,new Decision(body,value,reserved));
  trim(CAPACITY);
 }
 synchronized void trim(int limit){
  while(shown.size()>limit){
   String id=shown.keySet().iterator().next();
   Decision old=shown.remove(id);
   // Partial results have no disk entry. Let a future entry resume verification.
   if(old.bubbles==null||!old.bubbles.partial)reclaimed.put(id,new Record(old));
  }
 }
 synchronized void forget(String id){shown.remove(id);reclaimed.remove(id);}
 synchronized void clear(){shown.clear();reclaimed.clear();}
}
