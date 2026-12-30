package hu.velociraptor.gpslogger;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.location.*;
import android.os.*;
import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;

public final class GpsLogService extends Service implements LocationListener {
    static final String START="hu.velociraptor.gpslogger.START", STOP="hu.velociraptor.gpslogger.STOP";
    static boolean recording=false, starting=false;
    static String status="Készen áll", fileName="";
    static int fixes=0, ticks=0, visible=-1, used=-1;
    static long lastFixNs=0, sessionStartedNs=0, satNs=0;
    static Float accuracy=null, speed=null, bearing=null;
    static final String CHANNEL="gps_recording";
    private final Handler handler=new Handler(Looper.getMainLooper());
    private LocationManager manager;
    private CsvLog log;
    private String session;
    private double meanCn0=Double.NaN;
    private long lastSync=0;
    private boolean registered=false, gnssRegistered=false, closed=false;
    private final GnssStatus.Callback gnss=new GnssStatus.Callback(){
        @Override public void onSatelliteStatusChanged(GnssStatus s){
            if(!recording)return;
            visible=s.getSatelliteCount();used=0;double sum=0;
            for(int i=0;i<visible;i++){if(s.usedInFix(i))used++;sum+=s.getCn0DbHz(i);}
            meanCn0=visible>0?sum/visible:Double.NaN;satNs=SystemClock.elapsedRealtimeNanos();
        }
    };
    private final Runnable heartbeat=new Runnable(){
        public void run(){
            if(!recording)return;
            try{
                long now=SystemClock.elapsedRealtimeNanos();
                // Heartbeat has no position: it is not a GPS fix.
                write("HEARTBEAT",null,now,lastFixNs==0?"NO_FIX_YET":(now-lastFixNs>3000000000L?"FIX_STALE":""));
                ticks++;
                if(now-lastSync>10000000000L){log.sync();lastSync=now;}
                handler.postDelayed(this,1000);
            }catch(IOException e){fail("Írási hiba: "+e.getMessage());}
        }
    };
    static File logDir(Context c){return new File(c.getFilesDir(),"gps_logs");}
    @Override public IBinder onBind(Intent i){return null;}
    @Override public int onStartCommand(Intent intent,int flags,int id){
        if(intent==null){stopSelf();return START_NOT_STICKY;}
        if(STOP.equals(intent.getAction())){finish("STOP");return START_NOT_STICKY;}
        if(!START.equals(intent.getAction())||recording){return START_NOT_STICKY;}
        starting=false;closed=false;fixes=0;ticks=0;visible=used=-1;satNs=lastFixNs=0;accuracy=speed=bearing=null;meanCn0=Double.NaN;
        try{
            if(checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED)
                throw new SecurityException("Pontos helyhozzáférés szükséges");
            Notification n=notification();
            if(Build.VERSION.SDK_INT>=29) startForeground(112,n,ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
            else startForeground(112,n);
            File dir=logDir(this);
            if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("Naplómappa nem hozható létre");
            SimpleDateFormat fmt=new SimpleDateFormat("yyyyMMdd_HHmmss_SSS",Locale.US);fmt.setTimeZone(TimeZone.getTimeZone("UTC"));
            session=fmt.format(new Date())+"_"+UUID.randomUUID().toString().substring(0,8);
            fileName="VR_GPS_"+session+".csv";
            log=new CsvLog(new File(dir,fileName));
            sessionStartedNs=SystemClock.elapsedRealtimeNanos();lastSync=sessionStartedNs;
            recording=true;status="GPS-fixre vár";
            write("START",null,sessionStartedNs,"GPS_PROVIDER; interval_request_ms=1000; app=1.0; sdk="+Build.VERSION.SDK_INT);
            manager=(LocationManager)getSystemService(LOCATION_SERVICE);
            if(manager==null)throw new IOException("Helyszolgáltatás nem elérhető");
            if(!manager.isProviderEnabled(LocationManager.GPS_PROVIDER))throw new IOException("GPS nincs bekapcsolva");
            gnssRegistered=manager.registerGnssStatusCallback(gnss,handler);
            manager.requestLocationUpdates(LocationManager.GPS_PROVIDER,1000L,0f,this,Looper.getMainLooper());
            registered=true;
            handler.post(heartbeat);
        }catch(Exception e){fail("Nem indult: "+e.getMessage());}
        return START_NOT_STICKY;
    }
    private Notification notification(){
        NotificationManager nm=(NotificationManager)getSystemService(NOTIFICATION_SERVICE);
        if(Build.VERSION.SDK_INT>=26) nm.createNotificationChannel(new NotificationChannel(CHANNEL,"GPS rögzítés",NotificationManager.IMPORTANCE_LOW));
        int piFlags=PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT>=23?PendingIntent.FLAG_IMMUTABLE:0);
        PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class),piFlags);
        PendingIntent stop=PendingIntent.getService(this,1,new Intent(this,GpsLogService.class).setAction(STOP),piFlags);
        Notification.Builder b=Build.VERSION.SDK_INT>=26?new Notification.Builder(this,CHANNEL):new Notification.Builder(this);
        return b.setSmallIcon(android.R.drawable.ic_menu_mylocation).setContentTitle("Velociraptor GPS Logger")
                .setContentText("Helyi GPS rögzítés aktív").setOngoing(true).setContentIntent(open)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel,"Leállítás",stop).build();
    }
    @Override public void onLocationChanged(Location l){
        if(!recording)return;
        long now=SystemClock.elapsedRealtimeNanos(), fix=l.getElapsedRealtimeNanos();
        // Keep stale/out-of-order callbacks as explicit rejected events, without counting them as fresh fixes.
        try{
            if(fix<=0 || fix>now || fix<sessionStartedNs || fix<=lastFixNs){
                write("REJECTED_FIX",l,now,"cached_or_out_of_order");return;
            }
            write("FIX",l,now,"");
            lastFixNs=fix;fixes++;accuracy=l.hasAccuracy()?l.getAccuracy():null;
            speed=l.hasSpeed()?l.getSpeed():null;bearing=l.hasBearing()?l.getBearing():null;
            status="Rögzítés aktív";
        }catch(IOException e){fail("Írási hiba: "+e.getMessage());}
    }
    private void write(String event,Location l,long now,String note)throws IOException{
        Long fixNs=l==null?null:l.getElapsedRealtimeNanos();
        Long age=fixNs==null?null:(now-fixNs)/1000000L;
        log.row(event,session,System.currentTimeMillis(),now,l==null?null:l.getTime(),fixNs,age,
            l==null?null:l.getLatitude(),l==null?null:l.getLongitude(),
            l!=null&&l.hasAccuracy()?l.getAccuracy():null,l!=null&&l.hasSpeed()?l.getSpeed():null,
            l!=null&&l.hasBearing()?l.getBearing():null,
            l!=null&&Build.VERSION.SDK_INT>=26&&l.hasSpeedAccuracy()?l.getSpeedAccuracyMetersPerSecond():null,
            l!=null&&Build.VERSION.SDK_INT>=26&&l.hasBearingAccuracy()?l.getBearingAccuracyDegrees():null,
            l!=null&&l.hasAltitude()?l.getAltitude():null,
            l!=null&&Build.VERSION.SDK_INT>=26&&l.hasVerticalAccuracy()?l.getVerticalAccuracyMeters():null,
            l==null?null:l.getProvider(),l==null?null:l.isFromMockProvider(),
            satNs==0?null:visible,satNs==0?null:used,satNs==0?null:satNs,satNs==0?null:(now-satNs)/1000000L,
            satNs==0?null:meanCn0,note);
    }
    @Override public void onProviderEnabled(String p){if(recording)event("PROVIDER_ENABLED",p);}
    @Override public void onProviderDisabled(String p){if(recording){status="GPS kikapcsolva / nincs fix";event("PROVIDER_DISABLED",p);}}
    @Override public void onStatusChanged(String p,int s,Bundle b){}
    private void event(String event,String note){try{write(event,null,SystemClock.elapsedRealtimeNanos(),note);}catch(IOException e){fail("Írási hiba: "+e.getMessage());}}
    private void fail(String message){status=message;finish("ERROR");}
    private void finish(String reason){
        if(closed){starting=false;stopSelf();return;}
        closed=true;recording=false;starting=false;handler.removeCallbacksAndMessages(null);
        if(manager!=null){
            try{if(registered)manager.removeUpdates(this);}catch(Exception ignored){}
            try{if(gnssRegistered)manager.unregisterGnssStatusCallback(gnss);}catch(Exception ignored){}
        }
        registered=gnssRegistered=false;
        if(log!=null){
            try{write(reason,null,SystemClock.elapsedRealtimeNanos(),"ERROR".equals(reason)?status:"");}
            catch(IOException ignored){}
            try{log.close();}catch(IOException e){status="Fájl lezárási hiba: "+e.getMessage();}
            log=null;
        }
        if("STOP".equals(reason)&&!status.startsWith("Fájl lezárási hiba"))status="Leállítva – exportálható";
        if(Build.VERSION.SDK_INT>=24)stopForeground(STOP_FOREGROUND_REMOVE);
        else stopForeground(true);
        stopSelf();
    }
    @Override public void onDestroy(){if(!closed)finish("SERVICE_DESTROYED");super.onDestroy();}
}
