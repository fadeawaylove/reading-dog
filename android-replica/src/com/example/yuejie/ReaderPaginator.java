package com.example.yuejie;
import android.graphics.*;import android.text.TextPaint;import java.util.*;
/** Immutable original offsets and shared geometry for pagination, drawing and hit testing. */
final class ReaderPaginator {
 static final class Page {final int start,end;final boolean first;final List<Fragment> fragments;Page(int a,int b,boolean f,List<Fragment> parts){start=a;end=b;first=f;fragments=Collections.unmodifiableList(new ArrayList<>(parts));}}
 static final class Fragment {
  final ReaderTextLayout layout;final int firstLine,lastLine;final float y;final int paragraphStart,paragraphEnd;final BodyImages.Image image;final float imageHeight;final boolean paragraphLast;
  Fragment(ReaderTextLayout l,int first,int last,float y,int start,int end){this(l,first,last,y,start,end,true);}
  Fragment(ReaderTextLayout l,int first,int last,float y,int start,int end,boolean tail){layout=l;firstLine=first;lastLine=last;this.y=y;paragraphStart=start;paragraphEnd=end;image=null;imageHeight=0;paragraphLast=tail;}
  Fragment(BodyImages.Image image,float y,float height,int start,int end,boolean tail){layout=null;firstLine=lastLine=0;this.y=y;paragraphStart=start;paragraphEnd=end;this.image=image;imageHeight=height;paragraphLast=tail;}
 }
 final Map<Integer,BodyImages.Image> images;

 final Map<Integer,Fragment> titleFragments=new HashMap<>();
 final boolean comments,tightSpacing;final float density,bubbleWidth;final String text,title;final List<Page> pages;final Set<Integer> commentParagraphs;
 final TextPaint paint=new TextPaint(),titlePaint=new TextPaint();final float left,top,bottom,paragraphGap,lineSpace;final int width,height;final ReaderTextLayout heading;final float titleHeight;
 ReaderPaginator(String text,String title,int width,int height,float density,float scaled,ReaderSettings settings){this(text,title,width,height,density,scaled,settings,Collections.emptyMap());}
 ReaderPaginator(String text,String title,int width,int height,float density,float scaled,ReaderSettings settings,Map<Integer,Long> counts){
  this(text,title,width,height,density,scaled,settings,counts,null);
 }
 ReaderPaginator(String text,String title,int width,int height,float density,float scaled,ReaderSettings settings,Map<Integer,Long> counts,org.json.JSONArray imageValues){
  this(text,title,width,height,density,scaled,settings,counts,imageValues,null);
 }
 interface Cancellation{boolean cancelled();}
 ReaderPaginator(String text,String title,int width,int height,float density,float scaled,ReaderSettings settings,Map<Integer,Long> counts,org.json.JSONArray imageValues,Cancellation cancellation){
  this(text,title,width,height,density,scaled,settings,counts,imageValues,cancellation,false);
 }
 final boolean reserved;
 ReaderPaginator(String text,String title,int width,int height,float density,float scaled,ReaderSettings settings,Map<Integer,Long> counts,org.json.JSONArray imageValues,Cancellation cancellation,boolean reserve){
  reserved=reserve&&settings.comments;
  images=BodyImages.parse(text,imageValues);
  // A footnote is a single inline marker, not a full-width illustration.
  // Preserve UTF-16 offsets used by bookmarks, comments and progress sync.
  StringBuilder annotated=null;
  for(BodyImages.Image image:images.values())if(image.footnote()){
   if(annotated==null)annotated=new StringBuilder(text);
   annotated.setCharAt(image.offset,'※');
  }
  if(annotated!=null)text=annotated.toString();
  this.text=text;this.title=title;this.width=width;this.height=height;this.density=density;comments=settings.comments;tightSpacing=!settings.legacyLineSpacing;paint.setAntiAlias(true);titlePaint.setAntiAlias(true);
  // Reserve only actual paragraph tails. Never insert characters into the original text.
  Set<Integer> tails=reserved?new HashSet<>():null;
  commentParagraphs=reserved?Collections.unmodifiableSet(tails):BubbleSlots.reserve(comments,counts);
  left=24*density;top=30*density;bottom=height-37*density;paragraphGap=tightSpacing?ReaderTextLayout.inkHeight(bodyPaint(settings,scaled))*settings.spacingPercent/200f:(20+Math.min(20,Math.max(0,ReaderSettings.normalizeSpacing(settings.lineSpacing)-220))*.3f)*density;bubbleWidth=(settings.font<=19?24:settings.font<=29?26:30)*density;
  paint.setTextSize(settings.font*scaled);settings.configureBodyPaint(paint);paint.setColor(settings.ink());paint.setLetterSpacing(0);lineSpace=tightSpacing?ReaderTextLayout.inkHeight(paint)*settings.spacingPercent/100f:Math.round(paint.getTextSize()*((ReaderSettings.normalizeSpacing(settings.lineSpacing)-140)/100.0));
  titlePaint.setTypeface(paint.getTypeface());titlePaint.setFakeBoldText(true);titlePaint.setColor(settings.ink());int increment=settings.font<20?4:settings.font<25?3:settings.font<30?2:1;titlePaint.setTextSize(ReaderTextLayout.headingSize(paint.getTextSize(),(settings.font+increment)*scaled,density));
  int available=Math.max(1,Math.round(width-2*left));heading=new ReaderTextLayout(title,titlePaint,available,titlePaint.getTextSize()*.5f,true,0);titleHeight=heading.lines.isEmpty()?0:heading.lines.get(heading.lines.size()-1).bottom+(20+Math.min(20,Math.max(0,ReaderSettings.normalizeSpacing(settings.lineSpacing)-220))*.3f)*density;pages=Collections.unmodifiableList(paginate(available,cancellation,tails));
 }
 static TextPaint bodyPaint(ReaderSettings settings,float scaled){TextPaint p=new TextPaint();p.setTextSize(settings.font*scaled);settings.configureBodyPaint(p);return p;}
 ReaderTextLayout paragraph(String value,int width,float ignored){return new ReaderTextLayout(value,paint,width,lineSpace,false,0,tightSpacing,0);}
 private List<Page> paginate(int available,Cancellation cancellation,Set<Integer> tails){
  List<Page> result=new ArrayList<>();List<Fragment> fragments=new ArrayList<>();float y=top;int pageStart=0,pos=0;boolean first=true;
  // Split headings by complete line boxes, retaining their original typography.
  int headingLine=0;
  while(headingLine<heading.getLineCount()){
   int last=headingLine;float startY=heading.getLineTop(headingLine);
   while(last<heading.getLineCount()&&heading.getLineBottom(last)-startY<=bottom-top+.001f)last++;
   if(last==headingLine)last++; // A single line on an exceptionally short viewport.
   titleFragments.put(result.size(),new Fragment(heading,headingLine,last,top,-1,-1));
   y=top+heading.getLineBottom(last-1)-startY;headingLine=last;
   if(headingLine<heading.getLineCount()){result.add(new Page(0,0,first,fragments));first=false;y=top;}
   else y+=titleHeight-heading.getLineBottom(last-1);
  }
  while(pos<text.length()){
   if(cancellation!=null&&cancellation.cancelled())throw new java.util.concurrent.CancellationException();
   int end=text.indexOf("\n\n",pos);if(end<0)end=text.length();int next=end;while(next<text.length()&&text.charAt(next)=='\n')next++;if(end==pos){pos=Math.max(pos+1,next);continue;}
   if(reserved)tails.add(pos);
   int segment=pos;
   while(segment<end){
    if(text.charAt(segment)=='\ufffc'){
     BodyImages.Image image=images.get(segment);if(image==null)image=new BodyImages.Image(segment,"",0,0);
     boolean tail=segment+1==end;float bubble=tail&&commentParagraphs.contains(pos)?bubbleWidth+4*density:0;
     float ratio=image.width>0&&image.height>0?(float)image.height/image.width:.75f;
     float imageHeight=Math.min(Math.max(48*density,available*ratio),Math.max(1,bottom-top-bubble));float block=imageHeight+bubble;
     if(y+block>bottom+.001f&&(!fragments.isEmpty()||titleFragments.containsKey(result.size()))){result.add(new Page(pageStart,segment,first,fragments));pageStart=segment;first=false;fragments.clear();y=top;}
     fragments.add(new Fragment(image,y,imageHeight,pos,end,tail));y+=block;segment++;
    }else{
     int marker=text.indexOf('\ufffc',segment),limit=marker>=0&&marker<end?marker:end;boolean tail=limit==end;boolean bubble=tail&&commentParagraphs.contains(pos);
     ReaderTextLayout layout=new ReaderTextLayout(text.substring(segment,limit),paint,available,lineSpace,false,bubble?bubbleWidth+4*density:0,tightSpacing,bubble?bubbleWidth:0,segment==pos);int line=0;
     while(line<layout.getLineCount()){
      int last=line;float room=bottom-y;while(last<layout.getLineCount()&&layout.getLineBottom(last)-(tightSpacing?0:layout.lineSpace/2)-layout.getLineTop(line)<=room+.001f)last++;
      if(last==line){if(!fragments.isEmpty()||first||titleFragments.containsKey(result.size())){int split=segment+layout.getLineStart(line);result.add(new Page(pageStart,split,first,fragments));pageStart=split;first=false;fragments.clear();y=top;continue;}last=line+1;}
      fragments.add(new Fragment(layout,line,last,y,pos,end,tail));y+=layout.getLineBottom(last-1)-layout.getLineTop(line);line=last;
      if(line<layout.getLineCount()){int split=segment+layout.getLineStart(line);result.add(new Page(pageStart,split,first,fragments));pageStart=split;first=false;fragments.clear();y=top;}
     }
     segment=limit;
    }
    if(segment<end)y+=4*density;
   }
   y+=paragraphGap;pos=next;
  }
  if(!fragments.isEmpty()||result.isEmpty()||titleFragments.containsKey(result.size()))result.add(new Page(pageStart,text.length(),first,fragments));else if(result.get(result.size()-1).end!=text.length()){Page p=result.remove(result.size()-1);result.add(new Page(p.start,text.length(),p.first,p.fragments));}
  int previous=0;for(Page p:result){if(p.start!=previous||p.end<p.start)throw new IllegalStateException("Non-contiguous pagination");previous=p.end;}if(previous!=text.length())throw new IllegalStateException("Incomplete pagination");return result;
 }
 RectF commentBubble(Fragment f){if(!commentParagraphs.contains(f.paragraphStart)||!f.paragraphLast)return null;if(f.image!=null)return new RectF(width-left-bubbleWidth,f.y+f.imageHeight+2*density,width-left,f.y+f.imageHeight+2*density+bubbleWidth);if(f.lastLine!=f.layout.getLineCount())return null;ReaderTextLayout.Line line=f.layout.lines.get(f.lastLine-1);float h=bubbleWidth,x=(int)(left+line.right),y=(int)(f.y-f.layout.getLineTop(f.firstLine)+line.top+(line.bottom-line.top-h)/2);return new RectF(x,y,x+bubbleWidth,y+h);}
 // Persisted anchors: nonnegative = body character offset/chapter start;
 // -1 = body origin after heading; <= -2 = heading character offset (-2-offset).
 // Character anchors survive reflow, unlike physical page indices.
 int anchorForPage(int pageIndex){
  Page page=pages.get(pageIndex);if(pageIndex==0)return 0;
  Fragment part=titleFragments.get(pageIndex);
  if(part!=null)return -2-heading.getLineStart(part.firstLine);
  return page.start==0?-1:page.start;
 }
 int locate(int offset){
  if(offset==0)return 0;
  if(offset==-1){for(int i=0;i<pages.size();i++)if(!pages.get(i).fragments.isEmpty())return i;return pages.size()-1;}
  if(offset<-1){long character=-2L-offset;int found=0;for(int i=0;i<pages.size();i++){Fragment part=titleFragments.get(i);if(part!=null&&heading.getLineStart(part.firstLine)<=character)found=i;}return found;}
if(offset==Integer.MAX_VALUE)return pages.size()-1;int result=0;for(int i=0;i<pages.size();i++){if(pages.get(i).start<=offset)result=i;else break;}return result;}
 RectF imageRect(Fragment f){return new RectF(left,f.y,width-left,f.y+f.imageHeight);}
 void draw(Canvas c,int pageIndex,int color){paint.setColor(color);titlePaint.setColor(color);Page page=pages.get(pageIndex);Fragment titlePart=titleFragments.get(pageIndex);if(titlePart!=null){float a=heading.getLineTop(titlePart.firstLine),b=heading.getLineBottom(titlePart.lastLine-1);c.save();c.clipRect(left,top,width-left,Math.min(bottom,top+b-a));c.translate(left,top-a);heading.draw(c);c.restore();}for(Fragment f:page.fragments){if(f.image!=null)continue;float a=f.layout.getLineTop(f.firstLine),b=f.layout.getLineBottom(f.lastLine-1);c.save();c.clipRect(left,f.y,width-left,f.y+b-a);c.translate(left,f.y-a);f.layout.draw(c);c.restore();}}
}
