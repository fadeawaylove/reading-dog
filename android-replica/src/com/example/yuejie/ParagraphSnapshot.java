package com.example.yuejie;

import org.json.*;
import java.util.*;

/** A matched body, paragraph identity and counts travel together, including offline. */
final class ParagraphSnapshot {
 final boolean partial;
 final long updated;
 final JSONObject metadata,stats;final Map<Integer,Long> counts;
 ParagraphSnapshot(JSONObject metadata,JSONObject stats){
  this(metadata,stats,System.currentTimeMillis());
 }
 ParagraphSnapshot(JSONObject metadata,JSONObject stats,long updated){
  this(metadata,stats,updated,false);
 }
 ParagraphSnapshot(JSONObject metadata,JSONObject stats,long updated,boolean partial){
  this.partial=partial;
  this.updated=updated;
  this.metadata=metadata;this.stats=stats;Map<Integer,Long> out=new HashMap<>();
  JSONArray paragraphs=metadata.optJSONArray("paragraph_meta");
  // A general placeholder is never evidence of a match. Reject ambiguous or displaced mappings.
  String text=metadata.optString("text");
  Set<String> ids=new HashSet<>();
  int expected=0;
  for(int i=0;paragraphs!=null&&i<paragraphs.length();i++){
   JSONObject p=paragraphs.optJSONObject(i);
   if(p==null){out.clear();break;}
   String id=p.optString("id"),quote=p.optString("text");
   int start=p.optInt("start",-1),end=p.optInt("end",-1);
   if(id.isEmpty()||!ids.add(id)||quote.isEmpty()||start!=expected||end!=start+quote.length()
      ||!text.startsWith(quote,start)||(end<text.length()&&!text.startsWith("\n\n",end))){
    out.clear();break;
   }
   long count=stats.optLong(id);
   if(count>0)out.put(start,count);
   expected=end+2;
  }
  counts=Collections.unmodifiableMap(out);
 }
 boolean fresh(JSONObject body){return BubbleWindow.fresh(updated,System.currentTimeMillis())&&matches(body);}
 boolean matches(JSONObject body){return body!=null&&(body.optString("item_version").isEmpty()||body.optString("item_version").equals(metadata.optString("item_version")))&&metadata.optString("id").equals(body.optString("id"))&&metadata.optString("text").equals(body.optString("text"));}
 static ParagraphSnapshot cached(ParagraphCommentApi api,String book,JSONObject body){
  ParagraphSnapshot value=fromDisk(api,book,body);
  return value!=null&&value.fresh(body)?value:null;
 }
 static ParagraphSnapshot fromDisk(ParagraphCommentApi api,String book,JSONObject body){
  if(body==null)return null;String id=body.optString("id");
  CommentStore.Entry mapping=api.cache.get(ParagraphCommentApi.key("mapping",book,id,"","",""));
  if(mapping==null||!mapping.value.optString("text").equals(body.optString("text")))return null;
  String version=mapping.value.optString("item_version");if(version.isEmpty())return null;
  CommentStore.Entry stats=api.cache.get(ParagraphCommentApi.key("stats",book,id,version,"",""));
  if(stats==null)return null;
  ParagraphSnapshot value=new ParagraphSnapshot(mapping.value,stats.value,stats.updated);
  return value.matches(body)?value:null;
 }
}
