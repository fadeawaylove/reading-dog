package com.example.yuejie;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.*;
import java.util.*;
import org.json.*;

/** Device-only copies. Neither shelf sync nor ordinary cache eviction owns them. */
final class OfflineStore {
 static void create(SQLiteDatabase db){
  db.execSQL("CREATE TABLE offline_tasks(book TEXT PRIMARY KEY,name TEXT NOT NULL,plan TEXT,whole INTEGER DEFAULT 0,error TEXT,automatic INTEGER NOT NULL DEFAULT 0)");
  db.execSQL("CREATE TABLE offline_chapters(book TEXT,chapter TEXT,json TEXT NOT NULL,verified_version TEXT,PRIMARY KEY(book,chapter))");
 }
 final SQLiteDatabase db;
 final String book;
 final Set<String> saved=new HashSet<>();
 final List<String> plan=new ArrayList<>();
 String error;
 boolean whole,automatic;
 int done;
 OfflineStore(LocalLibrary library,String book){
  this.book=book;
  db=library.getWritableDatabase();
  try(Cursor c=db.rawQuery("SELECT chapter FROM offline_chapters WHERE book=?",new String[]{book})){
   while(c.moveToNext())saved.add(c.getString(0));
  }
  try(Cursor c=db.rawQuery("SELECT plan,whole,error,automatic FROM offline_tasks WHERE book=?",new String[]{book})){
   if(c.moveToFirst()){
    whole=c.getInt(1)!=0;error=c.getString(2);automatic=c.getInt(3)!=0;
    if(!c.isNull(0))try{
     JSONArray ids=new JSONArray(c.getString(0));
     for(int i=0;i<ids.length();i++){
      String id=ids.getString(i);plan.add(id);if(saved.contains(id))done++;
     }
    }catch(JSONException e){throw new IllegalStateException(e);}
   }
  }
 }
 static JSONObject read(SQLiteDatabase db,String book,String chapter){
  try(Cursor c=db.rawQuery("SELECT json FROM offline_chapters WHERE book=? AND chapter=?",new String[]{book,chapter})){
   return c.moveToFirst()?new JSONObject(c.getString(0)):null;
  }catch(JSONException e){return null;}
 }
 void schedule(String name,JSONArray directory,int first,int end){
  JSONArray ids=new JSONArray();
  for(int i=first;i<end;i++)ids.put(directory.optJSONObject(i).optString("id"));
  db.execSQL("INSERT OR REPLACE INTO offline_tasks(book,name,plan,whole,automatic) VALUES(?,?,?,?,1)",
    new Object[]{book,name,ids.toString(),whole||first==0&&end==directory.length()?1:0});
 }
 void save(String id,JSONObject body){
  db.beginTransaction();
  try{
   // A revision check may have finished while the download was fetching images.
   if(read(db,book,id)!=null){db.setTransactionSuccessful();return;}
   try(Cursor c=db.rawQuery("SELECT json FROM chapters WHERE book=? AND chapter=?",new String[]{book,id})){
    if(c.moveToFirst())try{
     JSONObject current=new JSONObject(c.getString(0));
     if(current.has("item_version")&&!current.optString("item_version").equals(body.optString("item_version")))
      throw new IllegalStateException("正文已更新，请重试下载");
    }catch(JSONException ignored){}
   }
   db.execSQL("INSERT OR REPLACE INTO offline_chapters(book,chapter,json,verified_version) VALUES(?,?,?,?)",new Object[]{book,id,body.toString(),body.optString("item_version")});
   db.delete("chapters","book=? AND chapter=?",new String[]{book,id});
   db.setTransactionSuccessful();
  }finally{db.endTransaction();}
 }
 static void upgrade(SQLiteDatabase db){
  db.execSQL("ALTER TABLE offline_tasks ADD COLUMN automatic INTEGER NOT NULL DEFAULT 0");
  // Old pauses have a null error. Only retry tasks known to have failed.
  db.execSQL("UPDATE offline_tasks SET automatic=1 WHERE plan IS NOT NULL AND error IS NOT NULL AND error!='存储空间不足'");
 }
 static List<String> pending(LocalLibrary library){
  List<String> books=new ArrayList<>();
  try(Cursor c=library.getReadableDatabase().rawQuery(
      "SELECT book FROM offline_tasks WHERE automatic=1 AND plan IS NOT NULL ORDER BY rowid",null)){
   while(c.moveToNext())books.add(c.getString(0));
  }
  return books;
 }
 void setAutomatic(boolean enabled){
  db.execSQL("UPDATE offline_tasks SET automatic=?,error=NULL WHERE book=? AND plan IS NOT NULL",
      new Object[]{enabled?1:0,book});
 }
 void finish(String failure){
  db.execSQL(failure==null?"UPDATE offline_tasks SET plan=NULL,error=NULL,automatic=0 WHERE book=?":
    "UPDATE offline_tasks SET error=?,automatic=0 WHERE book=?",failure==null?new Object[]{book}:new Object[]{failure,book});
 }
 static File folder(Context c,String book){
  NovelApi.id(book);
  return new File(c.getNoBackupFilesDir(),"offline-"+book);
 }
 static File image(Context c,String book,String url)throws Exception{
  return new File(folder(c,book),ReaderImages.key(url));
 }
 void delete(Context context){
  db.beginTransaction();
  try{
   db.delete("offline_chapters","book=?",new String[]{book});
   db.delete("offline_tasks","book=?",new String[]{book});
   db.setTransactionSuccessful();
  }finally{db.endTransaction();}
  File dir=folder(context,book);
  File[] files=dir.listFiles();
  if(files!=null)for(File file:files)file.delete();
  dir.delete();
 }
}
