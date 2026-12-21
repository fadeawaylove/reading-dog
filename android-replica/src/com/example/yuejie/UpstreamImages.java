package com.example.yuejie;
import java.io.*;import java.net.*;
/** Legacy compatibility class. Production media requests use BackendMedia. */
final class UpstreamImages {
 interface Connection {HttpURLConnection open(URL url)throws IOException;}
 static byte[] read(String address)throws Exception{throw new IOException("第三方图片请求已迁移到后端");}
 static byte[] read(String address,Connection connection)throws Exception{throw new IOException("第三方图片请求已迁移到后端");}
 static boolean host(String host){return false;}
}
