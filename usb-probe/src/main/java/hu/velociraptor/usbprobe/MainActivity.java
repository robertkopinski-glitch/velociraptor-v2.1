package hu.velociraptor.usbprobe;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.*;
import android.graphics.Color;
import android.hardware.usb.*;
import android.os.*;
import android.widget.*;
import java.io.*;
import java.nio.*;
import java.util.*;
import java.util.concurrent.*;

public final class MainActivity extends Activity {
    private static final String PERMISSION="hu.velociraptor.usbprobe.passivemonitor.USB_PERMISSION";
    private static final int EXPORT=41, MAX_ROWS=200000;
    private UsbManager manager;
    private Button start,stop,save;
    private Spinner bitrate,duration;
    private CheckBox bench;
    private TextView status,summary;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private volatile boolean stopping;
    private boolean running,registered;
    private File capture;
    private final int green=Color.rgb(104,221,161),amber=Color.rgb(255,201,111);
    private final BroadcastReceiver receiver=new BroadcastReceiver(){
        @Override public void onReceive(Context c,Intent i){
            if(PERMISSION.equals(i.getAction())){
                status.setText("USB engedély: "+(findAdapter()!=null && manager.hasPermission(findAdapter())?"OK – indítsd újra a mérést":"nincs engedély"));
            }
            if(UsbManager.ACTION_USB_DEVICE_DETACHED.equals(i.getAction()) && running) stopping=true;
        }
    };
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        manager=(UsbManager)getSystemService(USB_SERVICE);
        capture=new File(getCacheDir(),"passive.csv");
        capture.delete();
        ScrollView scroll=new ScrollView(this);
        LinearLayout root=new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(24,18,24,24);
        root.setBackgroundColor(Color.rgb(12,24,39));
        scroll.addView(root);
        root.addView(label("VELOCIRAPTOR / CAN MONITOR 0.6",24,Color.WHITE));
        root.addView(label("Passzív vétel • nincs CAN-adatküldés, nincs GPS vagy adatbázis",15,green));
        root.addView(label("Kizárólag fizikailag leválasztott próbapad. A vételhez működő, helyesen lezárt CAN-hálózat szükséges.",15,amber));
        bench=new CheckBox(this);
        bench.setText("A próbapad a járműtől fizikailag leválasztva");bench.setTextColor(Color.WHITE);
        root.addView(bench);
        root.addView(label("Buszsebesség",14,Color.WHITE));
        bitrate=spinner(new String[]{"125 kbit/s","250 kbit/s","500 kbit/s","1000 kbit/s"});
        bitrate.setSelection(2);root.addView(bitrate);
        root.addView(label("Mérés hossza",14,Color.WHITE));
        duration=spinner(new String[]{"10 másodperc","30 másodperc","60 másodperc"});
        duration.setSelection(1);root.addView(duration);
        start=new Button(this);start.setText("PASSZÍV MÉRÉS INDÍTÁSA");root.addView(start);
        stop=new Button(this);stop.setText("LEÁLLÍTÁS");root.addView(stop);
        save=new Button(this);save.setText("CSV MENTÉSE");root.addView(save);
        status=label("Csatlakoztasd a UCAN adaptert.",16,green);root.addView(status);
        summary=label("",15,Color.WHITE);summary.setTextIsSelectable(true);summary.setTypeface(android.graphics.Typeface.MONOSPACE);root.addView(summary);
        bench.setOnCheckedChangeListener((v,checked)->refresh());
        start.setOnClickListener(v->begin());
        stop.setOnClickListener(v->{stopping=true;status.setText("Leállítás folyamatban...");});
        save.setOnClickListener(v->{
            if(running||!capture.exists())return;
            Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("text/csv").putExtra(Intent.EXTRA_TITLE,"Velociraptor_CAN_RX_"+System.currentTimeMillis()+".csv");
            try{startActivityForResult(i,EXPORT);}catch(Exception e){status.setText(e.toString());}
        });
        setContentView(scroll);
        IntentFilter f=new IntentFilter(PERMISSION);f.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if(Build.VERSION.SDK_INT>=33)registerReceiver(receiver,f,Context.RECEIVER_NOT_EXPORTED);else registerReceiver(receiver,f);
        registered=true;
        refresh();
    }
    private TextView label(String t,int size,int color){
        TextView v=new TextView(this);v.setText(t);v.setTextSize(size);v.setTextColor(color);v.setPadding(0,8,0,8);return v;
    }
    private Spinner spinner(String[] options){
        Spinner s=new Spinner(this);ArrayAdapter<String> a=new ArrayAdapter<>(this,android.R.layout.simple_spinner_item,options);
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);s.setAdapter(a);return s;
    }
    private UsbDevice findAdapter(){
        if(manager==null)return null;
        UsbDevice found=null;
        for(UsbDevice d:manager.getDeviceList().values()){
            if(d.getVendorId()==0x1d50&&d.getProductId()==0x606f){
                if(found!=null)return null;found=d;
            }
        }
        return found;
    }
    private void refresh(){
        start.setEnabled(!running&&bench.isChecked());
        stop.setEnabled(running);
        save.setEnabled(!running&&capture.exists()&&capture.length()>0);
        bench.setEnabled(!running);bitrate.setEnabled(!running);duration.setEnabled(!running);
    }
    private void begin(){
        if(running||!bench.isChecked())return;
        UsbDevice d=findAdapter();
        if(d==null){status.setText("Pontosan egy 1D50:606F UCAN szükséges.");return;}
        if(!manager.hasPermission(d)){
            Intent i=new Intent(PERMISSION).setPackage(getPackageName());
            PendingIntent pi=PendingIntent.getBroadcast(this,0,i,PendingIntent.FLAG_UPDATE_CURRENT|(Build.VERSION.SDK_INT>=31?PendingIntent.FLAG_MUTABLE:0));
            try{manager.requestPermission(d,pi);}catch(Exception e){status.setText(e.toString());}
            return;
        }
        int rate=new int[]{125000,250000,500000,1000000}[bitrate.getSelectedItemPosition()];
        int seconds=new int[]{10,30,60}[duration.getSelectedItemPosition()];
        capture.delete();summary.setText("");stopping=false;running=true;refresh();
        status.setText("UCAN konfigurálása...");
        worker.execute(()->measure(d,rate,seconds));
    }
    private static byte[] words(int... values){
        ByteBuffer b=ByteBuffer.allocate(4*values.length).order(ByteOrder.LITTLE_ENDIAN);
        for(int v:values)b.putInt(v);return b.array();
    }
    private static void write(UsbDeviceConnection c,UsbInterface i,int req,int value,byte[] data)throws IOException{
        if(c.controlTransfer(0x41,req,value,i.getId(),data,data.length,1000)!=data.length)throw new IOException("USB konfiguráció sikertelen, kérés="+req);
    }
    private static byte[] read(UsbDeviceConnection c,UsbInterface i,int req,int value,int size)throws IOException{
        byte[] b=new byte[size];
        if(c.controlTransfer(0xC1,req,value,i.getId(),b,size,1000)!=size)throw new IOException("USB lekérdezés sikertelen, kérés="+req);
        return b;
    }
    private static final class Stat {
        long count,first,last;
        String data="";
        void add(long t,String payload){if(count++==0)first=t;last=t;data=payload;}
    }
    private static String hex(byte[] b,int offset,int len){
        final char[] chars="0123456789ABCDEF".toCharArray();
        StringBuilder s=new StringBuilder(len*3);
        for(int k=0;k<len;k++){int v=b[offset+k]&255;if(k>0)s.append(' ');s.append(chars[v>>>4]).append(chars[v&15]);}
        return s.toString();
    }
    private static String table(TreeMap<String,Stat> stats,long frames,long errors,long rejected,long elapsed){
        StringBuilder s=new StringBuilder(String.format(Locale.US,"Idő: %.1f s | RX: %d | ID-k: %d | hibakeret: %d | egyéb: %d\n",elapsed/1000.0,frames,stats.size(),errors,rejected));
        s.append("ID         RX db    átlag ms  utolsó adat\n");
        for(Map.Entry<String,Stat> e:stats.entrySet()){
            Stat a=e.getValue();
            String period=a.count>1?String.format(Locale.US,"%.1f",(a.last-a.first)/1000.0/(a.count-1)):"-";
            s.append(String.format(Locale.US,"%-9s %7d %10s  %s\n",e.getKey(),a.count,period,a.data));
        }
        return s.toString();
    }
    private void measure(UsbDevice d,int rate,int seconds){
        UsbDeviceConnection conn=null;UsbInterface iface=null;UsbEndpoint in=null;
        boolean claimed=false,resetNeeded=false,resetOk=true;
        String result="Mérés befejezve";
        long frames=0,errors=0,rejected=0,elapsed=0;
        TreeMap<String,Stat> stats=new TreeMap<>();
        try{
            for(int j=0;j<d.getInterfaceCount()&&iface==null;j++){
                UsbInterface u=d.getInterface(j);
                if(u.getInterfaceClass()!=UsbConstants.USB_CLASS_VENDOR_SPEC)continue;
                for(int k=0;k<u.getEndpointCount();k++){
                    UsbEndpoint e=u.getEndpoint(k);
                    if(e.getType()==UsbConstants.USB_ENDPOINT_XFER_BULK&&e.getDirection()==UsbConstants.USB_DIR_IN&&e.getMaxPacketSize()>=20){iface=u;in=e;break;}
                }
            }
            if(iface==null)throw new IOException("Nincs megfelelő UCAN vételi interfész.");
            conn=manager.openDevice(d);
            if(conn==null)throw new IOException("USB megnyitása sikertelen.");
            claimed=conn.claimInterface(iface,false);
            if(!claimed)throw new IOException("USB interfész foglalása sikertelen.");
            byte[] config=read(conn,iface,5,1,12);
            if((config[3]&255)!=0)throw new IOException("Csak egycsatornás adapter támogatott.");
            ByteBuffer b=ByteBuffer.wrap(read(conn,iface,4,0,40)).order(ByteOrder.LITTLE_ENDIAN);
            int feature=b.getInt(),clock=b.getInt(),t1min=b.getInt(),t1max=b.getInt(),t2min=b.getInt(),t2max=b.getInt(),sjwmax=b.getInt(),brpmin=b.getInt(),brpmax=b.getInt(),brpinc=b.getInt();
            if((feature&1)==0)throw new IOException("LISTEN_ONLY nem támogatott – leállítva.");
            if(clock<=0||t1min<2||t2min<1||t1max<t1min||t2max<t2min||t1max>256||t2max>128||sjwmax<1||brpmin<1||brpmax<brpmin||brpmax>4096||brpinc<1) {
                if(t1min==1 && t1max>=2 && t1max<=256 && t2min>=1 && t2max>=t2min && t2max<=128 && clock>0 && sjwmax>=1 && brpmin>=1 && brpmax>=brpmin && brpmax<=4096 && brpinc>=1)t1min=2;
                else throw new IOException("Érvénytelen időzítési képességek.");
            }
            int bt1=0,bt2=0,brp=0;double best=Double.POSITIVE_INFINITY;
            for(int t1=t1min;t1<=t1max;t1++)for(int t2=t2min;t2<=t2max;t2++){
                long divisor=(long)rate*(1+t1+t2);
                if(clock%divisor!=0)continue;
                int p=(int)(clock/divisor);
                if(p<brpmin||p>brpmax||(p-brpmin)%brpinc!=0)continue;
                double score=Math.abs((1.0+t1)/(1+t1+t2)-0.875);
                if(score<best){best=score;bt1=t1;bt2=t2;brp=p;}
            }
            if(brp==0)throw new IOException("Nincs pontos bitidőzítés.");
            write(conn,iface,0,1,words(0x0000beef));
            resetNeeded=true;
            write(conn,iface,2,0,words(0,0));
            write(conn,iface,1,0,words(bt1-1,1,bt2,1,brp));
            if(stopping)throw new IOException("Mérés megszakítva.");
            // The one and only start mode is listen-only; no bulk OUT endpoint is used.
            write(conn,iface,2,0,words(1,1));
            runOnUiThread(()->status.setText("LISTEN_ONLY • "+rate/1000+" kbit/s • passzív vétel"));
            long begin=SystemClock.elapsedRealtimeNanos(),lastUI=0;
            byte[] buf=new byte[in.getMaxPacketSize()];
            try(BufferedWriter out=new BufferedWriter(new OutputStreamWriter(new FileOutputStream(capture),java.nio.charset.StandardCharsets.UTF_8),65536)){
                out.write("host_elapsed_us,can_id,extended,rtr,dlc,data_hex\n");
                while(!stopping&&!Thread.currentThread().isInterrupted()&&elapsed<seconds*1000L&&frames<MAX_ROWS){
                    int n=conn.bulkTransfer(in,buf,buf.length,100);
                    long us=(SystemClock.elapsedRealtimeNanos()-begin)/1000;elapsed=us/1000;
                    if(n==20||n==24){
                        ByteBuffer rx=ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
                        int tag=rx.getInt(),id=rx.getInt(),dlc=rx.get()&255,ch=rx.get()&255;
                        rx.get();rx.get();
                        if(tag!=-1||dlc>8||ch!=0)rejected++;
                        else if((id&0x20000000)!=0)errors++;
                        else {
                            boolean extended=(id&0x80000000)!=0,rtr=(id&0x40000000)!=0;
                            int identifier=id&(extended?0x1fffffff:0x7ff);
                            String key=String.format(Locale.US,extended?"%08X":"%03X",identifier)+(rtr?"R":"");
                            String payload=rtr?"":hex(buf,12,dlc);
                            Stat a=stats.get(key);if(a==null){a=new Stat();stats.put(key,a);}a.add(us,payload);
                            frames++;
                            out.write(us+","+key.replace("R","")+","+(extended?1:0)+","+(rtr?1:0)+","+dlc+","+payload+"\n");
                        }
                    }else if(n>0)rejected++;
                    if(elapsed-lastUI>=1000){lastUI=elapsed;String snapshot=table(stats,frames,errors,rejected,elapsed);runOnUiThread(()->summary.setText(snapshot));}
                }
            }
            if(stopping)result="Mérés leállítva";
            else if(frames>=MAX_ROWS)result="Rögzítési korlát elérve";
            if(frames==0)result+=" – nem érkezett adat";
        }catch(Exception e){result="Mérési hiba: "+e.getMessage();}
        finally{
            if(conn!=null){
                if(resetNeeded&&claimed){try{write(conn,iface,2,0,words(0,0));}catch(Exception e){resetOk=false;}}
                if(claimed)conn.releaseInterface(iface);conn.close();
            }
            final String message=result+(resetOk?" | CAN leállítva":" | RESET NEM IGAZOLT – húzd ki az UCAN USB-t");
            final String report=table(stats,frames,errors,rejected,elapsed);
            runOnUiThread(()->{running=false;status.setText(message);summary.setText(report);refresh();});
        }
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request!=EXPORT||result!=RESULT_OK||data==null||data.getData()==null||running)return;
        final android.net.Uri uri=data.getData();
        running=true;refresh();
        worker.execute(()->{
            String msg;
            try(InputStream in=new FileInputStream(capture);OutputStream out=getContentResolver().openOutputStream(uri,"w")){
                if(out==null)throw new IOException("Nem írható fájl.");
                byte[] buf=new byte[65536];int n;while((n=in.read(buf))!=-1)out.write(buf,0,n);
                msg="CSV mentve";
            }catch(Exception e){msg="CSV hiba: "+e;}
            final String m=msg;runOnUiThread(()->{running=false;status.setText(m);refresh();});
        });
    }
    @Override protected void onStop(){stopping=true;super.onStop();}
    @Override protected void onDestroy(){stopping=true;if(registered)unregisterReceiver(receiver);worker.shutdownNow();super.onDestroy();}
}