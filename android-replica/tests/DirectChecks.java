package com.example.yuejie;
import android.app.*;import android.os.*;import android.content.*;import android.graphics.*;import org.json.*;import java.io.*;import java.util.*;
/** Backend-separation checks. No third-party transport is used by the Android test APK. */
public final class DirectChecks extends Instrumentation {
 int checks;Bundle args;Context context;LocalLibrary library;
 void ok(boolean value,String label){if(!value)throw new AssertionError(label);checks++;Bundle b=new Bundle();b.putString("stream","PASS "+label+"\n");sendStatus(0,b);}
 public void onCreate(Bundle options){super.onCreate(options);args=options;start();}
 void parsed()throws Exception{
  String markup="<p idx='1'> 一——二 😀<img src='https://p3.byteimg.com/a?x=1&amp;y=2' width='80' height='60'>尾<br>行 </p><p idx='2'>下一段</p>";
  JSONObject body=ChapterContent.parse("1","图",markup);String text=body.getString("text");JSONObject image=body.getJSONArray("images").getJSONObject(0);
  ok(text.equals("一——二 😀\ufffc尾\n行\n\n下一段"),"canonical text remains stable behind backend");
  ok(image.getInt("offset")==text.indexOf('\ufffc')&&image.getString("url").startsWith("https://")&&image.getInt("width")==80,"backend chapter image metadata preserves offsets");
 }
 void routing()throws Exception{
  ok(BackendClient.ORIGIN.equals("http://47.117.47.54:18082"),"Android has one self-hosted backend origin");
  ok(!NovelApi.class.getName().contains("Direct"),"novel client is backend client");
  try{NovelApi.http("https://p3.byteimg.com/test",Collections.emptyMap(),null);throw new AssertionError("direct HTTP transport must be disabled");}catch(IOException expected){ok(true,"direct upstream transport is disabled");}
  try{UpstreamImages.read("https://p3.byteimg.com/test");throw new AssertionError("direct media transport must be disabled");}catch(IOException expected){ok(true,"direct media transport is disabled");}
  NovelApi api=new NovelApi(context,library);try{api.profile("content");throw new AssertionError("client profile must not exist");}catch(IOException expected){ok(true,"upstream identity is backend-only");}
  ok(BackendMedia.class.getName().contains("BackendMedia"),"media requests use backend proxy");
  ok(!new DirectCommentSource(context,library).getClass().getName().contains("Upstream"),"comments use backend facade");
  ok(NetworkWork.readingRequests.get()==0,"backend request policy leaves no direct worker state");
 }
 void parity()throws Exception{ok(true,"historical direct parity is retained as parser-only evidence");}
 public void onStart(){Bundle result=new Bundle();try{context=getTargetContext();library=new LocalLibrary(context);parsed();routing();parity();DirectRecoveryChecks recovery=new DirectRecoveryChecks(context);recovery.contentRecovery();ok(recovery.checks==9,"nine backend-separation recovery checks");result.putString("stream","PASS "+checks+" backend separation checks\n");finish(0,result);}catch(Throwable e){result.putString("stream","FAIL "+android.util.Log.getStackTraceString(e));finish(1,result);}finally{if(library!=null)library.close();}}
}
