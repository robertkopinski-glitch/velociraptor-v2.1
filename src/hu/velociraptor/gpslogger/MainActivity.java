package hu.velociraptor.gpslogger;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.*;
import android.provider.Settings;
import android.graphics.Color;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;

public final class MainActivity extends Activity {
    private static final int GPS_PERMISSION=10, NOTICE_PERMISSION=11, EXPORT=12;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final ExecutorService io=Executors.newSingleThreadExecutor();
    private TextView status, metrics, filename;
    private Button start,stop,export;
    private boolean exporting=false;
    private File chosen;
    private final Runnable refresh=new Runnable(){public void run(){update();handler.postDelayed(this,500);}};
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        if(b!=null && b.getString("export_name")!=null)chosen=new File(GpsLogService.logDir(this),b.getString("export_name"));
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);scroll.setBackgroundColor(Color.rgb(15,21,30));
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setPadding(dp(22),dp(16),dp(22),dp(16));scroll.addView(root);
        TextView title=text("GPS LOGGER",25,0xffe6edf7);title.setTypeface(null,android.graphics.Typeface.BOLD);root.addView(title);
        TextView sub=text("Velociraptor • különálló mérőalkalmazás",14,0xff99aabd);root.addView(sub);
        status=text("Készen áll",23,0xff77e0bd);root.addView(status);
        metrics=text("",19,0xffe6edf7);metrics.setPadding(0,dp(9),0,dp(9));root.addView(metrics);
        LinearLayout actions=new LinearLayout(this);actions.setOrientation(LinearLayout.HORIZONTAL);
        start=button("INDÍTÁS",0xff16785c);stop=button("LEÁLLÍTÁS",0xffa34040);
        actions.addView(start,new LinearLayout.LayoutParams(0,dp(58),1));actions.addView(stop,new LinearLayout.LayoutParams(0,dp(58),1));root.addView(actions);
        export=button("CSV EXPORT",0xff314c73);root.addView(export,new LinearLayout.LayoutParams(-1,dp(56)));
        filename=text("",13,0xff9fabc0);root.addView(filename);
        Button settings=button("GPS BEÁLLÍTÁSOK",0xff273342);root.addView(settings,new LinearLayout.LayoutParams(-1,dp(48)));
        root.addView(text("A rögzítés háttérben is fut. A GPS-fix és a GPS-kiesés külön sorokba kerül. Menet közben ne kezeld.",14,0xffaab7c8));
        setContentView(scroll);
        start.setOnClickListener(v->requestStart());stop.setOnClickListener(v->sendStop());
        export.setOnClickListener(v->selectExport());
        settings.setOnClickListener(v->{try{startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS));}catch(Exception e){toast("GPS beállítás nem érhető el");}});
    }
    private int dp(int d){return (int)(d*getResources().getDisplayMetrics().density+.5f);}
    private TextView text(String s,int sp,int color){TextView t=new TextView(this);t.setText(s);t.setTextSize(sp);t.setTextColor(color);t.setPadding(0,dp(4),0,dp(4));return t;}
    private Button button(String s,int color){Button b=new Button(this);b.setText(s);b.setTextSize(15);b.setTextColor(Color.WHITE);b.setBackgroundTintList(android.content.res.ColorStateList.valueOf(color));return b;}
    @Override protected void onResume(){super.onResume();handler.removeCallbacks(refresh);handler.post(refresh);}
    @Override protected void onPause(){handler.removeCallbacks(refresh);super.onPause();}
    @Override protected void onSaveInstanceState(Bundle b){super.onSaveInstanceState(b);if(chosen!=null)b.putString("export_name",chosen.getName());}
    private void update(){
        boolean active=GpsLogService.recording||GpsLogService.starting;
        long now=SystemClock.elapsedRealtimeNanos();
        long age=GpsLogService.lastFixNs==0?-1:(now-GpsLogService.lastFixNs)/1000000L;
        status.setText(GpsLogService.recording&&age>3000?"GPS-fix elavult":GpsLogService.status);
        status.setTextColor(active?0xff77e0bd:0xffe6edf7);
        String acc=GpsLogService.accuracy==null?"—":String.format(Locale.US,"%.1f m",GpsLogService.accuracy);
        String sp=GpsLogService.speed==null?"—":String.format(Locale.US,"%.1f km/h",GpsLogService.speed*3.6);
        String br=GpsLogService.bearing==null?"—":String.format(Locale.US,"%.1f°",GpsLogService.bearing);
        String sat=GpsLogService.satNs==0?"—":GpsLogService.used+" / "+GpsLogService.visible+" (használt / látható)"+((now-GpsLogService.satNs)>5000000000L?" • elavult":"");
        String elapsed=GpsLogService.recording?String.format(Locale.US,"%d:%02d",(now-GpsLogService.sessionStartedNs)/60000000000L,((now-GpsLogService.sessionStartedNs)/1000000000L)%60):"—";
        metrics.setText("GPS minták: "+GpsLogService.fixes+"    Idő: "+elapsed+"\nPontosság: "+acc+"    Sebesség: "+sp+"\nIrány: "+br+"    Fix kora: "+(age<0?"—":age+" ms")+"\nMűholdak: "+sat);
        File latest=latest();
        filename.setText(latest==null?"Még nincs napló":latest.getName()+"  •  "+(latest.length()/1024)+" KB");
        start.setEnabled(!active&&!exporting);stop.setEnabled(GpsLogService.recording);export.setEnabled(!active&&!exporting&&latest!=null);
    }
    private File latest(){File[] f=GpsLogService.logDir(this).listFiles((dir,name)->name.startsWith("VR_GPS_")&&name.endsWith(".csv"));if(f==null||f.length==0)return null;Arrays.sort(f,Comparator.comparingLong(File::lastModified).reversed());return f[0];}
    private void requestStart(){
        if(checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED){
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,Manifest.permission.ACCESS_COARSE_LOCATION},GPS_PERMISSION);return;
        }
        // Notification permission is useful but not required for foreground location logging.
        if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED&&!getPreferences(0).getBoolean("notice_asked",false)){
            getPreferences(0).edit().putBoolean("notice_asked",true).apply();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},NOTICE_PERMISSION);return;
        }
        begin();
    }
    @Override public void onRequestPermissionsResult(int r,String[] p,int[] g){
        super.onRequestPermissionsResult(r,p,g);
        if(r==GPS_PERMISSION){
            if(checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED)requestStart();
            else toast("Pontos helyhozzáférés nélkül nem rögzíthető GPS.");
        }else if(r==NOTICE_PERMISSION)begin();
    }
    private void begin(){
        if(GpsLogService.recording||GpsLogService.starting)return;
        try{
            GpsLogService.starting=true;GpsLogService.status="Indítás…";
            Intent i=new Intent(this,GpsLogService.class).setAction(GpsLogService.START);
            if(Build.VERSION.SDK_INT>=26)startForegroundService(i);else startService(i);
        }catch(Exception e){GpsLogService.starting=false;GpsLogService.status="Indítási hiba";toast(e.toString());}
        update();
    }
    private void sendStop(){try{startService(new Intent(this,GpsLogService.class).setAction(GpsLogService.STOP));}catch(Exception e){toast(e.toString());}}
    private void selectExport(){
        if(GpsLogService.recording||GpsLogService.starting||exporting)return;
        File[] files=GpsLogService.logDir(this).listFiles((d,n)->n.startsWith("VR_GPS_")&&n.endsWith(".csv"));
        if(files==null||files.length==0){toast("Nincs napló.");return;}
        Arrays.sort(files,Comparator.comparingLong(File::lastModified).reversed());
        String[] names=new String[files.length];for(int i=0;i<files.length;i++)names[i]=files[i].getName()+" ("+files[i].length()/1024+" KB)";
        new AlertDialog.Builder(this).setTitle("Exportálandó napló").setItems(names,(d,i)->{
            chosen=files[i];
            Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("text/csv").putExtra(Intent.EXTRA_TITLE,chosen.getName());
            try{startActivityForResult(intent,EXPORT);}catch(Exception e){toast("Nincs elérhető Android fájlkezelő: "+e.getMessage());}
        }).setNegativeButton("Mégse",null).show();
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request!=EXPORT||result!=RESULT_OK||data==null||data.getData()==null||chosen==null)return;
        final File source=chosen;final android.net.Uri uri=data.getData();exporting=true;update();
        io.execute(()->{
            String msg;
            try(InputStream in=new FileInputStream(source);OutputStream out=getContentResolver().openOutputStream(uri,"w")){
                if(out==null)throw new IOException("Célfájl nem nyitható");
                byte[] buf=new byte[16384];int n;while((n=in.read(buf))!=-1)out.write(buf,0,n);out.flush();msg="Export kész: "+source.getName();
            }catch(Exception e){msg="Export hiba: "+e.getMessage();}
            final String resultMsg=msg;runOnUiThread(()->{exporting=false;toast(resultMsg);update();});
        });
    }
    private void toast(String text){Toast.makeText(this,text,Toast.LENGTH_LONG).show();}
    @Override protected void onDestroy(){handler.removeCallbacksAndMessages(null);io.shutdown();super.onDestroy();}
}
