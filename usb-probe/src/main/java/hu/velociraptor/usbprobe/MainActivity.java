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
        TextView title = label("VELOCIRAPTOR  /  USB TEST", 25, Color.WHITE);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        root.addView(title);
        root.addView(label("0.1  •  CandleLight / gs_usb diagnosztika", 14, Color.rgb(153, 182, 209)));
        root.addView(label("Csak USB. A CAN-H és CAN-L legyen leválasztva. Nem indítja el a CAN-vezérlőt, és nem küld CAN-kereteket.", 15, amber));
        scan = new Button(this);
        scan.setText("UCAN ELLENŐRZÉSE");
        scan.setOnClickListener(v -> runScan(true));
        root.addView(scan);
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
            StringBuilder sb = new StringBuilder("Velociraptor USB Test 0.1\n");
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
    private void runScan(boolean askPermission) {
        if (running) return;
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
            row("USB engedély", "Engedély szükséges", amber);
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
        running=true; scan.setEnabled(false);
        worker.execute(() -> probe(device, iface));
    }

    private void probe(UsbDevice device, UsbInterface iface) {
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
        } catch (Exception e) { post("USB hiba",e.toString(),amber); }
        finally {
            if(conn!=null) {
                if(claimed) conn.releaseInterface(iface);
                conn.close();
            }
            runOnUiThread(() -> { running=false; scan.setEnabled(true); });
        }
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
