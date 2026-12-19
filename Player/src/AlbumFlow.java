package ca.musicsync.player;

import android.animation.ValueAnimator;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.*;
import android.view.accessibility.*;
import android.view.animation.DecelerateInterpolator;
import android.widget.TextView;
import android.widget.LinearLayout;
import android.widget.ImageButton;
import java.util.*;

// Only the nearby covers are drawn. The same projection drives touch hit testing.
final class AlbumFlow extends View {
    final Player host;
    final ArrayList<List<Playback.Song>> albums;
    final Paint art=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
    final Paint shade=new Paint(Paint.ANTI_ALIAS_FLAG);
    final Matrix matrix=new Matrix();
    final float[] source={0,0,512,0,512,512,0,512},corners=new float[8];
    final Rect crop=new Rect();
    final RectF square=new RectF(0,0,512,512);
    final Bitmap fallback;
    final TextView title;
    final LinearLayout bar;
    final Drawable playMark,pauseMark;
    Drawable feedback;
    int feedbackIndex;
    long feedbackStart;
    final HashMap<Integer,Bitmap> visible=new HashMap<>();
    final Set<Integer> requested=new HashSet<>();
    final GestureDetector gestures;
    final DecelerateInterpolator ease=new DecelerateInterpolator(1.6f);
    ValueAnimator motion;
    float position,side,centerY;
    int selected=-1,radius;
    final LinearGradient fade=new LinearGradient(0,512,0,370,0xc9000000,Color.BLACK,Shader.TileMode.CLAMP);

    AlbumFlow(Player p){
        super(p);
        host=p;
        title=p.text("",17,Player.WHITE,true);
        title.setSingleLine(true);title.setGravity(Gravity.CENTER);
        title.setEllipsize(TextUtils.TruncateAt.MARQUEE);title.setSelected(true);
        title.setMarqueeRepeatLimit(-1);
        p.pad(title,4,5);
        title.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        bar=p.box(true);
        bar.setBackgroundColor(0xe617171b);
        addTrackButton(-1);
        p.stretch(bar,title);
        addTrackButton(1);
        playMark=p.getDrawable(R.drawable.play).mutate();
        pauseMark=p.getDrawable(R.drawable.pause).mutate();
        albums=new ArrayList<>(p.groups.values());
        fallback=BitmapFactory.decodeResource(getResources(),R.drawable.music);
        setBackgroundColor(Color.BLACK);
        setClickable(true);setFocusable(true);
        String initial=p.centeredAlbum!=null?p.centeredAlbum:p.page==Player.DETAIL?p.albumKey:p.service.current.key;
        int start=0;
        for(int n=0;n<albums.size();n++)if(first(n).key.equals(initial)){start=n;break;}
        setPosition(start);
        gestures=new GestureDetector(p,new GestureDetector.SimpleOnGestureListener(){
            public boolean onDown(MotionEvent e){cancelMotion();return true;}
            public boolean onScroll(MotionEvent down,MotionEvent e,float dx,float dy){
                setPosition(position+dx/Math.max(1,side*.50f));
                return true;
            }
            public boolean onFling(MotionEvent down,MotionEvent e,float vx,float vy){
                if(Math.abs(vx)<Math.abs(vy))return false;
                float travel=Math.max(-5f,Math.min(5f,-vx*.14f/Math.max(1,side*.50f)));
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
    boolean currentAlbum(int index){
        Playback service=host.service;
        return service!=null&&(service.foreground||service.ready)&&service.current!=null
            &&first(index).key.equals(service.current.key);
    }
    void addTrackButton(int direction){
        ImageButton button=host.icon(R.drawable.next,direction<0?"Morceau précédent":"Morceau suivant",
            22,0,Player.WHITE,0,()->{
                if(host.service!=null&&host.flow==this)host.service.step(direction);
            });
        if(direction<0)button.setScaleX(-1);
        // Keep the glyph 22 dp wide inside a full-height target.
        host.pad(button,25,0);
        bar.addView(button,new LinearLayout.LayoutParams(host.dp(72),Player.FULL));
    }
    void playbackChanged(){
        Playback service=host.service;
        boolean active=service.playing||service.loading;
        boolean show=service.foreground||service.ready;
        bar.setVisibility(show?VISIBLE:GONE);
        if(show&&!TextUtils.equals(title.getText(),service.current.title))
            title.setText(service.current.title);
        if(service.error!=null){feedback=null;invalidate();}
        String action=currentAlbum(selected)?(active?"Mettre en pause":"Reprendre la lecture"):"Écouter depuis le début";
        setContentDescription(first(selected).album+", "+host.artist(albums.get(selected))+", "+
            (selected+1)+" sur "+albums.size()+". "+action);
    }
    void play(int index){
        if(host.service==null||host.flow!=this)return;
        Playback service=host.service;
        if(currentAlbum(index))service.toggle();
        else service.selectAlbum(first(index));
        if(service.error==null){
            feedback=service.playing||service.loading?playMark:pauseMark;
            feedbackIndex=index;feedbackStart=SystemClock.uptimeMillis();
            invalidate();
        }
        sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_CLICKED);
    }
    public boolean performClick(){super.performClick();play(selected);return true;}
    void setPosition(float value){
        position=Math.max(0,Math.min(albums.size()-1,value));
        int index=Math.round(position);
        if(index!=selected){
            selected=index;
            Playback.Song s=first(index);host.centeredAlbum=s.key;
            playbackChanged();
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
            int size=Math.min(b.getWidth(),b.getHeight());
            int x=(b.getWidth()-size)/2,y=(b.getHeight()-size)/2;
            crop.set(x,y,x+size,y+size);
            // Reflect around the bottom edge of the angled sleeve.
            float topL=corners[1],topR=corners[3];
            corners[1]=2*corners[7]-topL;corners[3]=2*corners[5]-topR;
            drawQuad(canvas,b,true,1);
            corners[1]=topL;corners[3]=topR;
            drawQuad(canvas,b,false,light);
            if(feedback!=null&&i==feedbackIndex)drawFeedback(canvas);
        }
    }
    void drawFeedback(Canvas canvas){
        long age=SystemClock.uptimeMillis()-feedbackStart;
        if(age>=900){feedback=null;return;}
        float alpha=Math.min(1f,(900-age)/250f);
        float x=(corners[0]+corners[2])*.5f;
        float radius=Math.min(side*.16f,(corners[2]-corners[0])*.32f);
        shade.setColor(Color.argb(Math.round(192*alpha),0,0,0));
        canvas.drawCircle(x,centerY,radius,shade);
        int half=Math.round(radius*.55f);
        int cx=Math.round(x),cy=Math.round(centerY);
        feedback.setBounds(cx-half,cy-half,cx+half,cy+half);
        feedback.setAlpha(Math.round(255*alpha));
        feedback.draw(canvas);
        if(age<650)postInvalidateDelayed(650-age);
        else postInvalidateOnAnimation();
    }
    void drawQuad(Canvas canvas,Bitmap b,boolean reflection,float light){
        matrix.setPolyToPoly(source,0,corners,0,4);
        canvas.save();canvas.concat(matrix);
        canvas.drawBitmap(b,crop,square,art);
        if(reflection){
            shade.setColor(Color.BLACK);shade.setShader(fade);
            canvas.drawRect(square,shade);shade.setShader(null);
        }else if(light<1){
            shade.setColor(Color.argb((int)(255*(1-light)),0,0,0));
            canvas.drawRect(square,shade);
        }
        canvas.restore();
    }
}
