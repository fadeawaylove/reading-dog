package com.example.yuejie;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;

/** Short-lived cancellation scopes, shared by the summary stream and its directory requests only. */
final class ShelfTasks {
 private final Map<UUID,Scope> rounds=new HashMap<>();
 synchronized Scope get(String id){
  if(id==null)return new Scope(); // installed clients before 0.51
  UUID key=UUID.fromString(id);
  if(!key.toString().equals(id))throw new IllegalArgumentException();
  long now=System.nanoTime();
  rounds.values().removeIf(s->now-s.touched>TimeUnit.MINUTES.toNanos(3)&&s.idle());
  Scope scope=rounds.computeIfAbsent(key,k->new Scope());
  scope.touched=now;
  return scope;
 }
 static final class Scope {
  private final Set<CompletableFuture<?>> work=new LinkedHashSet<>();
  private volatile boolean cancelled;
  private long touched;
  boolean cancelled(){return cancelled;}
  void check(){if(cancelled)throw new CancellationException();}
  synchronized boolean idle(){return work.isEmpty();}
  synchronized <T> CompletableFuture<T> start(Supplier<CompletableFuture<T>> create){
   check();
   CompletableFuture<T> task=create.get();
   work.add(task);
   task.whenComplete((v,e)->{synchronized(this){work.remove(task);}});
   return task;
  }
  void cancel(){
   List<CompletableFuture<?>> copy;
   synchronized(this){
    cancelled=true;
    copy=new ArrayList<>(work);
    work.clear();
   }
   // Cancel the original sendAsync future as well as any queued parsing stage.
   for(var task:copy)task.cancel(true);
  }
 }
}
