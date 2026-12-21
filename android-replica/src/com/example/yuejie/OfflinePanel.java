package com.example.yuejie;

import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.view.*;
import android.widget.*;
import java.util.*;
import static com.example.yuejie.PaperUi.*;

final class OfflinePanel {
 final ReaderActivity a;
 final FrameLayout action;
 OfflineStore store;
 TextView status,primary;
 ProgressBar bar;
 int count;
 OfflinePanel(ReaderActivity reader){
  a=reader;action=new FrameLayout(a);
  action.setOnClickListener(v->show());
  action.setContentDescription("离线下载");
  a.topMenu.addView(action,new LinearLayout.LayoutParams(a.d(52),a.d(44)));
  refresh();
 }
 void refresh(){
  store=new OfflineStore(a.library,a.bookId);
  count=0;
  if(a.directory!=null)for(int i=0;i<a.directory.length();i++)if(store.saved.contains(a.chapterId(i)))count++;
  update();
 }
 boolean complete(){return a.directory!=null&&count==a.directory.length();}
 void update(){
  OfflineService.Job job=OfflineService.jobs.get(a.bookId);
  int done=job!=null&&job.total>0?job.done:store.done;
  int total=store.plan.size();
  String label=job!=null&&total>0?Math.min(100,100*done/total)+"%":
    total>0?(store.error==null?"已暂停":"重试"):complete()?"已下载":store.whole?"可更新":count>0?"部分":"";
  action.removeAllViews();
  if(label.isEmpty()){
   ImageView image=icon(a,"离线下载",a.accent(),44,null);
   image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
   action.addView(image,new FrameLayout.LayoutParams(a.d(44),a.d(44),Gravity.CENTER));
  }
  else{
   TextView value=text(a,label,12,a.accent());value.setGravity(Gravity.CENTER);
   action.addView(value);
  }
  action.setContentDescription("离线下载"+label);
  if(bar!=null){
   bar.setMax(total);bar.setProgress(done);
   status.setText((job!=null?"下载中":store.error==null?"已暂停":store.error)+" · "+done+" / "+total+" 章");
  }
  a.handler.removeCallbacks(poll);
  if(job!=null&&!store.plan.isEmpty())a.handler.postDelayed(poll,500);
 }
 final Runnable poll=this::tick;
 void tick(){
  if(a.destroyed||!a.menuVisible||a.downloads!=this)return;
  if(OfflineService.jobs.containsKey(a.bookId))update();
  else if("offline".equals(a.panelKind))show();else refresh();
 }
 void start(){
  try{OfflineService.start(a,a.bookId);}
  catch(RuntimeException e){Toast.makeText(a,"无法启动下载，请稍后继续",Toast.LENGTH_SHORT).show();}
  show();
 }
 void show(){
  if(a.directory==null||a.directory.length()==0)return;
  bar=null;
  refresh();
  a.beginPanel("offline","离线下载");
  LinearLayout box=a.panel;
  LinearLayout head=(LinearLayout)box.getChildAt(0);
  head.removeViewAt(1);
  head.addView(icon(a,"关闭",a.ink(),44,a::closePanel));
  int n=a.directory.length();
  TextView detail=text(a,a.name+" · 共 "+n+" 章 · 正在读第 "+(a.index+1)+" 章",13,a.muted());
  detail.setMaxLines(2);box.addView(detail);gap(box,14);
  if(!store.plan.isEmpty()){
   boolean running=OfflineService.jobs.containsKey(a.bookId);
   status=text(a,"",14,a.ink());box.addView(status);
   bar=new ProgressBar(a,null,android.R.attr.progressBarStyleHorizontal);
   bar.setProgressTintList(ColorStateList.valueOf(a.accent()));
   box.addView(bar,new LinearLayout.LayoutParams(-1,a.d(36)));
   primary=button(a,running?"暂停下载":store.error==null?"继续下载":"重试未完成章节",()->{
    if(running){OfflineService.pause(a.bookId);show();}else start();
   });
   update();
  }else if(complete()){
   primary=button(a,"已下载全部 "+n+" 章 · 继续阅读",a::hideOverlays);
  }else{
   if(count>0)box.addView(text(a,"本机已有 "+count+" 章，下载时自动跳过",13,a.accent()));
   primary=button(a,"",()->{});
   RadioGroup ranges=new RadioGroup(a);
   box.addView(ranges);
   int[] first={0,a.index,a.index},end={n,n,Math.min(a.index+50,n)};
   String[] labels={store.whole?"更新全书":"全书","从当前章到最新章","从当前章起 50 章"};
   Set<String> seen=new HashSet<>();
   for(int i=0;i<3;i++){
    int from=first[i],to=end[i];
    String range="第 "+(from+1)+"–"+to+" 章";
    if(!seen.add(range))continue;
    int missing=0;
    for(int k=from;k<to;k++)if(!store.saved.contains(a.chapterId(k)))missing++;
    final int needed=missing;
    RadioButton option=new RadioButton(a);option.setId(View.generateViewId());
    option.setText(labels[i]+"　 "+range);option.setTextSize(14);
    option.setButtonTintList(ColorStateList.valueOf(a.accent()));
    option.setTextColor(a.ink());option.setPadding(a.d(8),0,0,0);
    option.setOnCheckedChangeListener((v,checked)->{
     option.setTextColor(checked?a.accent():a.ink());
     if(!checked)return;
     primary.setEnabled(needed>0);primary.setAlpha(needed>0?1f:.6f);
     primary.setText(needed==0?"所选章节已下载":"开始下载 · "+needed+" 章");
     primary.setOnClickListener(view->{
      try{store.schedule(a.name,a.directory,from,to);start();}
      catch(RuntimeException e){Toast.makeText(a,"无法保存任务，请检查存储空间",Toast.LENGTH_SHORT).show();}
     });
    });
    ranges.addView(option,new RadioGroup.LayoutParams(-1,a.d(56)));
    if(i==0)option.setChecked(true);
   }
   gap(box,10);
  }
  primary.setTextSize(15);primary.setTextColor(a.settings.paper());primary.setBackground(bg(a,a.accent(),10));
  box.addView(primary,new LinearLayout.LayoutParams(-1,a.d(48)));
  if(!store.saved.isEmpty()||!store.plan.isEmpty()){
   box.addView(a.item("删除本书离线内容",()->new AlertDialog.Builder(a).setTitle("删除本书离线内容？")
     .setMessage("将停止下载并删除本机离线正文和插图，保留书架、书签和阅读进度。")
     .setNegativeButton("取消",null).setPositiveButton("删除",(dialog,which)->{
      OfflineService.pause(a.bookId);store.delete(a);a.closePanel();
     }).show()),new LinearLayout.LayoutParams(-1,a.d(46)));
  }
  ScrollView scroll=new ScrollView(a);scroll.addView(box);
  a.overlay.addView(scroll,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
 }
}
