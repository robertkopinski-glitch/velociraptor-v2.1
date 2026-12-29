package com.pluscubed.velociraptor.can;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.os.SystemClock;
import android.util.Log;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Calendar;
import java.util.concurrent.atomic.AtomicBoolean;

public class NissanTsrCanSender {

    private static final String TAG = "NissanTsrCanSender";
    private static final int CAN_ID_NAVI_TSR = 0x5C6;
    private static final int CAN_ID_TSR_OUT  = 0x4CD;
    private static final int SEND_INTERVAL_MS = 500;
    private static final long ECHO_TIMEOUT_MS = 3000;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private Thread txThread;
    private Thread rxThread;

    // Velociraptor által frissített aktuális állapot
    private volatile int currentSpeedKmh = 0;   // 0 = nincs adat
    private volatile boolean isUrbanArea = true; // true = belterület (0x58), false = külterület (0x54)
    private volatile long lastTxEchoTime = 0L;

    // Diagnosztika: a TSR modulból (0x4CD) visszaolvasott érték
    private volatile TsrDisplayState displayTsr = new TsrDisplayState();
    private volatile boolean isCameraSourceActive = false;

    public void updateSpeedLimit(int speedKmh, boolean isUrban) {
        this.currentSpeedKmh = Math.max(0, speedKmh);
        this.isUrbanArea = isUrban;
    }

    public int getActiveClusterSpeedKmh() {
        return running.get() ? displayTsr.speedAt(SystemClock.elapsedRealtime()) : 0;
    }

    public boolean isCameraSourceActive() {
        return isCameraSourceActive;
    }

    public boolean isRunning() {
        return running.get();
    }

    public void start(UsbDeviceConnection conn, UsbInterface iface) throws Exception {
        if (running.getAndSet(true)) return;

        UsbEndpoint in = null, out = null;
        for (int j = 0; j < iface.getEndpointCount(); j++) {
            UsbEndpoint ep = iface.getEndpoint(j);
            if (ep.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                if (ep.getDirection() == UsbConstants.USB_DIR_IN) in = ep;
                else out = ep;
            }
        }

        if (in == null || out == null || in.getMaxPacketSize() < 20 || out.getMaxPacketSize() < 20) {
            running.set(false);
            throw new Exception("Nem megfelelő bulk endpoint.");
        }

        // 1. Képességek lekérése (GET_BT_CONST)
        byte[] caps = new byte[40];
        int n = conn.controlTransfer(0xC1, 4, 0, iface.getId(), caps, caps.length, 1500);
        if (n != caps.length) {
            running.set(false);
            throw new Exception("GET_BT_CONST válasz: " + n + " bájt");
        }

        ByteBuffer b = ByteBuffer.wrap(caps).order(ByteOrder.LITTLE_ENDIAN);
        b.getInt(); // feature
        int clock = b.getInt();
        int t1min = b.getInt(), t1max = b.getInt();
        int t2min = b.getInt(), t2max = b.getInt();
        b.getInt(); // sjwmax
        int brpmin = b.getInt(), brpmax = b.getInt(), brpinc = b.getInt();

        // 2. 500 kbit/s bittiming számítása (87.5% sample point)
        int target = 500000, bt1 = 0, bt2 = 0, brp = 0;
        double best = Double.POSITIVE_INFINITY;

        for (int t1 = t1min; t1 <= t1max; t1++) {
            for (int t2 = t2min; t2 <= t2max; t2++) {
                long divisor = (long) target * (1 + t1 + t2);
                if (clock % divisor != 0) continue;
                int prescaler = (int) (clock / divisor);
                if (prescaler < brpmin || prescaler > brpmax || (prescaler - brpmin) % brpinc != 0)
                    continue;

                double score = Math.abs((1.0 + t1) / (1.0 + t1 + t2) - 0.875);
                if (score < best) {
                    best = score;
                    bt1 = t1;
                    bt2 = t2;
                    brp = prescaler;
                }
            }
        }

        if (brp == 0) {
            running.set(false);
            throw new Exception("Nincs megfelelő 500 kbit/s időzítés.");
        }

        // 3. Csatorna inicializálása NORMAL módban (flags = 0)
        writeControl(conn, iface, 0, 1, words(0x0000beef)); // Host format
        writeControl(conn, iface, 2, 0, words(0, 0));          // Stop
        writeControl(conn, iface, 1, 0, words(bt1 - 1, 1, bt2, 1, brp)); // 500 kbps
        writeControl(conn, iface, 2, 0, words(1, 0));          // Start NORMAL mode!

        lastTxEchoTime = SystemClock.elapsedRealtime();

        final UsbEndpoint epIn = in;
        final UsbEndpoint epOut = out;

        // A new receive-only cache for each connection; old RX threads cannot refresh it.
        final TsrDisplayState rxDisplay = new TsrDisplayState();
        displayTsr = rxDisplay;

        // 4. Folyamatos RX / TX-echo ürítő szál (megakadályozza a puffer megtelését)
        rxThread = new Thread(() -> {
            byte[] buf = new byte[Math.max(64, epIn.getMaxPacketSize())];
            while (running.get() && !Thread.currentThread().isInterrupted()) {
                int len = conn.bulkTransfer(epIn, buf, buf.length, 250);
                if (len < 20) continue;

                ByteBuffer rx = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
                int tag = rx.getInt();
                int id = rx.getInt();
                int dlc = rx.get() & 0xFF;
                rx.get(); // ch
                rx.get(); // flags
                rx.get(); // reserved
                byte[] data = new byte[8];
                rx.get(data);

                // Saját TX echo visszaigazolás
                if (tag != -1 && (id & 0x1FFFFFFF) == CAN_ID_NAVI_TSR) {
                    lastTxEchoTime = SystemClock.elapsedRealtime();
                }

                // Opcionális: TSR modul kimenetének (0x4CD) figyelése
                if (tag == -1 && id == CAN_ID_TSR_OUT && dlc == 5) {
                    rxDisplay.acceptRaw(data[0] & 0xFF, SystemClock.elapsedRealtime());
                    isCameraSourceActive = ((data[1] & 0x01) != 0);
                }
            }
        }, "UCAN-RX-Thread");

        // 5. 500 ms-os 0x5C6 küldő szál + Watchdog
        txThread = new Thread(() -> {
            int echoCounter = 1;
            while (running.get() && !Thread.currentThread().isInterrupted()) {
                try {
                    byte[] payload = build5C6Payload(currentSpeedKmh, isUrbanArea);

                    byte[] frame = ByteBuffer.allocate(20)
                            .order(ByteOrder.LITTLE_ENDIAN)
                            .putInt(echoCounter++)
                            .putInt(CAN_ID_NAVI_TSR)
                            .put((byte) 6) // DLC = 6 bájt!
                            .put((byte) 0) // channel 0
                            .put((byte) 0) // flags 0
                            .put((byte) 0) // reserved
                            .put(payload)  // 8 bájtos puffer (első 6 bájt megy ki)
                            .array();

                    int sent = conn.bulkTransfer(epOut, frame, frame.length, 500);
                    if (sent != frame.length) {
                        Log.e(TAG, "USB OUT hiba: " + sent);
                        break;
                    }

                    // Watchdog: ha 3 másodperce nem jött TX echo, leállunk (újraindításhoz)
                    if (SystemClock.elapsedRealtime() - lastTxEchoTime > ECHO_TIMEOUT_MS) {
                        Log.e(TAG, "TX echo timeout – UCAN kapcsolat megszakadt.");
                        break;
                    }

                    if (echoCounter > 0x7FFFFFF0) echoCounter = 1;
                    Thread.sleep(SEND_INTERVAL_MS);

                } catch (InterruptedException e) {
                    break;
                } catch (Exception e) {
                    Log.e(TAG, "Küldési kivétel", e);
                    break;
                }
            }
            stop(conn, iface);
        }, "UCAN-TX-Thread");

        rxThread.start();
        txThread.start();
        Log.i(TAG, "Nissan TSR 0x5C6 adás elindult (500 kbit/s).");
    }

    public void stop(UsbDeviceConnection conn, UsbInterface iface) {
        if (!running.getAndSet(false)) return;

        if (txThread != null) txThread.interrupt();
        if (rxThread != null) rxThread.interrupt();

        try {
            if (conn != null && iface != null) {
                writeControl(conn, iface, 2, 0, words(0, 0)); // CAN vezérlő leállítása
            }
        } catch (Exception e) {
            Log.w(TAG, "CAN vezérlő stop sikertelen (valószínűleg USB lecsatlakozott).");
        }
    }

    private static byte[] build5C6Payload(int speedKmh, boolean isUrban) {
        byte[] data = new byte[8]; // 20 bájtos gs_host_frame-hez 8 bájt kell, DLC=6 miatt csak az első 6 megy ki

        if (speedKmh > 0) {
            data[0] = encodeSpeedKmh(speedKmh);
            data[3] = (byte) 0xD4; // Érvényes úttípus
        } else {
            data[0] = (byte) 0x00; // Nincs adat
            data[3] = (byte) 0xD6; // Ismeretlen szakasz státusz
        }

        // D1-D2: Időbélyeg
        data[1] = (byte) 0xCB;
        data[2] = (byte) 0xF2;

        // D4: Fix régió bájt
        data[4] = (byte) 0x45;

        // D5: Belterület (0x58) vs. Külterület (0x54)
        data[5] = isUrban ? (byte) 0x58 : (byte) 0x54;

        return data;
    }

    private static byte encodeSpeedKmh(int speedKmh) {
        switch (speedKmh) {
            case 5:   return (byte) 0x0C;
            case 10:  return (byte) 0x1C;
            case 20:  return (byte) 0x2C;
            case 30:  return (byte) 0x3C;
            case 40:  return (byte) 0x4C;
            case 50:  return (byte) 0x5C;
            case 60:  return (byte) 0x6C;
            case 70:  return (byte) 0x7C;
            case 80:  return (byte) 0x8C;
            case 90:  return (byte) 0x9C;
            case 100: return (byte) 0xAC;
            case 110: return (byte) 0xBC;
            case 120: return (byte) 0xCC;
            case 130: return (byte) 0xD4;
            case 140: return (byte) 0xDC;
            default:
                // Egyéb köztes értékek (pl. 15, 25, 45) közelítése tízesekre
                int roundedTens = Math.min(12, Math.max(0, Math.round(speedKmh / 10.0f)));
                return (byte) ((roundedTens << 4) | 0x0C);
        }
    }
    private static byte[] words(int... values) {
        ByteBuffer b = ByteBuffer.allocate(values.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int v : values) b.putInt(v);
        return b.array();
    }

    private static void writeControl(UsbDeviceConnection c, UsbInterface i, int request, int value, byte[] payload) throws Exception {
        int n = c.controlTransfer(0x41, request, value, i.getId(), payload, payload.length, 1500);
        if (n != payload.length) {
            throw new Exception("USB konfiguráció sikertelen. Kérés=" + request + ", válasz=" + n);
        }
    }
}
