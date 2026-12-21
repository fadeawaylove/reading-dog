package com.example.yuejie;
import android.content.Context;import java.io.*;import java.net.*;
/** Authenticated media download from the self-hosted backend. */
final class BackendMedia {
 static byte[] read(Context context,String address)throws Exception{
  if(!address.startsWith(BackendClient.ORIGIN+"/api/v1/media"))throw new IOException("图片地址无效");
  HttpURLConnection c=BackendClient.open(context,address);try{int status=c.getResponseCode();if(status!=200)throw new IOException("图片暂不可用");try(InputStream in=c.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){byte[] b=new byte[8192];int n;while((n=in.read(b))!=-1){if(out.size()+n>ReaderImages.BYTE_LIMIT)throw new IOException("图片过大");out.write(b,0,n);}return out.toByteArray();}}finally{c.disconnect();}
 }
}
