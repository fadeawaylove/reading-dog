package com.example.yuejie;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;
import java.util.regex.Pattern;
import org.json.*;
import static com.example.yuejie.ParagraphCommentApi.withoutTerminators;

/** Index only fingerprints. A hit is a candidate, never a comment or an authorization to display one. */
final class MovedParagraphs {
 record Link(String chapter,String version,String para,String historical,String literal,String text) {
  String key(){return chapter+":"+version+":"+para+":"+historical+":"+literal;}
 }
 private static final Pattern GAP=Pattern.compile("(?<=\\p{IsHan}) (?=[A-Za-z0-9])|(?<=[A-Za-z0-9]) (?=\\p{IsHan})");
 private static String canonical(String text){return GAP.matcher(withoutTerminators(text)).replaceAll("");}
 private static String digest(String text){
  try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));}
  catch(java.security.NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
 }
 private final Path file;
 MovedParagraphs(BackendContext ctx){file=ctx.data.resolve("paragraph-references.db");}
 private Connection open()throws SQLException{
  Connection db=DriverManager.getConnection("jdbc:sqlite:"+file);
  try(Statement s=db.createStatement()){
   s.execute("CREATE TABLE IF NOT EXISTS passages(book TEXT,chapter TEXT,version TEXT,para TEXT,history TEXT,hash TEXT,literal TEXT,PRIMARY KEY(book,chapter,para,history))");
   s.execute("CREATE INDEX IF NOT EXISTS passage_hash ON passages(book,hash)");
   return db;
  }catch(SQLException e){db.close();throw e;}
 }
 static boolean whole(String quote,JSONObject pos){
  if(pos==null||pos.optInt("start_word_pos",-1)!=0)return false;
  int end=pos.optInt("end_word_pos",-1);
  return end==quote.length()||end==quote.length()-1;
 }
 synchronized void remember(String book,String chapter,String version,String para,String history,String quote){
  String text=canonical(quote);
  if(!para.matches("[0-9]{1,9}")||history.isBlank()||history.equals(version)||text.length()<16)return;
  try(Connection db=open();PreparedStatement p=db.prepareStatement("INSERT OR REPLACE INTO passages VALUES(?,?,?,?,?,?,?)")){
   bind(p,book,chapter,version,para,history,digest(text),digest(withoutTerminators(quote)));p.executeUpdate();
  }catch(SQLException failure){warn();}
 }
 private static void bind(PreparedStatement p,String... values)throws SQLException{
  for(int i=0;i<values.length;i++)p.setString(i+1,values[i]);
 }
 private static void warn(){System.err.println("paragraph_reference event=index_unavailable");}
 private record Candidate(String id,Link link,String hash,int delta){
  boolean anchor(){return link.text.length()>=64&&digest(withoutTerminators(link.text)).equals(link.literal);}
 }
 // History='' represents a current paragraph. Replace the chapter atomically on revision.
 synchronized Map<String,Link> find(String book,String chapter,String version,JSONArray paragraphs){
  if(paragraphs==null)return Map.of();
  Map<String,String> texts=new HashMap<>();
  try(Connection db=open()){
   db.setAutoCommit(false);
   try(PreparedStatement remove=db.prepareStatement("DELETE FROM passages WHERE book=? AND chapter=? AND version<>?");
       PreparedStatement insert=db.prepareStatement("INSERT OR IGNORE INTO passages VALUES(?,?,?,?,'',?,NULL)")){
    bind(remove,book,chapter,version);remove.executeUpdate();
    for(Object entry:paragraphs){
     JSONObject p=(JSONObject)entry;
     String id=p.getString("id"),text=p.getString("text"),normalized=canonical(text);
     if(normalized.length()<16||!id.matches("[0-9]{1,9}"))continue;
     texts.put(id,text);
     bind(insert,book,chapter,version,id,digest(normalized));insert.addBatch();
    }
    insert.executeBatch();
   }
   db.commit();
   List<Candidate> candidates=new ArrayList<>();
   // Exactly one known current occurrence and one historical thread, within this book.
   String sql="SELECT d.para,s.chapter,s.version,s.para,s.history,s.hash,s.literal FROM passages d JOIN passages s ON d.book=s.book AND d.hash=s.hash "+
     "WHERE d.book=? AND d.chapter=? AND d.history='' AND s.history<>'' AND s.chapter<>d.chapter "+
     "AND (SELECT COUNT(*) FROM passages x WHERE x.book=d.book AND x.hash=d.hash)=2";
   try(PreparedStatement p=db.prepareStatement(sql)){
    bind(p,book,chapter);
    try(ResultSet r=p.executeQuery()){
     while(r.next()){
      String id=r.getString(1),text=texts.get(id);
      if(text==null||!digest(canonical(text)).equals(r.getString(6)))continue;
      Link link=new Link(r.getString(2),r.getString(3),r.getString(4),r.getString(5),r.getString(7),text);
      candidates.add(new Candidate(id,link,r.getString(6),Integer.parseInt(link.para)-Integer.parseInt(id)));
     }
    }
   }
   Map<String,Link> out=new HashMap<>();
   for(Candidate c:candidates){
    Link link=c.link;
    // A shorter or typeset-only match requires a separate verbatim long passage
    // from the same historical revision, shifted by the same number of paragraphs.
    if(c.anchor()||candidates.stream().anyMatch(other->
       !other.hash.equals(c.hash)&&other.delta==c.delta&&other.link.chapter.equals(link.chapter)
       &&other.link.historical.equals(link.historical)&&other.anchor()))
     out.put(c.id,link);
   }
   return out;
  }catch(SQLException failure){warn();return Map.of();}
 }
 static boolean matches(Link link,String history,String quote,JSONObject pos){
  return link.historical.equals(history)&&whole(quote,pos)&&digest(withoutTerminators(quote)).equals(link.literal)&&canonical(quote).equals(canonical(link.text));
 }
}
