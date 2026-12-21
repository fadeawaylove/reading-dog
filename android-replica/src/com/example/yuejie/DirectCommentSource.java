package com.example.yuejie;
import android.content.*;import org.json.*;import java.io.*;
/** Legacy name retained for source compatibility. All comment requests use the backend. */
final class DirectCommentSource {
 final Context context;final LocalLibrary library;final CommentStore cache;
 DirectCommentSource(Context c,LocalLibrary l){context=c.getApplicationContext();library=l;cache=new CommentStore(c);}
 DirectCommentSource(Context c,LocalLibrary l,NovelApi.Transport ignored){this(c,l);}
 static String key(String kind,String book,String chapter,String version,String para,String cursor){return ParagraphCommentApi.key(kind,book,chapter,version,para,cursor);}
 JSONObject metadata(String book,String chapter)throws Exception{return BackendClient.request(context,"/api/v1/comments/metadata",new JSONObject().put("book",book).put("chapter",chapter));}
 JSONObject stats(String book,String chapter,String version)throws Exception{return BackendClient.request(context,"/api/v1/comments/stats",new JSONObject().put("book",book).put("chapter",chapter).put("version",version));}
 JSONObject comments(String book,String chapter,String version,String para,String cursor,String expected)throws Exception{return BackendClient.request(context,"/api/v1/comments/page",new JSONObject().put("book",book).put("chapter",chapter).put("version",version).put("paragraph",para).put("cursor",cursor).put("expected",expected));}
}
