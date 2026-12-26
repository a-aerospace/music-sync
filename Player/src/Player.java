package ca.musicsync.player;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.database.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.media.*;
import android.net.Uri;
import android.os.*;
import android.provider.*;
import android.text.*;
import android.util.LruCache;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;
import java.text.Normalizer;

public class Player extends Activity {
    static final int BG=0xff101013, RED=0xffff697e, WHITE=0xfffafafa, DIM=0xffc4c4ce, PANEL=0xff28282f;
    static final int ALBUMS=0, SONGS=1, SEARCH=2, DETAIL=3, NOW=4, WIFI=5, ARTISTS=6, ARTIST=7, QUEUE=8;
    static final int FULL=-1, WRAP=-2;
    static final Uri MUSIC=MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
    final String permission=Build.VERSION.SDK_INT>=33?"android.permission.READ_MEDIA_AUDIO":"android.permission.READ_EXTERNAL_STORAGE";
    final Handler handler=new Handler(Looper.getMainLooper());
    final ExecutorService work=Executors.newSingleThreadExecutor();
    final ExecutorService scans=Executors.newSingleThreadExecutor();
    final LruCache<Uri,Bitmap> covers=new LruCache<Uri,Bitmap>(12*1024*1024){
        protected int sizeOf(Uri key,Bitmap b){return b.getByteCount();}
    };
    final Runnable refresh=()->load();
    final ContentObserver observer=new ContentObserver(handler){
        public void onChange(boolean self){handler.removeCallbacks(refresh);handler.postDelayed(refresh,750);}
    };
    Playback service;
    FrameLayout root;
    boolean landscape;
    String centeredAlbum;
    AlbumFlow flow;
    LinearLayout layout,body,mini,nav;
    FrameLayout pages,contentLayer;
    LinearLayout libraryLayer,libraryBody;
    AbsListView scrolling;
    int page,previous,origin,generation,width,height,columns;
    String albumKey="",query="";
    String artistKey="";
    int artistOrigin=ARTISTS;
    final TreeMap<String,Artist> artists=new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    TextView wifiState,miniTitle,miniArtist,nowTitle,nowArtist,clock,end;
    ImageView miniArt,nowArt;
    ImageButton miniPlay,bigPlay,miniNext,bigNext,shuffle;
    SeekBar progress;
    ListView list;
    TextView queuePosition;
    int queueIndex=-1;
    EditText search;
    boolean observing,loaded,failed,dragging,showKeyboard;
    final LinkedHashMap<String,List<Playback.Song>> groups=new LinkedHashMap<>();
    final ServiceConnection connection=new ServiceConnection(){
        public void onServiceConnected(ComponentName name,IBinder binder){
            service=((Playback.Link)binder).get();service.changed=()->update();load();
        }
        public void onServiceDisconnected(ComponentName name){service=null;draw();}
    };
    int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    LinearLayout box(boolean horizontal){
        LinearLayout l=new LinearLayout(this);
        l.setOrientation(horizontal?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
        l.setGravity(horizontal?Gravity.CENTER_VERTICAL:Gravity.CENTER_HORIZONTAL);return l;
    }
    void add(LinearLayout parent,View child,int gap){
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(FULL,WRAP);p.topMargin=dp(gap);parent.addView(child,p);
    }
    void stretch(LinearLayout parent,View child){
        parent.addView(child,new LinearLayout.LayoutParams(parent.getOrientation()==0?0:FULL,parent.getOrientation()==0?WRAP:0,1));
    }
    void pad(View v,int x,int y){v.setPadding(dp(x),dp(y),dp(x),dp(y));}
    TextView text(String value,int size,int color,boolean bold){
        TextView t=new TextView(this);t.setText(value);t.setTextSize(size);t.setTextColor(color);
        t.setTypeface(Typeface.DEFAULT,bold?Typeface.BOLD:Typeface.NORMAL);t.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        return t;
    }
    TextView limited(TextView t,int lines){t.setMaxLines(lines);t.setEllipsize(TextUtils.TruncateAt.END);return t;}
    GradientDrawable shape(int color,int radius){
        GradientDrawable s=new GradientDrawable();s.setCornerRadius(dp(radius));s.setColor(color);return s;
    }
    void action(View v,String desc,int color,int radius,Runnable run){
        v.setContentDescription(desc);v.setFocusable(true);
        v.setBackground(new RippleDrawable(android.content.res.ColorStateList.valueOf(0x50ffffff),shape(color,radius),null));
        v.setOnClickListener(x->run.run());
    }
    ImageButton icon(int res,String desc,int size,int inset,int tint,int bg,Runnable run){
        ImageButton v=new ImageButton(this);v.setImageResource(res);v.setColorFilter(tint);
        v.setScaleType(ImageView.ScaleType.FIT_CENTER);pad(v,inset,inset);v.setMinimumHeight(dp(size));v.setMinimumWidth(dp(size));
        action(v,desc,bg,size,run);v.setLayoutParams(new LinearLayout.LayoutParams(dp(size),dp(size)));return v;
    }
    TextView button(String label,Runnable run){
        TextView t=text(label,18,BG,true);t.setGravity(Gravity.CENTER);pad(t,12,12);t.setMinHeight(dp(56));
        action(t,label,RED,15,run);return t;
    }
    ImageView art(int size){
        ImageView a=new ImageView(this);a.setScaleType(ImageView.ScaleType.CENTER_CROP);
        a.setBackground(shape(0xff303039,size<70?8:15));a.setClipToOutline(true);
        a.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        a.setLayoutParams(new LinearLayout.LayoutParams(dp(size),dp(size)));return a;
    }
    void cover(ImageView view,Playback.Song s){
        Uri uri=s.uri;
        if(uri.equals(view.getTag()))return;
        view.setTag(uri);Bitmap cached=covers.get(uri);
        if(cached!=null){view.setImageBitmap(cached);return;}
        view.setImageResource(R.drawable.music);
        loadCover(uri,result->{if(result!=null&&uri.equals(view.getTag()))view.setImageBitmap(result);});
    }
    void loadCover(Uri uri,java.util.function.Consumer<Bitmap> done){
        work.execute(()->{
            MediaMetadataRetriever r=new MediaMetadataRetriever();
            Bitmap image=covers.get(uri);
            try{
                if(image==null){
                    r.setDataSource(this,uri);byte[] bytes=r.getEmbeddedPicture();if(bytes==null)return;
                    BitmapFactory.Options o=new BitmapFactory.Options();o.inJustDecodeBounds=true;
                    BitmapFactory.decodeByteArray(bytes,0,bytes.length,o);
                    o.inJustDecodeBounds=false;o.inSampleSize=1;
                    while(Math.max(o.outHeight,o.outWidth)/o.inSampleSize>900)o.inSampleSize*=2;
                    image=BitmapFactory.decodeByteArray(bytes,0,bytes.length,o);
                    if(image!=null)covers.put(uri,image);
                }
            }catch(Exception ignored){}finally{
                try{r.release();}catch(Exception ignored){}
                Bitmap result=image;
                runOnUiThread(()->{if(!isDestroyed())done.accept(result);});
            }
        });
    }
    boolean keyboardVisible;
    static final String MIX_ALL="ca.musicsync.player.SHUFFLE_ALL";
    boolean pendingMix;
    boolean mixRequest(Intent intent){
        return MIX_ALL.equals(intent.getAction()) && (intent.getFlags()&Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)==0;
    }
    protected void onNewIntent(Intent intent){
        super.onNewIntent(intent);
        // Android resumes us after onNewIntent. Let onResume issue the single refresh.
        if(mixRequest(intent))pendingMix=true;
    }
    void pinMix(){
        ShortcutManager manager=getSystemService(ShortcutManager.class);
        try{
            if(manager!=null && manager.isRequestPinShortcutSupported()){
                Bitmap image=Bitmap.createBitmap(324,324,Bitmap.Config.ARGB_8888);
                Canvas canvas=new Canvas(image);
                canvas.drawColor(0xff00695c);
                Drawable arrows=getDrawable(R.drawable.shuffle).mutate();
                arrows.setBounds(50,50,274,274);arrows.draw(canvas);
                ShortcutInfo shortcut=new ShortcutInfo.Builder(this,"shuffle-all")
                    .setShortLabel("Aléatoire").setLongLabel("Toute la musique en aléatoire")
                    .setIcon(Icon.createWithAdaptiveBitmap(image))
                    .setIntent(new Intent(this,Player.class).setAction(MIX_ALL)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_SINGLE_TOP)).build();
                if(manager.requestPinShortcut(shortcut,null))return;
            }
        }catch(RuntimeException e){android.util.Log.w("MusicSync","Shortcut unavailable",e);}
        Toast.makeText(this,"Impossible d’ajouter le raccourci sur cet écran d’accueil.",Toast.LENGTH_LONG).show();
    }
    public void onCreate(Bundle state){
        super.onCreate(state);setVolumeControlStream(AudioManager.STREAM_MUSIC);
        pendingMix=state==null?mixRequest(getIntent()):state.getBoolean("pendingMix");
        width=getResources().getConfiguration().screenWidthDp;height=getResources().getConfiguration().screenHeightDp;
        landscape=getResources().getConfiguration().orientation==android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        if(landscape){
            getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        }
        root=new FrameLayout(this);root.setBackgroundColor(BG);
        if(Build.VERSION.SDK_INT>=30){
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((v,in)->{
                boolean visible=in.isVisible(WindowInsets.Type.ime());
                if(visible!=keyboardVisible){keyboardVisible=visible;v.requestLayout();}
                Insets i=in.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()|WindowInsets.Type.ime());
                if(flow!=null)i=in.getInsets(WindowInsets.Type.displayCutout());
                v.setPadding(i.left,i.top,i.right,i.bottom);return in;});
        }
        setContentView(root);
        layout=new LinearLayout(this){
            @Override protected void onMeasure(int widthSpec,int heightSpec){
                // Hide the controls before LinearLayout allocates the list's remaining height.
                int available=MeasureSpec.getSize(heightSpec);
                boolean typing=page==SEARCH && (Build.VERSION.SDK_INT>=30
                    ?keyboardVisible:available<dp(height)*0.78f);
                if(mini!=null)mini.setVisibility(typing||available<dp(250)?GONE:VISIBLE);
                if(nav!=null)nav.setVisibility(typing?GONE:VISIBLE);
                super.onMeasure(widthSpec,heightSpec);
            }
        };
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setGravity(Gravity.CENTER_HORIZONTAL);
        root.addView(layout);
        if(state!=null){
            page=state.getInt("page");previous=state.getInt("previous");origin=state.getInt("origin");
            albumKey=state.getString("album","");query=state.getString("q","");
            artistKey=state.getString("artist","");artistOrigin=state.getInt("artistOrigin",ARTISTS);
            if(landscape)centeredAlbum=state.getString("centeredAlbum");
        }
        if(Build.VERSION.SDK_INT>=34)registerBackAnimation();
        else if(Build.VERSION.SDK_INT>=33)getOnBackInvokedDispatcher().registerOnBackInvokedCallback(0,()->goBack());
        draw();bindService(new Intent(this,Playback.class),connection,BIND_AUTO_CREATE);
    }
    public void onBackPressed(){goBack();}
    void immersive(){
        if(Build.VERSION.SDK_INT>=30){
            WindowInsetsController controller=getWindow().getInsetsController();
            if(controller==null)return;
            controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            controller.hide(WindowInsets.Type.systemBars()|WindowInsets.Type.ime());
        }else{
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY|
                View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE|View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
    }
    public void onWindowFocusChanged(boolean focused){
        super.onWindowFocusChanged(focused);
        if(focused&&flow!=null)immersive();
    }
    void goBack(){
        if(backMotion!=null)return;
        if(canReveal()){settleBack(true);return;}
        if(flow!=null){moveTaskToBack(true);return;}
        if(page==NOW&&bigPlay!=null){slideDown();return;}
        if(page==NOW||page==WIFI){page=previous;draw();}
        else if(page==DETAIL){page=origin;showKeyboard=false;draw();}
        else if(page==ARTIST){page=artistOrigin;showKeyboard=false;draw();}
        else if(page!=ALBUMS)go(ALBUMS);
        else finish();
    }
    protected void onSaveInstanceState(Bundle b){
        b.putBoolean("pendingMix",pendingMix);
        b.putInt("page",page);b.putInt("previous",previous);b.putInt("origin",origin);
        b.putString("album",albumKey);b.putString("q",query);super.onSaveInstanceState(b);
        b.putString("artist",artistKey);b.putInt("artistOrigin",artistOrigin);
        b.putString("centeredAlbum",centeredAlbum);
    }
    void go(int dest){
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(root.getWindowToken(),0);
        if(dest==NOW&&page==NOW)return;
        if(dest==NOW||dest==WIFI)previous=page;
        if(dest==NOW&&mini!=null){
            showKeyboard=false;
            if(search!=null)search.clearFocus();
            openPlayer(true);
            return;
        }
        if(dest==DETAIL && page!=NOW)origin=page;
        if(dest==ARTIST)artistOrigin=page;
        showKeyboard=dest==SEARCH;
        if(pages!=null&&(dest==ARTIST||dest==DETAIL||dest==WIFI)){
            if(search!=null)search.clearFocus();
            pushPage(dest);
            return;
        }
        page=dest;draw();
    }
    boolean allowed(){return checkSelfPermission(permission)==PackageManager.PERMISSION_GRANTED;}
    void access(){requestPermissions(new String[]{permission},1);}
    public void onRequestPermissionsResult(int req,String[] p,int[] results){
        super.onRequestPermissionsResult(req,p,results);
        if(req==33){draw();return;}
        if(req==2&&Wireless.permissions(this))sync();
        if((!allowed()&&!shouldShowRequestPermissionRationale(permission))||
            (req==2&&!Wireless.permissions(this)&&Build.VERSION.SDK_INT<29&&!shouldShowRequestPermissionRationale("android.permission.WRITE_EXTERNAL_STORAGE"))){
            new AlertDialog.Builder(this).setMessage("Dans les autorisations, activez l’accès à la musique et au stockage.")
                .setPositiveButton("Réglages",(d,w)->startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+getPackageName()))))
                .setNegativeButton("Annuler",null).show();
        }
        load();
    }
    AlertDialog updateDialog;
    boolean waitingForInstall,returningFromInstaller;
    void updatePrompt(String title,String description,String primary,Runnable next,String secondary,Runnable cancel){
        if(isFinishing()||isDestroyed()||Wireless.screen!=this)return;
        if(updateDialog!=null)updateDialog.dismiss();
        ScrollView scroll=new ScrollView(this);
        LinearLayout panel=box(false);panel.setBackgroundColor(BG);pad(panel,20,20);scroll.addView(panel);
        TextView heading=text(title,26,WHITE,true);
        if(Build.VERSION.SDK_INT>=28)heading.setAccessibilityHeading(true);
        add(panel,heading,0);
        add(panel,text(description,20,WHITE,false),14);
        AlertDialog dialog=new AlertDialog.Builder(this).setView(scroll).create();
        TextView yes=button(primary,()->{dialog.dismiss();next.run();});
        yes.setTextSize(21);yes.setMinHeight(dp(64));add(panel,yes,22);
        if(secondary!=null){
            TextView no=button(secondary,dialog::cancel);
            no.setTextSize(20);no.setTextColor(WHITE);no.setBackground(shape(PANEL,15));add(panel,no,12);
        }
        dialog.setOnCancelListener(d->cancel.run());
        dialog.setCanceledOnTouchOutside(false);
        dialog.setOnDismissListener(d->{if(updateDialog==dialog)updateDialog=null;});
        updateDialog=dialog;dialog.show();
    }
    protected void onResume(){
        super.onResume();load();Wireless.screen=this;wifiLabel();showTransfer();
        Updates.resume(this);
        if(Wireless.paired(this)){Wireless.schedule(this);WifiListener.ensure(this);Wireless.start(this,false,null);}
        handler.post(ticker);
    }
    protected void onPause(){handler.removeCallbacks(ticker);if(Wireless.screen==this)Wireless.screen=null;super.onPause();}
    protected void onDestroy(){
        if(expansion!=null)expansion.cancel();
        if(updateDialog!=null)updateDialog.dismiss();
        generation++;handler.removeCallbacksAndMessages(null);
        if(observing)getContentResolver().unregisterContentObserver(observer);
        if(service!=null)service.changed=null;
        unbindService(connection);work.shutdownNow();scans.shutdownNow();super.onDestroy();
    }
    String clean(String s,String fallback){return s==null||s.trim().isEmpty()||"<unknown>".equals(s)?fallback:s;}
    Playback.Song readSong(Cursor c){
        String file=clean(c.getString(4),"Morceau").replaceFirst("[.][^.]+$","");
        return new Playback.Song(ContentUris.withAppendedId(MUSIC,c.getLong(0)),
            clean(c.getString(1),file),clean(c.getString(2),"Artiste inconnu"),clean(c.getString(3),"Album inconnu"),
            c.getString(5),c.getInt(6),c.getInt(7));
    }
    void startShortcutMix(){
        service.shuffleAllNow();
        if(service.current==null)return;
        showKeyboard=false;
        if(search!=null)search.clearFocus();
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(root.getWindowToken(),0);
        // Queue and Wi-Fi are overlays. Minimize back to the underlying library.
        if(page!=NOW && page!=QUEUE && page!=WIFI)previous=page;
        page=NOW;
        // A cold start will draw the player when the library scan completes.
        if(!landscape && !groups.isEmpty())draw();
    }
    void load(){
        if(service==null||isDestroyed())return;
        int ticket=++generation;
        if(!allowed()){draw();return;}
        if(pendingMix && !service.songs.isEmpty()){
            pendingMix=false;
            startShortcutMix();
        }
        final boolean quickStart=pendingMix;
        if(!observing){getContentResolver().registerContentObserver(MUSIC,true,observer);observing=true;}
        scans.execute(()->{
            ArrayList<Playback.Song> found=new ArrayList<>();boolean bad=false;
            String selection=Build.VERSION.SDK_INT>=29?"relative_path LIKE 'Music/%'":"_data LIKE '%/Music/%'";
            try(Cursor c=getContentResolver().query(MUSIC,new String[]{"_id","title","artist","album","_display_name","album_id","track","duration"},
                    selection,null,"album COLLATE NOCASE, album_id, track, title COLLATE NOCASE")){
                if(c==null)bad=true;
                else {
                    if(quickStart && c.getCount()>0 && c.moveToPosition(new Random().nextInt(c.getCount()))){
                        Playback.Song first=readSong(c);
                        runOnUiThread(()->{
                            if(ticket!=generation || service==null || !pendingMix || !allowed())return;
                            pendingMix=false;
                            // library() retains this track and appends the remaining songs shuffled.
                            service.library(Collections.singletonList(first));
                            startShortcutMix();
                        });
                        c.moveToPosition(-1);
                    }
                    while(c.moveToNext())found.add(readSong(c));
                }
            }catch(RuntimeException e){bad=true;}
            final boolean problem=bad;
            runOnUiThread(()->{if(ticket==generation && service!=null){
                loaded=true;failed=problem;
                if(!failed){
                    service.library(found);groups.clear();
                    for(Playback.Song song:found)groups.computeIfAbsent(song.key,k->new ArrayList<>()).add(song);
                    Artist.index(artists,found);
                    if(pendingMix){
                        pendingMix=false;
                        if(found.isEmpty())Toast.makeText(this,"Aucun morceau dans la bibliothèque.",Toast.LENGTH_LONG).show();
                        else startShortcutMix();
                    }
                }
                draw();
            }});
        });
    }

    boolean music(){return allowed()&&service!=null&&service.current!=null;}
    LinearLayout syncPanel;
    ProgressBar syncBar;
    TextView syncCount,syncPercent;
    void makeTransferPanel(){
        syncPanel=box(false);pad(syncPanel,16,7);syncPanel.setBackgroundColor(PANEL);
        LinearLayout row=box(true);
        syncCount=text("",15,WHITE,true);syncPercent=text("",15,RED,true);
        stretch(row,syncCount);row.addView(syncPercent);add(syncPanel,row,0);
        syncBar=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        syncBar.setProgressTintList(android.content.res.ColorStateList.valueOf(RED));
        syncBar.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0xff595966));
        syncBar.setMax(100);syncPanel.addView(syncBar,FULL,dp(14));
    }
    void showTransfer(){
        Wireless.Transfer t=Wireless.transfer;
        syncPanel.setVisibility(t==null?View.GONE:View.VISIBLE);
        if(t==null)return;
        String label=t.done==t.total?"Terminé · "+t.total+" / "+t.total:"Transfert · "+(t.done+1)+" / "+t.total;
        syncCount.setText(label);syncPercent.setText(t.percent+" %");
        syncBar.setProgress(t.percent);
        syncBar.setContentDescription(label);
    }
    void draw(){
        resetBack();
        history.clear();
        if(expansion!=null)expansion.cancel();
        minimizing=checkingSwipe=false;
        swipePanel=null;
        pages=contentLayer=null;libraryLayer=libraryBody=null;scrolling=null;nav=null;
        shuffle=null;
        flow=null;
        layout.removeAllViews();miniPlay=null;mini=null;bigPlay=null;progress=null;list=null;wifiState=null;search=null;dragging=false;
        if(syncPanel==null)makeTransferPanel();
        if(landscape&&allowed()&&!loaded)return;
        if(landscape&&music()&&!groups.isEmpty()){
            flow=new AlbumFlow(this);
            FrameLayout stage=new FrameLayout(this);
            stage.addView(flow,FULL,FULL);
            stage.addView(flow.bar,new FrameLayout.LayoutParams(FULL,WRAP,Gravity.BOTTOM));
            layout.addView(stage,FULL,FULL);
            immersive();root.requestApplyInsets();
            return;
        }
        add(layout,syncPanel,0);showTransfer();
        // Rebuild the underlying page first after a rotation or library refresh.
        boolean restoreQueue=page==QUEUE;
        if(restoreQueue)page=NOW;
        boolean restorePlayer=page==NOW&&music()&&!groups.isEmpty();
        if(restorePlayer)page=previous;
        if(loaded&&((page==DETAIL&&!groups.containsKey(albumKey))||(page==NOW&&!music())))page=ALBUMS;
        if(loaded&&page==ARTIST&&!artists.containsKey(artistKey))page=ARTISTS;
        boolean restoreWifi=page==WIFI;
        if(restoreWifi)page=previous;
        int target=page;
        if(page==DETAIL)page=origin;
        if(page==ARTIST)page=artistOrigin;
        pages=new FrameLayout(this);stretch(layout,pages);
        libraryLayer=box(false);pages.addView(libraryLayer,FULL,FULL);
        contentLayer=new FrameLayout(this){
            @Override protected void onMeasure(int w,int h){
                // Let rows pass behind the floating controls, but leave room to
                // scroll the final row completely above them at any font size.
                if(scrolling!=null&&mini!=null){
                    int inset=0;
                    if(mini.getVisibility()!=GONE){
                        measureChildWithMargins(mini,w,0,h,0);
                        inset=mini.getMeasuredHeight()+dp(13);
                    }
                    int bottom=inset+(scrolling instanceof GridView?dp(6):0);
                    if(scrolling.getPaddingBottom()!=bottom)
                        scrolling.setPadding(scrolling.getPaddingLeft(),scrolling.getPaddingTop(),
                            scrolling.getPaddingRight(),bottom);
                }
                super.onMeasure(w,h);
            }
        };
        stretch(libraryLayer,contentLayer);
        body=libraryBody=box(false);contentLayer.addView(body,FULL,FULL);
        if(!music()||groups.isEmpty()){
            header("Musique",false);
            ScrollView sv=new ScrollView(this);stretch(body,sv);
            LinearLayout empty=box(false);pad(empty,20,12);sv.addView(empty);
            String title=!allowed()?"Votre musique":!loaded?"Chargement…":failed?"Lecture impossible":"Aucun morceau";
            add(empty,text(title,23,WHITE,true),4);
            add(empty,text(!allowed()?"Autorisez l’accès aux morceaux de ce téléphone.":"Ajoutez votre musique depuis votre ordinateur.",17,DIM,false),12);
            if(!allowed())add(empty,button("Autoriser",()->access()),16);
            else if(loaded){add(empty,button("Synchroniser par Wi-Fi",()->go(WIFI)),16);add(empty,button("Actualiser",()->load()),12);}
            page=target;
            if(restoreWifi)pushPage(WIFI);
            return;
        }
        libraryPage();
        if((target==ARTIST||target==DETAIL&&origin==ARTIST)&&artists.containsKey(artistKey))pushPage(ARTIST);
        if(target==DETAIL&&groups.containsKey(albumKey))pushPage(DETAIL);
        miniPlayer();tabs();
        if(restorePlayer){
            previous=page;openPlayer(false);
            if(restoreQueue)pushPage(QUEUE);
        }else update();
        if(restoreWifi)pushPage(WIFI);
    }
    void libraryPage(){
        if(page==DETAIL)detail();
        else if(page==ARTISTS){
            header("Artistes",false);
            SearchResults rows=new SearchResults();
            rows.addArtists(artists.values(),new String[0]);
            songList(rows.items,false,null,rows);
        }
        else if(page==ARTIST){
            Artist artist=artists.get(artistKey);
            header(artist.first.artist,true);
            ArrayList<List<Playback.Song>> selected=new ArrayList<>();
            for(String key:artist.albums)selected.add(groups.get(key));
            albums(selected);
        }
        else if(page==SEARCH)searchPage();
        else if(page==SONGS){header("Morceaux",false);songList(service.songs,false,null);}
        else {header("Albums",false);albums(new ArrayList<>(groups.values()));}
    }

    // Retain only the parent views of the current drill-down. The player and
    // tab bar stay outside the sliding content, even during a cancelled swipe.
    final class ParentPage {
        final int id=page;
        final LinearLayout view=body;
        final ListView rows=list;
        final AbsListView scroll=scrolling;
        final EditText field=search;
        final ImageButton mix=shuffle;
    }
    final Deque<ParentPage> history=new ArrayDeque<>();
    void pushPage(int dest){
        history.push(new ParentPage());
        View under=dest==WIFI?libraryLayer:body;
        under.setVisibility(View.INVISIBLE);
        under.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        page=dest;
        body=box(false);body.setBackgroundColor(BG);
        body.setClickable(true);
        body.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        if(dest==QUEUE){
            pages.addView(body,FULL,FULL);
            header("File d’attente",true);
            queuePosition=text("",15,DIM,true);
            pad(queuePosition,10,0);
            ((LinearLayout)body.getChildAt(0)).addView(queuePosition);
            queueIndex=-1;
            songList(service.queue(),false,null);
            updateQueue();
        }else if(dest==WIFI){
            pages.addView(body,FULL,FULL);
            wifiPage();
        }else{
            libraryBody=body;
            list=null;scrolling=null;search=null;shuffle=null;
            contentLayer.addView(body,mini==null?-1:contentLayer.indexOfChild(mini),
                new FrameLayout.LayoutParams(FULL,FULL));
            libraryPage();
            updateShuffle();
        }
    }
    boolean canReveal(){
        return flow==null&&!history.isEmpty()&&(page==ARTIST||page==DETAIL||page==WIFI||page==QUEUE);
    }
    View behind(){return page==WIFI?libraryLayer:history.peek().view;}
    void popPage(){
        ParentPage parent=history.pop();
        if(page==QUEUE){
            pages.removeView(body);
            queuePosition=null;
        }else if(page==WIFI){
            pages.removeView(body);
            wifiState=syncButton=disconnect=null;instant=null;
        }else contentLayer.removeView(body);
        page=parent.id;body=parent.view;
        if(page!=NOW)libraryBody=body;
        list=parent.rows;scrolling=parent.scroll;search=parent.field;shuffle=parent.mix;
        update();
    }
    void header(String name,boolean nested){
        LinearLayout h=box(true);h.setPadding(dp(nested?4:16),dp(4),dp(6),dp(4));
        if(nested)h.addView(icon(R.drawable.back,"Retour",50,12,RED,0,()->goBack()));
        TextView t=text(name,nested?18:25,WHITE,true);stretch(h,t);
        if((page==SONGS||page==ARTIST)&&music()){
            String artist=page==ARTIST?artistKey:null;
            shuffle=icon(R.drawable.shuffle,"Lecture aléatoire",52,12,RED,0,()->service.toggleShuffle(artist));
            shuffle.setTag(artist);
            h.addView(shuffle);
        }
        if(!nested)h.addView(icon(R.drawable.wifi,"Synchronisation Wi-Fi",52,11,RED,0,()->go(WIFI)));
        add(body,h,0);
    }
    void tabs(){
        nav=box(true);nav.setBackgroundColor(0xff19191e);pad(nav,2,4);
        int[] icons={R.drawable.albums,R.drawable.artists,R.drawable.tracks,R.drawable.search};
        int[] pages={ALBUMS,ARTISTS,SONGS,SEARCH};
        String[] labels={"Albums","Artistes","Titres","Recherche"};
        int selected=page==DETAIL?origin:page;
        if(selected==ARTIST)selected=artistOrigin;
        for(int i=0;i<pages.length;i++){
            int key=pages[i];
            boolean active=selected==key;
            int color=active?RED:DIM;
            LinearLayout item=box(false);pad(item,0,3);item.setMinimumHeight(dp(54));
            ImageView image=new ImageView(this);image.setImageResource(icons[i]);image.setColorFilter(color);item.addView(image,dp(26),dp(26));
            TextView t=text(labels[i],13,color,true);t.setGravity(Gravity.CENTER);item.addView(t);
            action(item,labels[i],0,10,()->go(key));item.setSelected(active);
            float weight=Math.max(dp(52),t.getPaint().measureText(labels[i])+dp(6));
            nav.addView(item,new LinearLayout.LayoutParams(0,WRAP,weight));
        }
        add(libraryLayer,nav,0);
    }
    void miniPlayer(){
        mini=box(true);pad(mini,8,7);mini.setBackground(shape(PANEL,15));
        LinearLayout info=box(true);miniArt=art(46);info.addView(miniArt);
        LinearLayout lines=box(false);pad(lines,8,0);
        miniTitle=limited(text("",16,WHITE,true),1);miniArtist=limited(text("",14,DIM,false),1);
        add(lines,miniTitle,0);add(lines,miniArtist,0);stretch(info,lines);
        action(info,"Ouvrir le lecteur",0,10,()->go(NOW));info.setMinimumHeight(dp(50));stretch(mini,info);
        miniPlay=icon(R.drawable.play,"Lecture",50,12,WHITE,0,()->service.toggle());mini.addView(miniPlay);
        miniNext=icon(R.drawable.next,"Morceau suivant",50,11,WHITE,0,()->service.step(1));
        mini.addView(miniNext);
        mini.setClickable(true);
        mini.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        FrameLayout.LayoutParams p=new FrameLayout.LayoutParams(FULL,WRAP,Gravity.BOTTOM);
        p.setMargins(dp(10),0,dp(10),dp(8));contentLayer.addView(mini,p);
    }
    String artist(List<Playback.Song> group){
        String name=group.get(0).artist;
        for(Playback.Song s:group)if(!s.artist.equals(name))return "Artistes variés";
        return name;
    }
    void albums(ArrayList<List<Playback.Song>> albums){
        GridView grid=new GridView(this);
        scrolling=grid;
        float scale=getResources().getConfiguration().fontScale;
        columns=albums.size()==1?1:Math.max(1,Math.min(5,(int)((width-16)/Math.max(145,115*scale))));
        grid.setNumColumns(columns);grid.setHorizontalSpacing(dp(14));grid.setVerticalSpacing(dp(18));
        pad(grid,16,6);grid.setClipToPadding(false);
        int side=Math.min((width-32-14*(columns-1))/columns,columns==1?Math.max(148,Math.min(360,height-335)):280);
        grid.setAdapter(new BaseAdapter(){
            public int getCount(){return albums.size();}
            public Object getItem(int i){return albums.get(i);}
            public long getItemId(int i){return i;}
            public View getView(int i,View old,ViewGroup parent){
                List<Playback.Song> group=albums.get(i);Playback.Song first=group.get(0);
                LinearLayout cell=box(false);
                ImageView cover=art(side);cover(cover,first);cell.addView(cover);
                TextView name=text(first.album,columns==1?18:16,WHITE,true);
                TextView who=text(artist(group),columns==1?16:14,DIM,false);
                if(columns==1){name.setGravity(Gravity.CENTER);who.setGravity(Gravity.CENTER);}
                else{limited(name,2);limited(who,1);}
                add(cell,name,8);add(cell,who,1);
                cell.setContentDescription(first.album+", "+artist(group)+", "+group.size()+" titres");
                return cell;
            }
        });
        grid.setOnItemClickListener((p,v,i,id)->{albumKey=albums.get(i).get(0).key;go(DETAIL);});
        stretch(body,grid);
    }
    void detail(){
        List<Playback.Song> items=groups.get(albumKey);
        Playback.Song first=items.get(0);header("Album",true);
        LinearLayout intro=box(false);pad(intro,14,8);
        LinearLayout summary=box(true);
        ImageView a=art(Math.min(94,width/4));cover(a,first);summary.addView(a);
        LinearLayout words=box(false);words.setPadding(dp(12),0,0,0);
        add(words,text(first.album,16,WHITE,true),0);
        add(words,text(artist(items),15,RED,false),4);
        stretch(summary,words);add(intro,summary,0);
        LinearLayout bar=(LinearLayout)body.getChildAt(0);
        bar.setPadding(dp(4),dp(5),dp(12),dp(5));
        bar.addView(icon(R.drawable.play,"Écouter cet album",48,11,BG,RED,()->{service.selectAlbum(first);go(NOW);}));
        songList(items,true,intro);
    }
    void songList(List<Playback.Song> items,boolean numbered,View intro){
        songList(items,numbered,intro,null);
    }
    void songList(List<Playback.Song> items,boolean numbered,View intro,SearchResults results){
        list=new ListView(this);list.setDivider(new ColorDrawable(0xff35353c));list.setDividerHeight(dp(1));
        if(page!=QUEUE)scrolling=list;
        list.setClipToPadding(false);
        boolean searching=page==SEARCH;
        if(intro!=null)list.addHeaderView(intro,null,false);
        list.setAdapter(new BaseAdapter(){
            public int getCount(){return items.size();}
            public Object getItem(int i){return items.get(i);}
            public long getItemId(int i){return i;}
            public View getView(int i,View old,ViewGroup parent){
                Playback.Song s=items.get(i);boolean current=service!=null&&service.current!=null&&s.uri.equals(service.current.uri);
                LinearLayout row=box(true);pad(row,12,9);row.setMinimumHeight(dp(60));
                if(results!=null&&i<results.artistCount){
                    Artist artist=artists.get(s.artist.trim());
                    int n=artist.albums.size();
                    String count=n+(n==1?" album":" albums");
                    ImageView portrait=Portraits.circle(Player.this,dp(56));
                    portrait.setBackground(shape(PANEL,28));row.addView(portrait);
                    if(!Portraits.bind(portrait,s.artist.trim()))cover(portrait,s);
                    LinearLayout labels=box(false);pad(labels,12,0);
                    add(labels,text(s.artist,18,WHITE,true),0);
                    add(labels,text(searching?"Artiste · "+count:count,15,searching?RED:DIM,false),2);
                    stretch(row,labels);
                    ImageView arrow=new ImageView(Player.this);
                    arrow.setImageResource(R.drawable.back);arrow.setRotation(180);arrow.setColorFilter(DIM);
                    row.addView(arrow,dp(22),dp(22));
                    row.setContentDescription("Ouvrir l’artiste "+s.artist+", "+count);
                    return row;
                }
                if(results!=null&&i<results.artistCount+results.albumCount){
                    List<Playback.Song> group=groups.get(s.key);
                    String who=artist(group);
                    ImageView image=art(68);cover(image,s);row.addView(image);
                    LinearLayout labels=box(false);pad(labels,12,0);
                    add(labels,text("Album",15,RED,true),0);
                    add(labels,text(s.album,18,WHITE,true),2);
                    add(labels,text(who,16,DIM,false),2);
                    stretch(row,labels);
                    ImageView arrow=new ImageView(Player.this);
                    arrow.setImageResource(R.drawable.back);arrow.setRotation(180);arrow.setColorFilter(DIM);
                    row.addView(arrow,dp(22),dp(22));
                    row.setContentDescription("Ouvrir l’album "+s.album+", "+who+", "+group.size()+" titres");
                    return row;
                }
                if(numbered){
                    int n=s.track%1000;
                    TextView index=text(""+(n>0?n:i+1),16,DIM,false);index.setGravity(Gravity.CENTER);row.addView(index,dp(38),WRAP);
                }else{ImageView image=art(48);cover(image,s);row.addView(image);}
                LinearLayout labels=box(false);pad(labels,10,0);
                add(labels,text(s.title,17,current?RED:WHITE,true),0);
                if(!numbered)add(labels,text(s.artist,15,DIM,false),1);
                stretch(row,labels);
                ImageView symbol=new ImageView(Player.this);
                symbol.setImageResource(current&&service.playing?R.drawable.bars:R.drawable.play);
                symbol.setColorFilter(current?RED:DIM);row.addView(symbol,dp(20),dp(20));
                row.setContentDescription("Écouter "+s.title+", "+s.artist+", "+s.album);
                return row;
            }
        });
        if(results!=null)list.setOnItemLongClickListener((p,v,i,id)->{
            if(i>=results.artistCount)return false;
            Object source=((ViewGroup)v).getChildAt(0).getTag();
            if(!(source instanceof String))return false;
            try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse((String)source)));}
            catch(ActivityNotFoundException ignored){}
            return true;
        });
        list.setOnItemClickListener((p,v,i,id)->{
            int index=i-(intro==null?0:1);if(index<0)return;
            if(page==QUEUE){
                // Jump within the existing order, without re-shuffling or leaving the album.
                service.startSong(items.get(index));
                goBack();
                return;
            }
            if(results!=null&&index<results.artistCount){
                artistKey=items.get(index).artist.trim();go(ARTIST);return;
            }
            if(results!=null&&index<results.artistCount+results.albumCount){
                albumKey=items.get(index).key;go(DETAIL);return;
            }
            if(numbered)service.selectAlbum(items.get(index));else service.select(items.get(index));
            go(NOW);
        });
        stretch(body,list);
    }
    static String fold(String value){
        return Normalizer.normalize(value.toLowerCase(Locale.FRENCH),Normalizer.Form.NFD)
            .replaceAll("\\p{M}+","").replace("œ","oe").replace("’","'");
    }
    static final class Artist {
        final Playback.Song first;
        final Set<String> albums=new LinkedHashSet<>();
        Artist(Playback.Song song){first=song;}
        static void index(Map<String,Artist> artists,List<Playback.Song> songs){
            artists.clear();
            for(Playback.Song song:songs)
                artists.computeIfAbsent(song.artist.trim(),k->new Artist(song)).albums.add(song.key);
        }
    }
    static final class SearchResults {
        final ArrayList<Playback.Song> items=new ArrayList<>();
        int artistCount,albumCount;
        void addArtists(Collection<Artist> artists,String[] words){
            for(Artist artist:artists)
                if(matches(artist.first.artistText,words))items.add(artist.first);
            items.sort(Comparator.comparing(s->s.artistText));
            artistCount=items.size();
        }
        static boolean matches(String value,String[] words){
            for(String word:words)if(!value.contains(word))return false;
            return true;
        }
        void filter(String query,List<Playback.Song> songs,Collection<Artist> artists){
            items.clear();artistCount=0;
            String term=fold(query.trim());
            String[] words=term.split("\\s+");
            Set<String> albums=new HashSet<>();
            if(!term.isEmpty()){
                addArtists(artists,words);
                for(Playback.Song s:songs)
                    if(matches(s.albumText,words)&&albums.add(s.key))items.add(s);
            }
            albumCount=items.size()-artistCount;
            for(Playback.Song s:songs)
                if(!albums.contains(s.key)&&matches(s.searchText,words)
                    &&(term.isEmpty()||!matches(s.artistText,words)||matches(s.titleText,words)))items.add(s);
        }
    }
    void searchPage(){
        LinearLayout field=box(true);field.setBackground(shape(PANEL,14));
        ImageView lens=new ImageView(this);lens.setImageResource(R.drawable.search);lens.setColorFilter(DIM);pad(lens,8,0);field.addView(lens,dp(40),dp(48));
        search=new EditText(this);search.setHint("Rechercher");search.setContentDescription("Rechercher un titre, un album ou un artiste");
        search.setHintTextColor(DIM);search.setTextColor(WHITE);search.setTextSize(17);search.setSingleLine();
        search.setBackground(null);search.setMinHeight(dp(54));search.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        search.setText(query);search.setSelection(query.length());stretch(field,search);
        field.addView(icon(R.drawable.clear,"Effacer et fermer le clavier",48,13,DIM,0,()->{
            showKeyboard=false;
            search.setText("");
            getSystemService(InputMethodManager.class).hideSoftInputFromWindow(search.getWindowToken(),0);
            field.setFocusableInTouchMode(true);
            field.requestFocus();
        }));
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(FULL,WRAP);params.setMargins(dp(12),dp(10),dp(12),dp(8));body.addView(field,params);
        TextView empty=text("Aucun résultat",18,DIM,false);pad(empty,14,14);add(body,empty,0);
        SearchResults hits=new SearchResults();songList(hits.items,false,null,hits);list.setEmptyView(empty);
        Runnable filter=()->{
            query=search.getText().toString();
            hits.filter(query,service.songs,artists.values());
            ((BaseAdapter)list.getAdapter()).notifyDataSetChanged();list.setSelection(0);
        };
        search.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int i,int n,int a){}
            public void onTextChanged(CharSequence s,int i,int n,int a){}
            public void afterTextChanged(Editable s){if(page==SEARCH && search!=null)filter.run();}
        });
        filter.run();
        search.setOnEditorActionListener((v,x,e)->{getSystemService(InputMethodManager.class).hideSoftInputFromWindow(v.getWindowToken(),0);return true;});
        if(showKeyboard){
            EditText input=search;
            input.requestFocus();
            input.post(()->{
                if(showKeyboard && input==search && input.hasFocus()){
                    showKeyboard=false;
                    getSystemService(InputMethodManager.class).showSoftInput(input,0);
                }
            });
        }
    }

    boolean edgeCandidate,edgeDragging,systemBack;
    float edgeX,edgeY;
    long edgeStart;
    ValueAnimator backMotion;
    void resetBack(){
        edgeCandidate=edgeDragging=systemBack=false;
        if(backMotion!=null){
            backMotion.removeAllListeners();
            backMotion.cancel();backMotion=null;
        }
    }
    void revealBack(float amount){
        View parent=behind();
        parent.setVisibility(View.VISIBLE);
        float width=body.getWidth(),x=Math.min(width,Math.max(0,amount));
        parent.setTranslationX((x-width)*.18f);
        body.setTranslationX(x);
    }
    void settleBack(boolean commit){
        if(!canReveal()||backMotion!=null)return;
        edgeDragging=edgeCandidate=false;
        float from=body.getTranslationX(),to=commit?body.getWidth():0;
        backMotion=ValueAnimator.ofFloat(from,to);
        backMotion.setDuration(Math.max(95,Math.round(245*Math.abs(to-from)/Math.max(1,body.getWidth()))));
        backMotion.setInterpolator(new android.view.animation.DecelerateInterpolator(1.4f));
        backMotion.addUpdateListener(a->revealBack(from+(to-from)*a.getAnimatedFraction()));
        backMotion.addListener(new AnimatorListenerAdapter(){
            @Override public void onAnimationEnd(Animator a){
                backMotion=null;
                View parent=behind();
                parent.setTranslationX(0);
                body.setTranslationX(0);
                if(commit){
                    parent.setVisibility(View.VISIBLE);
                    parent.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
                    popPage();
                }else parent.setVisibility(View.INVISIBLE);
            }
        });
        backMotion.start();
    }
    // Android 14+ may take over touch events at the system navigation edge.
    @android.annotation.TargetApi(34)
    void registerBackAnimation(){
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(0,new android.window.OnBackAnimationCallback(){
            public void onBackStarted(android.window.BackEvent event){
                systemBack=canReveal()&&backMotion==null&&event.getSwipeEdge()==android.window.BackEvent.EDGE_LEFT;
                if(systemBack){edgeCandidate=edgeDragging=false;revealBack(0);}
            }
            public void onBackProgressed(android.window.BackEvent event){
                if(systemBack)revealBack(body.getWidth()*event.getProgress());
            }
            public void onBackCancelled(){
                if(systemBack){systemBack=false;settleBack(false);}
            }
            public void onBackInvoked(){systemBack=false;goBack();}
        });
    }
    boolean edgeTouch(MotionEvent e){
        int action=e.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){
            edgeX=e.getX();edgeY=e.getY();
            edgeStart=e.getEventTime();
            edgeCandidate=canReveal()&&edgeX<=dp(36);
            if(edgeCandidate&&page!=WIFI&&page!=QUEUE&&mini!=null){
                mini.getLocationInWindow(edgeLocation);
                edgeCandidate=edgeY<edgeLocation[1];
            }
        }
        if(!edgeCandidate&&!edgeDragging)return false;
        float dx=e.getX()-edgeX,dy=Math.abs(e.getY()-edgeY);
        if(e.getPointerCount()>1||action==MotionEvent.ACTION_CANCEL){
            edgeCandidate=false;
            if(!edgeDragging)return false;
            settleBack(false);return true;
        }
        if(edgeCandidate){
            int slop=ViewConfiguration.get(this).getScaledTouchSlop();
            if(Math.max(Math.abs(dx),dy)<=slop&&action!=MotionEvent.ACTION_UP)return false;
            edgeCandidate=false;
            if(dx<=slop||dx<dy*1.3f)return false;
            edgeDragging=true;
            MotionEvent cancel=MotionEvent.obtain(e);
            cancel.setAction(MotionEvent.ACTION_CANCEL);
            super.dispatchTouchEvent(cancel);cancel.recycle();
        }
        revealBack(dx);
        if(action==MotionEvent.ACTION_UP){
            long ms=e.getEventTime()-edgeStart;
            settleBack(dx>=body.getWidth()*.32f||(ms>0&&dx>=dp(48)&&dx*1000>dp(650)*ms));
        }
        return true;
    }
    final int[] edgeLocation=new int[2];
    float swipeX,swipeY;
    boolean checkingSwipe,minimizing;
    View swipePanel;
    final Rect bannerBounds=new Rect();
    float collapsed;
    @Override public boolean dispatchTouchEvent(MotionEvent event){
        if(expansion!=null||backMotion!=null)return true;
        if(!systemBack&&edgeTouch(event))return true;
        int action=event.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){
            checkingSwipe=!landscape&&page==NOW&&bigPlay!=null;
            swipePanel=checkingSwipe?body:null;
            minimizing=false;
            swipeX=event.getX();swipeY=event.getY();
        }
        if(event.getPointerCount()>1||body!=swipePanel)checkingSwipe=false;
        float dy=event.getY()-swipeY;
        if(checkingSwipe&&(action==MotionEvent.ACTION_MOVE||action==MotionEvent.ACTION_UP)){
            float dx=Math.abs(event.getX()-swipeX);
            int slop=ViewConfiguration.get(this).getScaledTouchSlop();
            if(dx>slop||Math.abs(dy)>slop){
                checkingSwipe=false;
                if(dy>dx*1.3f){
                    // Cancel the original control before it can click or commit a seek.
                    minimizing=true;
                    measureBanner();
                    MotionEvent cancel=MotionEvent.obtain(event);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    super.dispatchTouchEvent(cancel);
                    cancel.recycle();
                    position();
                }
            }
        }
        if(minimizing){
            if(body==swipePanel)movePanel(Math.max(0,Math.min(1,dy/Math.max(1,bannerBounds.top))));
            if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL){
                minimizing=false;
                if(body==swipePanel){
                    if(action==MotionEvent.ACTION_UP&&dy>=dp(40))slideDown();
                    else settlePanel(false);
                }
                swipePanel=null;
            }
            return true;
        }
        return super.dispatchTouchEvent(event);
    }

    ValueAnimator expansion;
    void measureBanner(){
        mini.getDrawingRect(bannerBounds);
        pages.offsetDescendantRectToMyCoords(mini,bannerBounds);
        if(mini.getVisibility()!=View.VISIBLE||bannerBounds.isEmpty())
            bannerBounds.set(0,pages.getHeight(),pages.getWidth(),pages.getHeight());
    }
    // Both layouts stay measured. Draw each shared element once along the same
    // path for opening, dragging, settling and cancelling a swipe.
    final class PlayerSheet extends LinearLayout {
        final Rect small=new Rect(),large=new Rect();
        final Paint surface=new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path corners=new Path();
        View header,elapsed,previousButton;
        boolean expandOnLayout;
        PlayerSheet(boolean animate){
            super(Player.this);
            expandOnLayout=animate;
            setOrientation(VERTICAL);
            setGravity(Gravity.CENTER_HORIZONTAL);
        }
        @Override protected void onLayout(boolean changed,int l,int t,int r,int b){
            super.onLayout(changed,l,t,r,b);
            if(this!=body)return;
            // Wait for the selected track's labels and the banner under a closing
            // search keyboard to be laid out before drawing the first frame.
            if(expandOnLayout){
                expandOnLayout=false;
                if(!ValueAnimator.areAnimatorsEnabled()||mini.getVisibility()!=VISIBLE)return;
                measureBanner();
                movePanel(1);
                settlePanel(false);
            }else if(changed&&expansion!=null)measureBanner();
        }
        float mix(float a,float b,float t){return a+(b-a)*t;}
        float phase(float t,float start,float end){
            float f=Math.max(0,Math.min(1,(t-start)/(end-start)));
            return f*f*(3-2*f);
        }
        void bounds(View v,Rect rect){
            v.getDrawingRect(rect);
            pages.offsetDescendantRectToMyCoords(v,rect);
        }
        void drawAt(Canvas c,View v,float x,float y,float scale,float opacity){
            if(opacity<=0)return;
            int save=c.save();
            c.translate(x,y);
            c.scale(scale,scale);
            if(opacity<1)c.saveLayerAlpha(0,0,v.getWidth(),v.getHeight(),Math.round(255*opacity));
            v.draw(c);
            c.restoreToCount(save);
        }
        void reveal(Canvas c,View v,float opacity){
            if(opacity<=0)return;
            bounds(v,large);
            int save=c.save();
            // Direct drawing skips the parent transform that mirrors Previous.
            if(v==previousButton)c.scale(-1,1,large.exactCenterX(),large.exactCenterY());
            drawAt(c,v,large.left,large.top,1,opacity);
            c.restoreToCount(save);
        }
        void label(Canvas c,TextView from,TextView to,float t,float blend){
            bounds(from,small);bounds(to,large);
            float x=mix(small.left,large.left,t);
            float y=mix(small.top+from.getBaseline(),large.top+to.getBaseline(),t);
            float size=mix(from.getTextSize(),to.getTextSize(),t);
            float a=size/from.getTextSize(),b=size/to.getTextSize();
            // Keep the baseline steady as a compact ellipsis becomes a wrapped title.
            float split=0;
            if(blend>0&&blend<1&&from.getLayout()!=null&&from.getLayout().getEllipsisCount(0)>0){
                Layout line=from.getLayout();
                split=line.getPrimaryHorizontal(line.getEllipsisStart(0))*a;
            }
            int save=c.save();
            if(split>0)c.clipRect(0,0,x+split,getHeight());
            drawAt(c,from,x,y-from.getBaseline()*a,a,1-blend);
            c.restoreToCount(save);
            drawAt(c,to,x,y-to.getBaseline()*b,b,blend);
        }
        void control(Canvas c,ImageButton from,ImageButton to,float t,boolean play){
            bounds(from,small);bounds(to,large);
            float x=mix(small.exactCenterX(),large.exactCenterX(),t);
            float y=mix(small.exactCenterY(),large.exactCenterY(),t);
            float size=mix(small.width(),large.width(),t);
            float blend=play?phase(t,.15f,.65f):1;
            drawAt(c,from,x-size/2,y-size/2,size/small.width(),1-blend);
            drawAt(c,to,x-size/2,y-size/2,size/large.width(),blend);
        }
        @Override protected void dispatchDraw(Canvas c){
            if(collapsed==0||bannerBounds.isEmpty()){
                c.drawColor(BG);
                super.dispatchDraw(c);
                return;
            }
            float t=1-collapsed;
            float left=bannerBounds.left*collapsed,top=bannerBounds.top*collapsed;
            float right=mix(bannerBounds.right,getWidth(),t);
            float bottom=mix(bannerBounds.bottom,getHeight(),t);
            float radius=dp(15)*collapsed;
            surface.setColor(Color.rgb(Math.round(mix(Color.red(PANEL),Color.red(BG),t)),
                Math.round(mix(Color.green(PANEL),Color.green(BG),t)),
                Math.round(mix(Color.blue(PANEL),Color.blue(BG),t))));
            c.drawRoundRect(left,top,right,bottom,radius,radius,surface);
            int save=c.save();
            c.clipRect(left,top,right,bottom);
            bounds(miniArt,small);bounds(nowArt,large);
            // Lift the cover above the compact text before growing it across the row.
            float grow=Math.max(0,(t-.2f)/.8f);
            float size=mix(small.width(),large.width(),grow);
            float x=mix(small.left,large.left,grow),y=mix(small.top,large.top,t);
            float r=mix(dp(8),dp(15),grow);
            int artSave=c.save();
            corners.rewind();
            corners.addRoundRect(x,y,x+size,y+size,r,r,Path.Direction.CW);
            c.clipPath(corners);
            drawAt(c,nowArt,x,y,size/large.width(),1);
            c.restoreToCount(artSave);
            float blend=phase(t,.7f,.93f);
            label(c,miniTitle,nowTitle,grow,blend);
            label(c,miniArtist,nowArtist,grow,blend);
            control(c,miniPlay,bigPlay,t,true);
            control(c,miniNext,bigNext,t,false);
            float extra=phase(t,.74f,1);
            int headerSave=c.save();
            c.translate(0,top);
            reveal(c,header,extra);
            c.restoreToCount(headerSave);
            reveal(c,progress,extra);
            reveal(c,elapsed,extra);
            reveal(c,previousButton,extra);
            c.restoreToCount(save);
        }
    }
    void movePanel(float fraction){
        collapsed=fraction;
        mini.setAlpha(fraction==0?1:0);
        body.invalidate();
    }
    void settlePanel(boolean close){
        float target=close?1:0;
        float distance=Math.abs(target-collapsed);
        if(distance==0||!ValueAnimator.areAnimatorsEnabled()){
            if(close)finishClose();else movePanel(0);
            return;
        }
        expansion=ValueAnimator.ofFloat(collapsed,target);
        expansion.setDuration(Math.max(100,Math.round(320*distance)));
        expansion.setInterpolator(new android.view.animation.PathInterpolator(.25f,.1f,.25f,1));
        float from=collapsed;
        expansion.addUpdateListener(a->movePanel(from+(target-from)*a.getAnimatedFraction()));
        expansion.addListener(new AnimatorListenerAdapter(){
            @Override public void onAnimationCancel(Animator a){expansion=null;}
            @Override public void onAnimationEnd(Animator a){
                if(expansion!=a)return;
                expansion=null;
                if(close)finishClose();
            }
        });
        expansion.start();
    }

    void openPlayer(boolean animate){
        collapsed=0;
        page=NOW;
        libraryLayer.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        body=new PlayerSheet(animate);
        body.setClickable(true);
        body.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        pages.addView(body,FULL,FULL);
        now();
    }
    void slideDown(){
        if(page!=NOW||bigPlay==null)return;
        if(expansion!=null)expansion.cancel();
        measureBanner();
        settlePanel(true);
    }
    void finishClose(){
        mini.setAlpha(1);
        pages.removeView(body);
        body=libraryBody;page=previous;
        bigPlay=bigNext=null;progress=null;nowArt=null;nowTitle=nowArtist=clock=end=null;
        libraryLayer.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
    }

    void now(){
        PlayerSheet sheet=(PlayerSheet)body;
        LinearLayout top=box(true);
        sheet.header=top;
        top.addView(icon(R.drawable.down,"Réduire le lecteur",52,12,WHITE,0,this::slideDown));
        TextView caption=text("À l’écoute",16,WHITE,true);caption.setGravity(Gravity.CENTER);stretch(top,caption);
        top.addView(icon(R.drawable.queue,"File d’attente",52,13,RED,0,()->pushPage(QUEUE)));
        add(body,top,0);
        ScrollView content=new ScrollView(this){
            @Override protected void onMeasure(int w,int h){
                super.onMeasure(w,h);
                View panel=getChildAt(0);
                View cover=((ViewGroup)panel).getChildAt(0);
                ViewGroup.LayoutParams size=cover.getLayoutParams();
                int labels=panel.getMeasuredHeight()-cover.getMeasuredHeight();
                int side=Math.min(dp(390),Math.min(getMeasuredWidth()-dp(40),
                    Math.max(dp(115),getMeasuredHeight()-labels)));
                if(side>0&&side!=size.height){
                    size.width=size.height=side;
                    cover.forceLayout();panel.forceLayout();
                    super.onMeasure(w,h);
                }
            }
        };stretch(body,content);
        LinearLayout panel=box(false);pad(panel,20,4);content.addView(panel);
        nowArt=art(Math.min(width-40,Math.max(115,Math.min(height-338,390))));panel.addView(nowArt);
        nowTitle=text("",21,WHITE,true);nowTitle.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(panel,nowTitle,14);nowArtist=text("",17,RED,false);add(panel,nowArtist,1);
        LinearLayout bottom=box(false);pad(bottom,14,6);
        progress=new SeekBar(this);progress.setContentDescription("Position dans le morceau");
        progress.setPadding(dp(8),0,dp(8),0);bottom.addView(progress,FULL,dp(48));
        progress.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar b,int n,boolean user){
                if(user&&service.ready){clock.setText(time(n));if(!dragging)service.player.seekTo(n);}
            }
            public void onStartTrackingTouch(SeekBar b){dragging=true;}
            public void onStopTrackingTouch(SeekBar b){dragging=false;if(!minimizing&&service.ready)service.player.seekTo(b.getProgress());}
        });
        LinearLayout timeRow=box(true);clock=text("",13,DIM,false);end=text("",13,DIM,false);stretch(timeRow,clock);timeRow.addView(end);
        sheet.elapsed=timeRow;
        add(bottom,timeRow,0);
        LinearLayout controls=box(true);controls.setGravity(Gravity.CENTER);
        ImageButton prev=icon(R.drawable.next,"Morceau précédent",68,16,WHITE,0,()->service.step(-1));prev.setScaleX(-1);
        sheet.previousButton=prev;
        controls.addView(prev);controls.addView(new Space(this),dp(12),1);
        bigPlay=icon(R.drawable.play,"Lecture",76,18,BG,RED,()->service.toggle());controls.addView(bigPlay);
        bigNext=icon(R.drawable.next,"Morceau suivant",68,16,WHITE,0,()->service.step(1));
        controls.addView(new Space(this),dp(12),1);controls.addView(bigNext);
        add(bottom,controls,4);add(body,bottom,0);update();
    }
    String time(int ms){return String.format(Locale.CANADA_FRENCH,"%d:%02d",ms/60000,ms/1000%60);}
    void position(){
        if(progress==null||service==null||dragging)return;
        int duration=service.ready?service.player.getDuration():service.current==null?0:service.current.duration,at=service.ready?service.player.getCurrentPosition():0;
        progress.setEnabled(service.ready&&duration>0);progress.setMax(Math.max(1,duration));progress.setProgress(at);
        clock.setText(time(at));end.setText(duration>0?time(duration):"—");
    }
    final Runnable ticker=new Runnable(){public void run(){position();handler.postDelayed(this,750);}};
    void updateQueue(){
        if(page!=QUEUE||queuePosition==null)return;
        int index=service.index();
        queuePosition.setText((index+1)+" / "+service.queue().size());
        if(queueIndex!=index&&index>=0)list.setSelection(index);
        queueIndex=index;
    }
    void updateShuffle(){
        if(shuffle!=null){
            String artist=(String)shuffle.getTag();
            boolean enabled=service.shuffling(artist);
            shuffle.setSelected(enabled);
            shuffle.setColorFilter(enabled?BG:RED);
            shuffle.setBackground(new RippleDrawable(android.content.res.ColorStateList.valueOf(0x50ffffff),
                shape(enabled?RED:0,26),null));
            String label=enabled?"Désactiver la lecture aléatoire":"Lecture aléatoire";
            shuffle.setContentDescription(artist==null?label:label+" · "+artist);
        }
    }
    void update(){
        if(!music())return;
        if(flow!=null)flow.playbackChanged();
        updateShuffle();
        updateQueue();
        Playback.Song s=service.current;
        boolean active=service.playing||service.loading;
        for(ImageButton toggle:new ImageButton[]{miniPlay,bigPlay})
            if(toggle!=null){toggle.setImageResource(active?R.drawable.pause:R.drawable.play);toggle.setContentDescription(active?"Pause":"Lecture");}
        if(mini!=null){
            miniTitle.setText(s.title);miniArtist.setText(s.artist);cover(miniArt,s);
            mini.getChildAt(0).setContentDescription("Ouvrir le lecteur, "+s.title+", "+s.artist);
        }
        if(list!=null)list.invalidateViews();
        if(bigPlay!=null){
            nowTitle.setText(s.title);nowArtist.setText(s.artist);cover(nowArt,s);position();
        }
        if(service.error!=null)Toast.makeText(this,service.error,Toast.LENGTH_LONG).show();
    }
    TextView syncButton,disconnect;
    Switch instant;
    void wifiPage(){
        header("Wi-Fi",true);
        ScrollView scroll=new ScrollView(this);stretch(body,scroll);
        LinearLayout box=box(false);pad(box,16,8);scroll.addView(box);
        add(box,text("Connectez le téléphone et le PC au même réseau. La musique se synchronise automatiquement après le jumelage.",16,DIM,false),4);
        wifiState=text("",18,WHITE,true);wifiState.setTextIsSelectable(true);add(box,wifiState,16);
        syncButton=button("",()->sync());add(box,syncButton,18);
        instant=new Switch(this);
        instant.setText("Synchro immédiate");
        instant.setTextSize(16);instant.setTextColor(WHITE);instant.setMinHeight(dp(62));
        instant.setSwitchPadding(dp(10));instant.setChecked(Wireless.prefs(this).getBoolean("instant",true));
        instant.setOnCheckedChangeListener((v,checked)->{
            Wireless.prefs(this).edit().putBoolean("instant",checked).apply();
            if(checked)WifiListener.ensure(this);else stopService(new Intent(this,WifiListener.class));
        });
        add(box,instant,12);
        TextView notices=text("Notification de synchronisation",16,WHITE,true);
        notices.setGravity(Gravity.CENTER);notices.setMinHeight(dp(54));pad(notices,10,8);
        action(notices,"Notification de synchronisation",PANEL,12,()->{
            WifiListener.createChannel(this);
            try{
                startActivity(new Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE,getPackageName())
                    .putExtra(Settings.EXTRA_CHANNEL_ID,WifiListener.CHANNEL));
            }catch(ActivityNotFoundException e){
                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+getPackageName())));
            }
        });
        add(box,notices,4);
        add(box,button("Ajouter « Aléatoire » à l’accueil",this::pinMix),12);
        disconnect=text("Dissocier le PC",16,RED,true);disconnect.setGravity(Gravity.CENTER);disconnect.setMinHeight(dp(54));
        action(disconnect,"Dissocier le PC",0,10,()->new AlertDialog.Builder(this)
            .setMessage("Arrêter la synchronisation Wi-Fi ? Les morceaux resteront sur ce téléphone.")
            .setPositiveButton("Dissocier",(d,w)->Wireless.disconnect(this)).setNegativeButton("Annuler",null).show());
        add(box,disconnect,10);wifiLabel();
        String version;
        try{
            version=getPackageManager().getPackageInfo(getPackageName(),0).versionName;
        }catch(PackageManager.NameNotFoundException e){version=null;}
        TextView installed=text(version==null?"Version inconnue":"Version installée : "+version,18,WHITE,true);
        installed.setGravity(Gravity.CENTER);
        add(box,installed,24);
        if(Updates.enabled(this)){
            add(box,button("Vérifier les mises à jour",()->Updates.check(this,true)),10);
            if(Build.VERSION.SDK_INT>=33&&checkSelfPermission("android.permission.POST_NOTIFICATIONS")!=0)
                add(box,button("Activer les avis de mise à jour",()->requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"},33)),12);
        }
    }
    void wifiLabel(){
        if(wifiState==null)return;
        boolean paired=Wireless.paired(this);
        String message=Wireless.message.isEmpty()?Wireless.prefs(this).getString("last",""):Wireless.message;
        if(message.contains("already here"))message="";
        wifiState.setText(message.isEmpty()?(paired?"PC jumelé":"Aucun PC jumelé"):message);
        String label=Wireless.busy.get()?"En cours…":paired?"Synchroniser":"Jumeler le PC";
        syncButton.setText(label);syncButton.setContentDescription(label);syncButton.setEnabled(!Wireless.busy.get());
        instant.setVisibility(paired?View.VISIBLE:View.GONE);
        disconnect.setVisibility(paired?View.VISIBLE:View.GONE);
    }
    void sync(){
        if(!Wireless.permissions(this)){
            requestPermissions(Build.VERSION.SDK_INT<29?new String[]{permission,"android.permission.WRITE_EXTERNAL_STORAGE"}:new String[]{permission},2);return;
        }
        Wireless.start(this,!Wireless.paired(this),null);
    }
}
