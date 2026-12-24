package com.example.yuejie;

import java.util.*;

/** One immutable set of paragraph positions for the lifetime of a pagination. */
final class BubbleSlots {
 static Set<Integer> reserve(boolean enabled,Map<Integer,Long> counts){
  if(!enabled||counts.isEmpty())return Collections.emptySet();
  Set<Integer> slots=new HashSet<>();
  for(Map.Entry<Integer,Long> e:counts.entrySet())
   if(e.getValue()!=null&&e.getValue()>0)slots.add(e.getKey());
  return Collections.unmodifiableSet(slots);
 }
 static Map<Integer,Long> visible(Set<Integer> slots,Map<Integer,Long> counts){
  if(slots.isEmpty()||counts==null||counts.isEmpty())return Collections.emptyMap();
  if(slots.containsAll(counts.keySet()))return counts;
  Map<Integer,Long> visible=new HashMap<>();
  for(int offset:slots){
   Long count=counts.get(offset);
   if(count!=null&&count>0)visible.put(offset,count);
  }
  return visible;
 }
}
