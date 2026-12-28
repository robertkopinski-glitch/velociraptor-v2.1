package hu.velociraptor.usbprobe;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.hardware.usb.*;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import java.util.Arrays;
import java.security.SecureRandom;
import android.view.ViewGroup;
import android.widget.*;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public final class MainActivity extends Activity {
    private static final String USB_PERMISSION = "hu.velociraptor.usbprobe.USB_PERMISSION";
    private UsbManager manager;
    private LinearLayout results;
    private TextView log;
    private Button scan;
    private Button loop;
    private CheckBox disconnected;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final int green = Color.rgb(104, 221, 161), amber = Color.rgb(255, 201, 111);
    private boolean running;
    private boolean receiverRegistered;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (USB_PERMISSION.equals(intent.getAction())) {
                // Check the actual OS permission, not solely the broadcast extras.
                running = false;
                scan.setEnabled(true);
                if (findPermittedAdapter() != null) runScan(false);
                else row("USB engedély", "Nincs engedély – próbáld újra", amber);
            }
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        manager = (UsbManager) getSystemService(Context.USB_SERVICE);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(24), dp(18), dp(24), dp(22));
        root.setBackgroundColor(Color.rgb(12, 24, 39));
        scroll.addView(root);
        TextView title = label("VELOCIRAPTOR  /  USB LOOPBACK", 25, Color.WHITE);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        root.addView(title);
        root.addView(label("0.2  •  Belső CAN önteszt", 14, Color.rgb(153, 182, 209)));
        root.addView(label("Csak USB. A CAN-H és CAN-L fizikailag legyen leválasztva. Egyetlen mesterséges tesztkeret, kizárólag csendes belső loopback módban.", 15, amber));
        scan = new Button(this);
        scan.setText("UCAN ELLENŐRZÉSE");
        scan.setOnClickListener(v -> runScan(true));
        root.addView(scan);
        disconnected = new CheckBox(this);
        disconnected.setText("A CAN-H és CAN-L fizikailag nincs bekötve");
        disconnected.setTextColor(Color.WHITE);
        root.addView(disconnected);
        loop = new Button(this);
        loop.setText("BELSŐ LOOPBACK TESZT");
        loop.setEnabled(false);
        disconnected.setOnCheckedChangeListener((button, checked) -> loop.setEnabled(checked && !running));
        loop.setOnClickListener(v -> {
            if (disconnected.isChecked()) runScan(false, true);
        });
        root.addView(loop);
        results = new LinearLayout(this);
        results.setOrientation(LinearLayout.VERTICAL);
        root.addView(results);
        log = label("", 13, Color.rgb(165, 190, 211));
        log.setTypeface(Typeface.MONOSPACE);
        log.setTextIsSelectable(true);
        root.addView(log);
        Button copy = new Button(this);
        copy.setText("JELENTÉS MÁSOLÁSA");
        copy.setOnClickListener(v -> {
            StringBuilder sb = new StringBuilder("Velociraptor USB Loopback 0.2\n");
            for (int i=0; i<results.getChildCount(); i++) {
                sb.append(((TextView) results.getChildAt(i)).getText()).append("\n");
            }
            sb.append(log.getText());
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("UCAN USB report", sb.toString()));
            Toast.makeText(this, "Másolva", Toast.LENGTH_SHORT).show();
        });
        root.addView(copy);
        setContentView(scroll);
        IntentFilter filter = new IntentFilter(USB_PERMISSION);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(receiver, filter);
        receiverRegistered = true;
        runScan(false);
    }

    private boolean isAdapter(UsbDevice d) {
        return (d.getVendorId()==0x1d50 && d.getProductId()==0x606f)
            || (d.getVendorId()==0x1209 && d.getProductId()==0x2323);
    }
    private UsbDevice findPermittedAdapter() {
        if (manager == null) return null;
        for (UsbDevice d : manager.getDeviceList().values())
            if (isAdapter(d) && manager.hasPermission(d)) return d;
        return null;
    }
    private void runScan(boolean askPermission) { runScan(askPermission, false); }
    private void runScan(boolean askPermission, boolean loopTest) {
        if (running) return;
        if (loopTest && !disconnected.isChecked()) return;
        results.removeAllViews(); log.setText("");
        row("USB Host", getPackageManager().hasSystemFeature(PackageManager.FEATURE_USB_HOST) ? "OK" : "Nincs deklarálva", getPackageManager().hasSystemFeature(PackageManager.FEATURE_USB_HOST) ? green : amber);
        if (manager == null) { row("USB Manager", "Nem elérhető", amber); return; }
        UsbDevice adapter = null;
        int matches = 0;
        StringBuilder text = new StringBuilder("Android " + Build.VERSION.RELEASE + " / API " + Build.VERSION.SDK_INT + "\nUSB eszközök:\n");
        for (UsbDevice d : manager.getDeviceList().values()) {
            text.append(String.format(Locale.US, "%04X:%04X  %s\n", d.getVendorId(), d.getProductId(), d.getDeviceName()));
            if (isAdapter(d)) { adapter = d; matches++; }
        }
        log.setText(text.toString());
        if (matches == 0) { row("UCAN", "Nem található – dugd be, majd ellenőrizd újra", amber); return; }
        if (matches > 1) { row("UCAN", "Több adapter – csak egy maradjon bedugva", amber); return; }
        row("UCAN", String.format(Locale.US, "OK  %04X:%04X", adapter.getVendorId(), adapter.getProductId()), green);
        for (int i=0;i<adapter.getInterfaceCount();i++) {
            UsbInterface u=adapter.getInterface(i);
            append(String.format(Locale.US,"Interface %d  class %02X\n",u.getId(),u.getInterfaceClass()));
            for(int j=0;j<u.getEndpointCount();j++) {
                UsbEndpoint ep=u.getEndpoint(j);
                append(String.format(Locale.US,"  EP %02X  type %d  max %d bytes\n",ep.getAddress(),ep.getType(),ep.getMaxPacketSize()));
            }
        }
        if (!manager.hasPermission(adapter)) {
            row("USB engedély", "Engedély szükséges – először UCAN ELLENŐRZÉSE", amber);
            if (askPermission) {
                try {
                    Intent intent = new Intent(USB_PERMISSION).setPackage(getPackageName());
                    PendingIntent pi=PendingIntent.getBroadcast(this, 0, intent,
                            PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT>=31 ? PendingIntent.FLAG_MUTABLE : 0));
                    manager.requestPermission(adapter, pi);
                } catch (RuntimeException e) { row("Engedélykérés", e.toString(), amber); }
            }
            return;
        }
        row("USB engedély", "OK", green);
        UsbInterface selected=null;
        for (int i=0;i<adapter.getInterfaceCount();i++) {
            UsbInterface u=adapter.getInterface(i);
            boolean in=false,out=false;
            for (int j=0;j<u.getEndpointCount();j++) {
                UsbEndpoint ep=u.getEndpoint(j);
                if(ep.getType()==UsbConstants.USB_ENDPOINT_XFER_BULK) {
                    if(ep.getDirection()==UsbConstants.USB_DIR_IN) in=true;
                    else out=true;
                }
            }
            if(in && out && u.getInterfaceClass()==UsbConstants.USB_CLASS_VENDOR_SPEC) { selected=u; break; }
        }
        if (selected==null) { row("USB interfész","Nem található gs_usb bulk interfész",amber); return; }
        row("USB interfész","OK – bulk IN és OUT",green);
        final UsbDevice device=adapter;
        final UsbInterface iface=selected;
        running=true; scan.setEnabled(false); loop.setEnabled(false); disconnected.setEnabled(false);
        worker.execute(() -> probe(device, iface, loopTest));
    }

    private void probe(UsbDevice device, UsbInterface iface, boolean loopTest) {
        UsbDeviceConnection conn=null;
        boolean claimed=false;
        try {
            conn=manager.openDevice(device);
            if(conn==null) { post("USB kapcsolat","Megnyitás sikertelen",amber); return; }
            post("USB kapcsolat","OK",green);
            // Do not forcibly detach any OS driver.
            claimed=conn.claimInterface(iface,false);
            if(!claimed) { post("USB interfész foglalása","Sikertelen – más driver használhatja",amber); return; }
            post("USB interfész foglalása","OK",green);
            byte[] config=new byte[12];
            // gs_usb GET_DEVICE_CONFIG, IN vendor/interface request only.
            // No SET_MODE, host format write, bit timing, or bulk transfer.
            int len=conn.controlTransfer(0xC1,5,1,iface.getId(),config,config.length,1500);
            if(len!=12) { post("CandleLight kommunikáció","GET_DEVICE_CONFIG nem teljes: "+len+" bájt",amber); return; }
            ByteBuffer bb=ByteBuffer.wrap(config).order(ByteOrder.LITTLE_ENDIAN);
            int channels=(config[3]&0xff)+1;
            long firmware=(bb.getInt(4) & 0xffffffffL);
            long hardware=(bb.getInt(8) & 0xffffffffL);
            post("CandleLight kommunikáció","OK – eszköz válaszolt",green);
            post("CAN csatornák",Integer.toString(channels),green);
            post("Firmware / hardware (nyers)",firmware+" / "+hardware,green);
            StringBuilder hex=new StringBuilder("GET_DEVICE_CONFIG: ");
            for(byte b: config) hex.append(String.format(Locale.US,"%02X ",b&0xff));
            runOnUiThread(() -> append(hex+"\n"));
            if (loopTest) runInternalTest(conn, iface, channels);
        } catch (Exception e) { post("USB hiba",e.toString(),amber); }
        finally {
            if(conn!=null) {
                if(claimed) conn.releaseInterface(iface);
                conn.close();
            }
            runOnUiThread(() -> { running=false; scan.setEnabled(true); disconnected.setEnabled(true); loop.setEnabled(disconnected.isChecked()); });
        }
    }

    // The test has one fixed purpose: internal silent self-test. No normal-mode
    // CAN path, no vehicle-specific frames, no periodic send, no arbitrary ID/data.
    private void runInternalTest(UsbDeviceConnection conn, UsbInterface iface, int channels) throws Exception {
        if (channels != 1) throw new Exception("Az önteszt egycsatornás UCAN-hoz készült.");
        UsbEndpoint in = null, out = null;
        for (int j=0; j<iface.getEndpointCount(); j++) {
            UsbEndpoint ep = iface.getEndpoint(j);
            if (ep.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                if (ep.getDirection() == UsbConstants.USB_DIR_IN) in = ep;
                else out = ep;
            }
        }
        if (in == null || out == null || in.getMaxPacketSize() < 20 || out.getMaxPacketSize() < 20)
            throw new Exception("Nem megfelelő bulk endpoint.");
        byte[] caps = new byte[40];
        int n = conn.controlTransfer(0xC1,4,0,iface.getId(),caps,caps.length,1500);
        if(n != caps.length) throw new Exception("GET_BT_CONST válasz: "+n+" bájt");
        ByteBuffer b = ByteBuffer.wrap(caps).order(ByteOrder.LITTLE_ENDIAN);
        int feature = b.getInt(), clock = b.getInt();
        int t1min=b.getInt(),t1max=b.getInt(),t2min=b.getInt(),t2max=b.getInt();
        int sjwmax=b.getInt(), brpmin=b.getInt(), brpmax=b.getInt(), brpinc=b.getInt();
        post("CAN órajel", clock+" Hz",green);
        post("Funkciók",String.format(Locale.US,"0x%08X",feature),green);
        if ((feature & 3) != 3) throw new Exception("A csendes loopback nem támogatott. A teszt leállt.");
        if (clock<=0 || t1min<1 || t2min<1 || t1max<t1min || t2max<t2min ||
                t1max>256 || t2max>128 || sjwmax<1 || brpmin<1 ||
                brpmax<brpmin || brpmax>4096 || brpinc<1)
            throw new Exception("Érvénytelen időzítési képességek.");
        // 125 kbit/s is used only for the isolated internal self-test.
        int target=125000, bt1=0, bt2=0, brp=0;
        double best=Double.POSITIVE_INFINITY;
        for (int t1=t1min;t1<=t1max;t1++) for(int t2=t2min;t2<=t2max;t2++) {
            long divisor=(long)target*(1+t1+t2);
            if(clock%divisor != 0) continue;
            int prescaler=(int)(clock/divisor);
            if(prescaler<brpmin || prescaler>brpmax || (prescaler-brpmin)%brpinc != 0) continue;
            double score=Math.abs((1.0+t1)/(1.0+t1+t2)-0.875);
            if(score<best){best=score; bt1=t1;bt2=t2;brp=prescaler;}
        }
        if(brp==0) throw new Exception("Nincs megfelelő 125 kbit/s tesztidőzítés.");
        post("Belső tesztsebesség","125 kbit/s",green);
        boolean resetNeeded=false;
        try {
            writeControl(conn,iface,0,1,words(0x0000beef));
            resetNeeded=true;
            writeControl(conn,iface,2,0,words(0,0));
            writeControl(conn,iface,1,0,words(bt1-1,1,bt2,1,brp));
            // BOTH flags are mandatory. Never fall back to normal or external loopback.
            writeControl(conn,iface,2,0,words(1,3));
            post("Csendes loopback","Konfiguráció elfogadva",green);
            byte[] payload=new byte[8];
            new SecureRandom().nextBytes(payload);
            payload[0]='U';payload[1]='C';payload[2]='A';payload[3]='N';
            final int testId=0x7ab, echoId=1;
            byte[] frame=ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(echoId).putInt(testId).put((byte)8).put((byte)0).put((byte)0).put((byte)0)
                .put(payload).array();
            int sent=conn.bulkTransfer(out,frame,frame.length,1000);
            if(sent!=frame.length) throw new Exception("USB OUT: "+sent+" / "+frame.length+" bájt");
            post("USB OUT","OK – egy mesterséges tesztkeret",green);
            boolean echo=false, received=false;
            long deadline=SystemClock.elapsedRealtime()+3500;
            byte[] buf=new byte[Math.max(64,in.getMaxPacketSize())];
            while(SystemClock.elapsedRealtime()<deadline && !(echo && received)) {
                if(Thread.currentThread().isInterrupted()) throw new InterruptedException();
                int len=conn.bulkTransfer(in,buf,buf.length,250);
                if(len<20) continue;
                ByteBuffer rx=ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
                int tag=rx.getInt(), id=rx.getInt(), dlc=rx.get()&255, ch=rx.get()&255;
                int flags=rx.get()&255;
                rx.get();
                byte[] data=new byte[8];rx.get(data);
                final String message=String.format(Locale.US,"USB IN %d bytes: tag=%08X, id=%08X, dlc=%d, ch=%d, flags=%02X\n",len,tag,id,dlc,ch,flags);
                runOnUiThread(() -> append(message));
                if(id!=testId || dlc!=8 || ch!=0 || !Arrays.equals(data,payload)) continue;
                if(tag==echoId && !echo) {echo=true;post("TX echo","OK – azonos tesztadat",green);}
                if(tag==-1 && !received) {received=true;post("Belső RX","OK – azonos tesztadat",green);}
            }
            if(echo && received) post("Önteszt","SIKERES – TX echo és belső RX",green);
            else post("Önteszt","Részleges / sikertelen – echo="+echo+", RX="+received,amber);
        } finally {
            if(resetNeeded) {
                try { writeControl(conn,iface,2,0,words(0,0)); post("CAN vezérlő","Leállítva",green); }
                catch(Exception e) {post("CAN vezérlő","Reset nem igazolt – húzd ki az UCAN USB-t",amber);}
            }
        }
    }

    private static byte[] words(int... values) {
        ByteBuffer b=ByteBuffer.allocate(values.length*4).order(ByteOrder.LITTLE_ENDIAN);
        for(int v:values)b.putInt(v);
        return b.array();
    }
    private static void writeControl(UsbDeviceConnection c, UsbInterface i, int request, int value, byte[] payload) throws Exception {
        int n=c.controlTransfer(0x41,request,value,i.getId(),payload,payload.length,1500);
        if(n!=payload.length) throw new Exception("USB konfiguráció sikertelen. Kérés="+request+", válasz="+n);
    }

    private int dp(int x) { return Math.round(x*getResources().getDisplayMetrics().density); }
    private TextView label(String t,int size,int color) {
        TextView v=new TextView(this);v.setText(t);v.setTextSize(size);v.setTextColor(color);v.setPadding(0,dp(6),0,dp(6));return v;
    }
    private void row(String name,String value,int color) {
        TextView v=label(name+"  •  "+value,17,color);
        results.addView(v,new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT));
    }
    private void post(String name,String value,int color) { runOnUiThread(() -> row(name,value,color)); }
    private void append(String s) { log.append(s); }

    @Override protected void onDestroy() {
        if(receiverRegistered) unregisterReceiver(receiver);
        worker.shutdownNow();
        super.onDestroy();
    }
}
