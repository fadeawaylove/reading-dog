package com.example.yuejie;

import java.net.HttpURLConnection;
import java.util.*;
import java.util.concurrent.*;

/** One refresh may span several visits to the home page. Never retain an Activity or a socket here. */
final class ShelfRound {
 // Reopening the shelf starts a new network generation even when the same books remain.
 final String id=UUID.randomUUID().toString();
 final boolean manual;
 final Set<String> pending=Collections.newSetFromMap(new ConcurrentHashMap<String,Boolean>());
 ShelfRound(boolean manual,Collection<String> ids){
  this.manual=manual;pending.addAll(ids);
 }
 void completed(String id){pending.remove(id);}
 boolean needs(String id){return pending.contains(id);}

 /** Each visit has a separate cancellation scope, even when resuming the same round. */
 static final class Connections implements AutoCloseable {
  private static final ExecutorService disconnects=Executors.newCachedThreadPool(r->{
   Thread t=new Thread(r,"shelf-disconnect");t.setDaemon(true);return t;
  });
  private final Set<HttpURLConnection> active=new HashSet<>();
  private boolean cancelled;
  static void notifyServer(Runnable cancel){disconnects.execute(cancel);}
  synchronized void add(HttpURLConnection connection){
   if(cancelled)throw new CancellationException();
   active.add(connection);
  }
  synchronized void remove(HttpURLConnection connection){active.remove(connection);}
  public synchronized void close(){
   cancelled=true;
   // Android may block in disconnect while a worker is inside a socket read.
   for(HttpURLConnection connection:active)disconnects.execute(connection::disconnect);
   active.clear();
  }
 }
}
