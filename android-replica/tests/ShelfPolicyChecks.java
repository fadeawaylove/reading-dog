package com.example.yuejie;
import org.json.*;

public final class ShelfPolicyChecks {
 static int checks;
 static void check(boolean value){if(!value)throw new AssertionError("case "+(checks+1));checks++;}
 public static void main(String[] args)throws Exception{
  Book ongoing=new Book(new JSONObject().put("creation_status","1"));
  Book finished=new Book(new JSONObject().put("creation_status","0"));
  check(!ShelfPolicy.due(ongoing,1,300000));
  check(ShelfPolicy.due(ongoing,1,300001));
  check(!ShelfPolicy.due(finished,1,86400000));
  check(ShelfPolicy.due(finished,1,86400001));
  check(ShelfPolicy.due(finished,0,5));
  check(ShelfPolicy.due(ongoing,200,100));
  JSONObject summary=new JSONObject().put("chapter_count",1).put("last_chapter_title","尾章");
  JSONArray dir=new JSONArray().put(new JSONObject().put("title","尾章"));
  check(ShelfPolicy.needsDirectory(null,summary));
  check(ShelfPolicy.needsDirectory(new JSONArray(),summary));
  check(!ShelfPolicy.needsDirectory(dir,summary));
  check(ShelfPolicy.needsDirectory(dir,summary.put("chapter_count",2)));
  check(ShelfPolicy.needsDirectory(dir,summary.put("chapter_count",1).put("last_chapter_title","改名")));
  check(ShelfPolicy.needsDirectory(dir,summary.put("last_chapter_title","")));
  check(!ShelfPolicy.visibleChange(ongoing,finished));
  check(ShelfPolicy.visibleChange(ongoing,new Book(new JSONObject().put("book_name","新书名"))));
  System.out.println("PASS "+checks+" shelf policy checks");
 }
}
