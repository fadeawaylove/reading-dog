package com.example.yuejie;

import java.util.*;

/** JVM-only checks for the position rules shared by normal and e-ink rendering. */
public final class BubbleSlotsChecks {
 static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
 public static void main(String[] args){
  Map<Integer,Long> counts=new HashMap<>();
  Set<Integer> offline=BubbleSlots.reserve(true,counts);
  counts.put(17,2L);
  check(BubbleSlots.visible(offline,counts).isEmpty(),"network recovery must not introduce a new slot");
  Set<Integer> open=BubbleSlots.reserve(true,counts);
  check(BubbleSlots.visible(open,counts).get(17)==2L,"reopen uses prepared counts");
  counts.put(17,10L);
  counts.put(43,1L);
  Map<Integer,Long> visible=BubbleSlots.visible(open,counts);
  check(visible.size()==1&&visible.get(17)==10L,"only existing positions update");
  counts.clear();
  check(BubbleSlots.visible(open,counts).isEmpty()&&open.contains(17),"removal preserves geometry");
  counts.put(43,3L);
  counts.put(72,0L);
  check(BubbleSlots.visible(open,counts).isEmpty(),"later pages retain the same slots");
  check(BubbleSlots.reserve(true,counts).equals(Collections.singleton(43)),"next entry drops zero counts");
  check(BubbleSlots.reserve(false,counts).isEmpty(),"disabled comments reserve nothing");
  System.out.println("PASS 7 bubble slot checks");
 }
}
