package com.example.yuejie;
import org.json.*;
import java.util.*;
final class CommentStore {
  static final class Entry {final JSONObject value;final boolean stale;Entry(JSONObject v,boolean s){value=v;stale=s;}}
  final LinkedHashMap<String,String> values=new LinkedHashMap<>(16,.75f,true);final Map<String,Long> times=new HashMap<>();long bytes;
  CommentStore(BackendContext c){}
  Entry get(String k){return get(k,1800000L);}
  synchronized Entry get(String k,long ttlMillis){
    String s=values.get(k);
    if(s==null)return null;
    long age=System.currentTimeMillis()-times.get(k);
    return new Entry(new JSONObject(s),age<0||age>=ttlMillis);
  }
  // Entry timing belongs to one immediately following request, never to subsequent readers.
  synchronized Entry take(String k,long ttlMillis){
    Entry entry=get(k,ttlMillis);
    String value=values.remove(k);
    times.remove(k);
    if(value!=null)bytes-=value.length()*2L;
    return entry;
  }
  void put(String k,JSONObject v){put(k,v,0);}
 synchronized void put(String k,JSONObject v,long initialAgeMillis){String s=v.toString(),old=values.put(k,s);bytes+=s.length()*2L-(old==null?0:old.length()*2L);times.put(k,System.currentTimeMillis()-initialAgeMillis);while(bytes>8*1024*1024&&!values.isEmpty()){String first=values.keySet().iterator().next();bytes-=values.remove(first).length()*2L;times.remove(first);}}
}
