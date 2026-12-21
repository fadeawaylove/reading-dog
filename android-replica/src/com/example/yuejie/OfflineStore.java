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
  db.execSQL("CREATE TABLE offline_tasks(book TEXT PRIMARY KEY,name TEXT NOT NULL,plan TEXT,whole INTEGER DEFAULT 0,error TEXT)");
  db.execSQL("CREATE TABLE offline_chapters(book TEXT,chapter TEXT,json TEXT NOT NULL,PRIMARY KEY(book,chapter))");
 }
 final SQLiteDatabase db;
 final String book;
 final Set<String> saved=new HashSet<>();
 final List<String> plan=new ArrayList<>();
 String error;
 boolean whole;
 int done;
 OfflineStore(LocalLibrary library,String book){
  this.book=book;
  db=library.getWritableDatabase();
  try(Cursor c=db.rawQuery("SELECT chapter FROM offline_chapters WHERE book=?",new String[]{book})){
   while(c.moveToNext())saved.add(c.getString(0));
  }
  try(Cursor c=db.rawQuery("SELECT plan,whole,error FROM offline_tasks WHERE book=?",new String[]{book})){
   if(c.moveToFirst()){
    whole=c.getInt(1)!=0;error=c.getString(2);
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
  db.execSQL("INSERT OR REPLACE INTO offline_tasks(book,name,plan,whole) VALUES(?,?,?,?)",
    new Object[]{book,name,ids.toString(),whole||first==0&&end==directory.length()?1:0});
 }
 void save(String id,JSONObject body){
  db.beginTransaction();
  try{
   db.execSQL("INSERT OR REPLACE INTO offline_chapters VALUES(?,?,?)",new Object[]{book,id,body.toString()});
   db.delete("chapters","book=? AND chapter=?",new String[]{book,id});
   db.setTransactionSuccessful();
  }finally{db.endTransaction();}
 }
 void finish(String failure){
  db.execSQL(failure==null?"UPDATE offline_tasks SET plan=NULL,error=NULL WHERE book=?":
    "UPDATE offline_tasks SET error=? WHERE book=?",failure==null?new Object[]{book}:new Object[]{failure,book});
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
