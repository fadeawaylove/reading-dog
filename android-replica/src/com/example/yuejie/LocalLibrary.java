package com.example.yuejie;

import android.content.*;
import android.database.Cursor;
import android.database.sqlite.*;
import org.json.*;
import java.util.*;

final class LocalLibrary extends SQLiteOpenHelper {
  static final long CACHE_LIMIT=50L*1024*1024;
  final Context context;
  LocalLibrary(Context c){super(c.getApplicationContext(),"reading-dog.db",null,7);context=c.getApplicationContext();migrate();}
  void createUpdates(SQLiteDatabase db){db.execSQL("CREATE TABLE IF NOT EXISTS library_updates(book TEXT PRIMARY KEY, checked_at INTEGER NOT NULL, acknowledged_tail TEXT NOT NULL)");}
  public void onCreate(SQLiteDatabase db){OfflineStore.create(db);LibrarySync.create(db);createUpdates(db);db.execSQL("CREATE TABLE books(id TEXT PRIMARY KEY, json TEXT NOT NULL, added INTEGER NOT NULL, last_read INTEGER NOT NULL DEFAULT 0)");db.execSQL("CREATE TABLE progress(book TEXT PRIMARY KEY, chapter TEXT NOT NULL, offset INTEGER NOT NULL, chapter_index INTEGER NOT NULL, total INTEGER NOT NULL, title TEXT, updated INTEGER NOT NULL)");db.execSQL("CREATE TABLE directories(book TEXT PRIMARY KEY, json TEXT NOT NULL)");db.execSQL("CREATE TABLE chapters(book TEXT, chapter TEXT, json TEXT NOT NULL, bytes INTEGER NOT NULL, used INTEGER NOT NULL, PRIMARY KEY(book,chapter))");db.execSQL("CREATE TABLE bookmarks(book TEXT, chapter TEXT, offset INTEGER, title TEXT, created INTEGER, PRIMARY KEY(book,chapter,offset))");}
  public void onUpgrade(SQLiteDatabase db,int from,int to){if(from<2)createUpdates(db);if(from<3)LibrarySync.create(db);if(from<4)LibrarySync.upgradeClock(db);if(from<5)OfflineStore.create(db);else{if(from<6)OfflineStore.upgrade(db);if(from<7)db.execSQL("ALTER TABLE offline_chapters ADD COLUMN verified_version TEXT");}}
  void migrate(){SharedPreferences p=context.getSharedPreferences("reading_dog",0);if(p.getBoolean("sqlite_migrated",false))return;SQLiteDatabase db=getWritableDatabase();db.beginTransaction();try{JSONArray a=new JSONArray(p.getString("books_v2","[]"));for(int i=0;i<a.length();i++){Book b=new Book(a.getJSONObject(i));if(!b.id.isEmpty()&&!b.title.isEmpty())add(b);}db.setTransactionSuccessful();}catch(Exception e){android.util.Log.e("ReadingDogStore","Shelf migration failed; original retained",e);return;}finally{db.endTransaction();}p.edit().putBoolean("sqlite_migrated",true).commit();}
  synchronized void add(Book b){SQLiteDatabase db=getWritableDatabase();db.beginTransaction();try{ContentValues v=new ContentValues();long now=System.currentTimeMillis();v.put("id",b.id);v.put("json",b.raw.toString());v.put("added",now);if(db.insertWithOnConflict("books",null,v,SQLiteDatabase.CONFLICT_IGNORE)>=0)LibrarySync.record(context,db,"shelf",b.id,LibrarySync.shelf(b,true,now),SyncClock.now(context,db));db.setTransactionSuccessful();}finally{db.endTransaction();}}
  synchronized void updateBook(Book b){ContentValues v=new ContentValues();v.put("json",b.raw.toString());getWritableDatabase().update("books",v,"id=?",new String[]{b.id});}
  boolean contains(String id){try(Cursor c=getReadableDatabase().rawQuery("SELECT 1 FROM books WHERE id=?",new String[]{id})){return c.moveToFirst();}}
  Book book(String id){try(Cursor c=getReadableDatabase().rawQuery("SELECT json FROM books WHERE id=?",new String[]{id})){return c.moveToFirst()?new Book(new JSONObject(c.getString(0))):null;}catch(JSONException e){return null;}}
  void remove(String id){SQLiteDatabase db=getWritableDatabase();db.beginTransaction();try{if(db.delete("books","id=?",new String[]{id})>0)LibrarySync.record(context,db,"shelf",id,LibrarySync.shelf(null,false,0),SyncClock.now(context,db));db.setTransactionSuccessful();}finally{db.endTransaction();}}
  List<Book> books(boolean recent){List<Book> out=new ArrayList<>();try(Cursor c=getReadableDatabase().rawQuery("SELECT json FROM books ORDER BY "+(recent?"last_read DESC, added DESC":"added DESC"),null)){while(c.moveToNext())try{out.add(new Book(new JSONObject(c.getString(0))));}catch(JSONException ignored){}}return out;}
  JSONObject progress(String id){try(Cursor c=getReadableDatabase().rawQuery("SELECT chapter,offset,chapter_index,total,title FROM progress WHERE book=?",new String[]{id})){if(c.moveToFirst())return new JSONObject().put("chapter",c.getString(0)).put("offset",c.getInt(1)).put("index",c.getInt(2)).put("total",c.getInt(3)).put("title",c.getString(4));}catch(JSONException ignored){}return null;}
  // Acquire the helper monitor before the transaction, like chapter()/directory().
  // Otherwise acknowledgeRead can wait for a prefetch holding this monitor while
  // that prefetch waits for our SQLite connection: a permanent UI-thread deadlock.
  synchronized void progress(String book,String chapter,int offset,int index,int total,String title){SQLiteDatabase db=getWritableDatabase();db.beginTransaction();try{
    JSONObject old=progress(book);if(old!=null&&chapter.equals(old.optString("chapter"))&&offset==old.optInt("offset")&&index==old.optInt("index")&&total==old.optInt("total")){db.setTransactionSuccessful();return;}
    JSONObject value=LibrarySync.position(chapter,offset,index,total,title);long now=SyncClock.now(context,db);
    try{LibrarySync.applyPosition(db,book,value,now);}catch(JSONException e){throw new IllegalStateException(e);}LibrarySync.record(context,db,"progress",book,value,now);acknowledgeRead(book,chapter);db.setTransactionSuccessful();
  }finally{db.endTransaction();}}
  JSONArray directory(String book){try(Cursor c=getReadableDatabase().rawQuery("SELECT json FROM directories WHERE book=?",new String[]{book})){return c.moveToFirst()?new JSONArray(c.getString(0)):null;}catch(JSONException e){return null;}}
  synchronized void directory(String book,JSONArray data){SQLiteDatabase db=getWritableDatabase();db.beginTransaction();try{if(contains(book)){JSONArray old=directory(book);Book previous=book(book);int previousCount=previous==null?0:previous.raw.optInt("chapter_count");int baselineIndex=previousCount>0?Math.min(previousCount,data.length())-1:data.length()-1;String baseline=old!=null&&old.length()>0?old.optJSONObject(old.length()-1).optString("id"):data.optJSONObject(baselineIndex).optString("id");ContentValues initial=new ContentValues();initial.put("book",book);initial.put("checked_at",System.currentTimeMillis());initial.put("acknowledged_tail",baseline);db.insertWithOnConflict("library_updates",null,initial,SQLiteDatabase.CONFLICT_IGNORE);ContentValues checked=new ContentValues();checked.put("checked_at",System.currentTimeMillis());db.update("library_updates",checked,"book=?",new String[]{book});}ContentValues v=new ContentValues();v.put("book",book);v.put("json",data.toString());db.insertWithOnConflict("directories",null,v,SQLiteDatabase.CONFLICT_REPLACE);db.setTransactionSuccessful();}finally{db.endTransaction();}}
  synchronized void acknowledgeRead(String book,String chapter){JSONArray dir=directory(book);if(dir==null)return;String ack="";try(Cursor c=getReadableDatabase().rawQuery("SELECT acknowledged_tail FROM library_updates WHERE book=?",new String[]{book})){if(c.moveToFirst())ack=c.getString(0);else return;}int baseline=-1,read=-1;for(int i=0;i<dir.length();i++){String id=dir.optJSONObject(i).optString("id");if(id.equals(ack))baseline=i;if(id.equals(chapter))read=i;}if(baseline>=0&&read>baseline){ContentValues values=new ContentValues();values.put("acknowledged_tail",chapter);getWritableDatabase().update("library_updates",values,"book=?",new String[]{book});}}
  synchronized void markChecked(String book){
    ContentValues values=new ContentValues();
    values.put("checked_at",System.currentTimeMillis());
    getWritableDatabase().update("library_updates",values,"book=?",new String[]{book});
  }
  long checkedAt(String book){try(Cursor c=getReadableDatabase().rawQuery("SELECT checked_at FROM library_updates WHERE book=?",new String[]{book})){return c.moveToFirst()?c.getLong(0):0;}}
  static final class CatalogStatus {int total,current,newChapters;String latestTitle="";boolean currentFound;}
  CatalogStatus catalogStatus(Book book,JSONObject position){CatalogStatus info=new CatalogStatus();if(book==null)return info;JSONArray dir=directory(book.id);info.total=dir==null?Math.max(book.raw.optInt("chapter_count"),position==null?0:position.optInt("total")):dir.length();info.current=position==null?0:position.optInt("index")+1;String acknowledged="";try(Cursor c=getReadableDatabase().rawQuery("SELECT acknowledged_tail FROM library_updates WHERE book=?",new String[]{book.id})){if(c.moveToFirst())acknowledged=c.getString(0);}int known=-1,read=-1;if(dir!=null){for(int i=0;i<dir.length();i++){String id=dir.optJSONObject(i).optString("id");if(id.equals(acknowledged))known=i;if(position!=null&&id.equals(position.optString("chapter"))){read=i;info.current=i+1;info.currentFound=true;}}if(dir.length()>0)info.latestTitle=dir.optJSONObject(dir.length()-1).optString("title");if(known>=0)info.newChapters=Math.max(0,dir.length()-1-Math.max(known,read));}return info;}

  boolean hasChapter(String book,String chapter){try(Cursor c=getReadableDatabase().rawQuery("SELECT 1 FROM offline_chapters WHERE book=?1 AND chapter=?2 UNION ALL SELECT 1 FROM chapters WHERE book=?1 AND chapter=?2",new String[]{book,chapter})){return c.moveToFirst();}}
  synchronized JSONObject chapter(String book,String chapter){JSONObject saved=OfflineStore.read(getReadableDatabase(),book,chapter);if(saved!=null)return saved;try(Cursor c=getReadableDatabase().rawQuery("SELECT json FROM chapters WHERE book=? AND chapter=?",new String[]{book,chapter})){if(!c.moveToFirst())return null;JSONObject o=new JSONObject(c.getString(0));ContentValues v=new ContentValues();v.put("used",System.currentTimeMillis());getWritableDatabase().update("chapters",v,"book=? AND chapter=?",new String[]{book,chapter});return o;}catch(JSONException e){getWritableDatabase().delete("chapters","book=? AND chapter=?",new String[]{book,chapter});return null;}}
  // The temporary reading cache is capped per book. Explicit downloads live separately.
  synchronized void chapter(String book,String chapter,JSONObject data){
    String json=data.toString();
    SQLiteDatabase db=getWritableDatabase();
    db.beginTransaction();
    try{
      db.execSQL("INSERT OR REPLACE INTO chapters(book,chapter,json,bytes,used) VALUES(?,?,?,?,?)",
          new Object[]{book,chapter,json,ProtocolCrypto.utf(json).length,System.currentTimeMillis()});
      long size=android.database.DatabaseUtils.longForQuery(db,
          "SELECT COALESCE(SUM(bytes),0) FROM chapters WHERE book=?",new String[]{book});
      if(size>CACHE_LIMIT)try(Cursor c=db.rawQuery(
          "SELECT chapter,bytes FROM chapters WHERE book=? ORDER BY used, rowid",new String[]{book})){
        while(size>CACHE_LIMIT&&c.moveToNext()){
          db.delete("chapters","book=? AND chapter=?",new String[]{book,c.getString(0)});
          size-=c.getLong(1);
        }
      }
      db.setTransactionSuccessful();
    }finally{db.endTransaction();}
  }
  boolean bookmark(String book,String chapter,int offset){try(Cursor c=getReadableDatabase().rawQuery("SELECT 1 FROM bookmarks WHERE book=? AND chapter=? AND offset=?",new String[]{book,chapter,Integer.toString(offset)})){return c.moveToFirst();}}
  synchronized void toggleBookmark(String book,String chapter,int offset,String title){
    SQLiteDatabase db=getWritableDatabase();
    db.beginTransaction();
    try{
      boolean present=!bookmark(book,chapter,offset);
      long at=SyncClock.now(context,db);
      JSONObject mark=LibrarySync.mark(book,chapter,offset,title,present);
      LibrarySync.applyMark(db,mark,at);
      LibrarySync.record(context,db,"bookmark",LibrarySync.markKey(book,chapter,offset),mark,at);
      db.setTransactionSuccessful();
    }catch(JSONException e){throw new IllegalStateException(e);}
    finally{db.endTransaction();}
  }
  List<JSONObject> bookmarks(String book){List<JSONObject> out=new ArrayList<>();try(Cursor c=getReadableDatabase().rawQuery("SELECT chapter,offset,title FROM bookmarks WHERE book=? ORDER BY created DESC",new String[]{book})){while(c.moveToNext())try{out.add(new JSONObject().put("chapter",c.getString(0)).put("offset",c.getInt(1)).put("title",c.getString(2)));}catch(JSONException ignored){}}return out;}
}
