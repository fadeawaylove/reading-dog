package com.example.yuejie;

import android.content.Context;
import org.json.*;
import java.io.*;
import java.net.*;
import java.util.*;

/** Sync and application resources only. Private credentials are injected from an ignored asset. */
final class BackendClient {
  static final String ORIGIN="http://47.117.47.54:18082";
  private static String token;
  static synchronized String token(Context c)throws Exception{if(token==null)try(InputStream in=c.getAssets().open("backend-private.json")){token=new JSONObject(new String(ProtocolCrypto.read(in),"UTF-8")).getString("token");}return token;}
  static HttpURLConnection open(Context c,String address)throws Exception{
    URI u=new URI(address);if(!"http".equals(u.getScheme())||!"47.117.47.54".equals(u.getHost())||u.getPort()!=18082||u.getUserInfo()!=null||u.getFragment()!=null)throw new IOException("服务地址无效");
    HttpURLConnection con=(HttpURLConnection)u.toURL().openConnection();con.setInstanceFollowRedirects(false);con.setConnectTimeout(12000);con.setReadTimeout(45000);con.setRequestProperty("Authorization","Bearer "+token(c));return con;
  }
  static JSONObject request(Context c,String path,JSONObject body)throws Exception{
    HttpURLConnection con=open(c,ORIGIN+path);
    if(path.equals("/api/v1/shelf/cancel")){
      con.setConnectTimeout(2000);
      con.setReadTimeout(2000);
    }
    if(path.equals("/api/v1/comments/stats")||path.equals("/api/v1/comments/confirmed")||path.equals("/api/v1/comments/metadata")){
      con.setConnectTimeout(5000);
      con.setReadTimeout(BubbleWindow.IDLE_MS);
    }
    try{
      if(body!=null){con.setRequestMethod("POST");con.setDoOutput(true);con.setRequestProperty("Content-Type","application/json; charset=utf-8");try(OutputStream out=con.getOutputStream()){out.write(ProtocolCrypto.utf(body.toString()));}}
      int status=con.getResponseCode();InputStream stream=status==200?con.getInputStream():con.getErrorStream();if(stream==null)throw new IOException("服务暂不可用（"+status+"）");
      byte[] bytes;try(InputStream in=stream;ByteArrayOutputStream out=new ByteArrayOutputStream()){byte[] b=new byte[8192];int n;while((n=in.read(b))!=-1){if(out.size()+n>16*1024*1024)throw new IOException("服务数据过大");out.write(b,0,n);}bytes=out.toByteArray();}
      JSONObject result=new JSONObject(new String(bytes,"UTF-8"));if(status!=200)throw new IOException(result.optString("error","服务暂不可用，请重试"));return result;
    }finally{con.disconnect();}
  }
  static final class BubbleCall implements java.util.function.BooleanSupplier{
    volatile boolean cancelled;
    volatile HttpURLConnection connection;
    public boolean getAsBoolean(){return !cancelled;}
    void cancel(){
      cancelled=true;
      HttpURLConnection current=connection;
      if(current!=null)NovelApi.IO.execute(current::disconnect);
    }
  }
  static void bubbles(Context c,JSONObject body,BubbleCall active,
      java.util.function.Consumer<JSONObject> receive)throws Exception{
    HttpURLConnection con=open(c,ORIGIN+"/api/v1/comments/confirmed");
    con.setConnectTimeout(5000);
    con.setReadTimeout(BubbleWindow.IDLE_MS+3000);
    active.connection=con;
    try{
      if(!active.getAsBoolean())return;
      con.setRequestMethod("POST");con.setDoOutput(true);
      con.setRequestProperty("Content-Type","application/json; charset=utf-8");
      con.setRequestProperty("Accept-Encoding","identity");
      try(OutputStream out=con.getOutputStream()){out.write(ProtocolCrypto.utf(body.toString()));}
      if(con.getResponseCode()!=200)throw new IOException("段评暂不可用");
      try(BufferedReader in=new BufferedReader(new InputStreamReader(con.getInputStream(),"UTF-8"))){
        int remaining=2*1024*1024;
        String line;
        while(active.getAsBoolean()&&(line=in.readLine())!=null){
          remaining-=line.length();
          if(remaining<0)throw new IOException("段评数据过大");
          JSONObject record=new JSONObject(line);
          if(!body.getString("chapter").equals(record.getString("chapter"))
              ||!body.getString("version").equals(record.getString("version"))
              ||record.optBoolean("verifying",true)||record.optJSONObject("counts")==null)
            throw new IOException("段评版本或状态无效");
          if(!active.getAsBoolean())return;
          receive.accept(record);
          if(!record.optBoolean("partial"))return;
        }
      }
    }finally{active.connection=null;con.disconnect();}
  }
  static JSONObject get(Context c,String path)throws Exception{return request(c,path,null);}
}
