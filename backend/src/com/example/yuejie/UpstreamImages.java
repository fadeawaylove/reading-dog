package com.example.yuejie;
import java.io.*;import java.net.*;import java.util.*;
/** Server-side media proxy with an upstream host allowlist and bounded responses. */
final class UpstreamImages {
 static final int LIMIT=8*1024*1024;
 static boolean host(String h){return h!=null&&(h.endsWith(".byteimg.com")||h.endsWith(".pstatp.com")||h.endsWith(".toutiaoimg.com")||h.endsWith(".snssdk.com")||h.endsWith(".fqnovelpic.com")||h.endsWith(".fqnovel.com")||h.endsWith(".douyinpic.com")||h.endsWith(".ibytedtos.com"));}
 static byte[] read(String address)throws Exception{
  URL url=new URL(address.startsWith("http://")?"https://"+address.substring(7):address);
  for(int hop=0;hop<4;hop++){
   if(!"https".equals(url.getProtocol())||url.getUserInfo()!=null||url.getPort()!=-1||!host(url.getHost()))throw new IOException("图片地址无效");
   HttpURLConnection c=(HttpURLConnection)url.openConnection();c.setConnectTimeout(8000);c.setReadTimeout(12000);c.setInstanceFollowRedirects(false);c.setRequestProperty("User-Agent","Mozilla/5.0");
   try{int status=c.getResponseCode();if(status>=300&&status<400){String loc=c.getHeaderField("Location");if(loc==null)throw new IOException("图片重定向无效");url=new URL(url,loc);continue;}if(status!=200)throw new IOException("图片暂不可用");String type=c.getContentType();if(type==null||!type.toLowerCase(Locale.ROOT).matches("image/(jpeg|png|webp|gif|avif)(;.*)?"))throw new IOException("图片格式无效");if(c.getContentLengthLong()>LIMIT)throw new IOException("图片过大");try(InputStream in=c.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){byte[] b=new byte[8192];int n;while((n=in.read(b))!=-1){if(out.size()+n>LIMIT)throw new IOException("图片过大");out.write(b,0,n);}return out.toByteArray();}}finally{c.disconnect();}
  }
  throw new IOException("图片重定向过多");
 }
}
