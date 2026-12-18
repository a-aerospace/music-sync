package ca.musicsync.player;

import android.animation.ValueAnimator;
import android.graphics.*;
import android.os.Bundle;
import android.view.*;
import android.view.accessibility.*;
import android.view.animation.DecelerateInterpolator;
import java.util.*;

// Only the nearby covers are drawn. The same projection drives touch hit testing.
final class AlbumFlow extends View {
    final Player host;
    final ArrayList<List<Playback.Song>> albums;
    final Paint art=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
    final Paint shade=new Paint(Paint.ANTI_ALIAS_FLAG);
    final Matrix matrix=new Matrix();
    final float[] source=new float[8],corners=new float[8];
    final Path outline=new Path();
    final Bitmap fallback;
    final HashMap<Integer,Bitmap> visible=new HashMap<>();
    final Set<Integer> requested=new HashSet<>();
    final int slop;
    final GestureDetector gestures;
    final DecelerateInterpolator ease=new DecelerateInterpolator(1.6f);
    ValueAnimator motion;
    float position,side,centerY;
    int selected=-1,radius;
    boolean moved;
    LinearGradient fade;

    AlbumFlow(Player p){
        super(p);
        host=p;
        albums=new ArrayList<>(p.groups.values());
        fallback=BitmapFactory.decodeResource(getResources(),R.drawable.music);
        slop=ViewConfiguration.get(p).getScaledTouchSlop();
        setBackgroundColor(Color.BLACK);
        setClickable(true);setFocusable(true);
        String initial=p.centeredAlbum!=null?p.centeredAlbum:p.page==Player.DETAIL?p.albumKey:p.service.current.key;
        int start=0;
        for(int n=0;n<albums.size();n++)if(first(n).key.equals(initial)){start=n;break;}
        setPosition(start);
        gestures=new GestureDetector(p,new GestureDetector.SimpleOnGestureListener(){
            public boolean onDown(MotionEvent e){cancelMotion();moved=false;return true;}
            public boolean onScroll(MotionEvent down,MotionEvent e,float dx,float dy){
                moved=true;
                setPosition(position+dx/Math.max(1,side*.57f));
                return true;
            }
            public boolean onFling(MotionEvent down,MotionEvent e,float vx,float vy){
                if(Math.abs(vx)<Math.abs(vy))return false;
                float travel=Math.max(-5f,Math.min(5f,-vx*.16f/Math.max(1,side*.57f)));
                snap(Math.round(position+travel));return true;
            }
            public boolean onSingleTapUp(MotionEvent e){
                int target=hit(e.getX(),e.getY());
                if(target>=0){snap(target);play(target);}
                else snap(selected);
                return true;
            }
        });
        gestures.setIsLongpressEnabled(false);
    }
    Playback.Song first(int index){return albums.get(index).get(0);}
    void play(int index){
        if(host.service==null||host.flow!=this)return;
        host.service.selectAlbum(first(index));
        sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_CLICKED);
    }
    public boolean performClick(){super.performClick();play(selected);return true;}
    void setPosition(float value){
        position=Math.max(0,Math.min(albums.size()-1,value));
        int index=Math.round(position);
        if(index!=selected){
            selected=index;
            Playback.Song s=first(index);host.centeredAlbum=s.key;
            setContentDescription(s.album+", "+host.artist(albums.get(index))+", "+(index+1)+" sur "+albums.size()+". Écouter depuis le début");
            visible.keySet().removeIf(i->Math.abs(i-selected)>radius+1);
            if(side>0)loadNearby();
        }
        invalidate();
    }
    void loadNearby(){
        for(int distance=0;distance<=radius;distance++){
            load(selected+distance);
            if(distance>0)load(selected-distance);
        }
    }
    void load(int index){
        if(index<0||index>=albums.size()||visible.containsKey(index)||requested.contains(index))return;
        Playback.Song s=first(index);
        Bitmap cached=host.covers.get(s.uri);
        if(cached!=null){visible.put(index,cached);return;}
        requested.add(index);
        host.loadCover(s.uri,image->{
            requested.remove(index);
            if(host.flow==this&&Math.abs(index-selected)<=radius+1){
                visible.put(index,image!=null?image:fallback);
                invalidate();
            }
        });
    }
    protected void onSizeChanged(int w,int h,int oldW,int oldH){
        side=Math.min(w*.44f,h*.78f);
        centerY=h*.455f;
        radius=Math.min(7,Math.max(2,(int)Math.ceil(w/(2*Math.max(1,side)*.28f))));
        fade=new LinearGradient(0,centerY+side*.29f,0,centerY+side*.69f,0x00000000,Color.BLACK,Shader.TileMode.CLAMP);
        if(side>0)loadNearby();
    }
    void cancelMotion(){
        if(motion!=null){motion.cancel();motion=null;}
    }
    void snap(int index){
        cancelMotion();
        int target=Math.max(0,Math.min(albums.size()-1,index));
        float distance=Math.abs(position-target);
        if(distance<.001f){setPosition(target);return;}
        motion=ValueAnimator.ofFloat(position,target);
        motion.setInterpolator(ease);motion.setDuration((long)(170+Math.min(360,distance*110)));
        motion.addUpdateListener(a->setPosition((Float)a.getAnimatedValue()));
        motion.start();
    }
    protected void onDetachedFromWindow(){cancelMotion();super.onDetachedFromWindow();}
    public boolean onTouchEvent(MotionEvent e){
        boolean handled=gestures.onTouchEvent(e);
        if(e.getActionMasked()==MotionEvent.ACTION_CANCEL||
            (e.getActionMasked()==MotionEvent.ACTION_UP&&!handled&&motion==null))snap(selected);
        return true;
    }
    public boolean onKeyDown(int key,KeyEvent e){
        if(key==KeyEvent.KEYCODE_DPAD_LEFT||key==KeyEvent.KEYCODE_DPAD_RIGHT){
            snap(selected+(key==KeyEvent.KEYCODE_DPAD_LEFT?-1:1));return true;
        }
        return super.onKeyDown(key,e);
    }
    public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info){
        super.onInitializeAccessibilityNodeInfo(info);
        info.setScrollable(albums.size()>1);
        if(selected>0)info.addAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
        if(selected+1<albums.size())info.addAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
    }
    public boolean performAccessibilityAction(int action,Bundle args){
        if(action==AccessibilityNodeInfo.ACTION_SCROLL_FORWARD&&selected+1<albums.size()){snap(selected+1);return true;}
        if(action==AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD&&selected>0){snap(selected-1);return true;}
        return super.performAccessibilityAction(action,args);
    }
    float project(int index){
        float d=index-position,abs=Math.abs(d),turn=Math.min(1,abs);
        float x=getWidth()*.5f+Math.signum(d)*side*(.28f*abs+.42f*turn);
        float depth=1f/(1f+.115f*Math.max(0,abs-1));
        float half=side*.5f*(1-.56f*turn)*depth;
        float high=side*.5f*(1-.13f*turn)*depth,low=high*(1-.25f*turn);
        float left=d<0?high:low,right=d<0?low:high;
        corners[0]=corners[6]=x-half;corners[2]=corners[4]=x+half;
        corners[1]=centerY-left;corners[3]=centerY-right;
        corners[5]=centerY+right;corners[7]=centerY+left;
        return Math.max(.28f,1f-.23f*turn-.12f*Math.max(0,abs-1));
    }
    int hit(float x,float y){
        for(int k=0;k<=radius*2;k++){
            int i=ordered(k);
            if(i<0||i>=albums.size())continue;
            project(i);
            if(x<corners[0]||x>corners[2])continue;
            float t=(x-corners[0])/(corners[2]-corners[0]);
            if(Math.abs(y-centerY)<=centerY-(corners[1]+t*(corners[3]-corners[1])))return i;
        }
        return -1;
    }
    int ordered(int k){
        int dir=position>=selected?1:-1;
        return selected+dir*((k%2==1)?(k+1)/2:-k/2);
    }
    protected void onDraw(Canvas canvas){
        if(side<=0)return;
        for(int k=radius*2;k>=0;k--){
            int i=ordered(k);
            if(i<0||i>=albums.size())continue;
            float light=project(i);
            if(corners[2]<0||corners[0]>getWidth())continue;
            Bitmap b=visible.get(i);if(b==null)b=fallback;
            float half=Math.min(b.getWidth(),b.getHeight())*.5f;
            float cx=b.getWidth()*.5f,cy=b.getHeight()*.5f;
            source[0]=source[6]=cx-half;source[2]=source[4]=cx+half;
            source[1]=source[3]=cy-half;source[5]=source[7]=cy+half;
            // Reflect around the bottom edge of the angled sleeve.
            float topL=corners[1],topR=corners[3];
            corners[1]=2*corners[7]-topL;corners[3]=2*corners[5]-topR;
            drawQuad(canvas,b,55);
            corners[1]=topL;corners[3]=topR;
            drawQuad(canvas,b,255);
            if(light<1){
                shade.setColor(Color.argb((int)(255*(1-light)),0,0,0));
                canvas.drawPath(outline,shade);
            }
        }
    }
    void drawQuad(Canvas canvas,Bitmap b,int opacity){
        outline.rewind();outline.moveTo(corners[0],corners[1]);
        for(int k=2;k<8;k+=2)outline.lineTo(corners[k],corners[k+1]);
        outline.close();
        matrix.setPolyToPoly(source,0,corners,0,4);
        canvas.save();canvas.clipPath(outline);
        shade.setColor(Color.BLACK);canvas.drawPath(outline,shade);
        art.setAlpha(opacity);canvas.drawBitmap(b,matrix,art);
        if(opacity<255){
            shade.setShader(fade);canvas.drawPath(outline,shade);shade.setShader(null);
        }
        canvas.restore();
    }
}
