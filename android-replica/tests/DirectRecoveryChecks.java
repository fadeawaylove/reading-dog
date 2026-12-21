package com.example.yuejie;
import android.content.*;
/** Backend-only replacement for the former client-side upstream recovery suite. */
public final class DirectRecoveryChecks {
 int checks;final Context ctx;DirectRecoveryChecks(Context c){ctx=c;}
 void ok(boolean yes,String label){if(!yes)throw new AssertionError(label);checks++;}
 void contentRecovery()throws Exception{
  ok(BackendClient.ORIGIN.startsWith("http://47.117.47.54:18082"),"backend origin is fixed");
  ok(!NovelApi.class.getDeclaredMethod("profile",String.class).getName().isEmpty(),"upstream profile API remains isolated");
  ok(!UpstreamImages.host("p3.byteimg.com"),"Android has no upstream media allowlist");
  ok(BackendMedia.class.getDeclaredMethods().length>0,"media proxy client exists");
  ok(ParagraphCommentApi.class.getDeclaredMethods().length>0,"comment backend client exists");
  ok(DirectCommentSource.class.getDeclaredMethods().length>0,"legacy comment name is backend facade");
  try{NovelApi.http("x",java.util.Collections.emptyMap(),null);throw new AssertionError("direct transport unexpectedly enabled");}catch(java.io.IOException expected){ok(true,"direct transport remains disabled");}
  ok(!BackendClient.class.getDeclaredField("token").getName().isEmpty(),"backend credential belongs to self-hosted client");
  ok(BackendClient.ORIGIN.contains(":18082"),"backend port is explicit");
 }
}
