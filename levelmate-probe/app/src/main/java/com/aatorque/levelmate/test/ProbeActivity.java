package com.aatorque.levelmate.test;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.BluetoothStatusCodes;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.UUID;

/** Phone-only LevelMate connection and packet capture. No V-Sport, OBD, or background dependencies. */
@SuppressLint("MissingPermission")
public final class ProbeActivity extends Activity {
    private static final UUID SERVICE = uuid("aa10");
    private static final UUID SIDE = uuid("aa13"), FRONT = uuid("aa14"), TEMP = uuid("aa20");
    private static UUID uuid(String shortUuid) {
        return UUID.fromString("0000" + shortUuid + "-0000-1000-8000-00805f9b34fb");
    }
    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    private static final int PERMISSION_REQUEST = 11, SAVE_REQUEST = 12;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LinkedHashMap<String, ScanResult> found = new LinkedHashMap<>();
    private final ArrayList<String> addresses = new ArrayList<>();
    private final StringBuilder console = new StringBuilder();
    private final SimpleDateFormat time = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US);
    private BluetoothAdapter adapter;
    private BluetoothLeScanner scanner;
    private ScanCallback scanning;
    private BluetoothGatt client;
    private final ArrayList<BluetoothGattCharacteristic> channels = new ArrayList<>();
    private int nextChannel;
    private UUID expectedOperation;
    private boolean reading;
    private long operationSequence;
    private Integer side, front;
    private Float temperature;
    private boolean subscribed, destroyed;
    private int packets;
    private File capture;
    private ArrayAdapter<String> deviceRows;
    private TextView status, logView, summary;
    private ScrollView scroll;
    private Button scanButton, disconnectButton, requestButton;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        capture = new File(getFilesDir(), "LevelMate-Capture.txt"); // append across launches
        BluetoothManager manager = getSystemService(BluetoothManager.class);
        adapter = manager == null ? null : manager.getAdapter();
        makeUi();
        append("SESSION START probe=0.1 sdk=" + Build.VERSION.SDK_INT + " model=" + Build.MODEL);
        setStatus("Not connected");
    }

    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }
    private TextView text(String value, int sp) {
        TextView v = new TextView(this); v.setText(value); v.setTextSize(sp);
        v.setTextColor(Color.rgb(232, 232, 232)); return v;
    }
    private Button button(String value, Runnable action) {
        Button b = new Button(this); b.setText(value); b.setAllCaps(false);
        b.setOnClickListener(v -> action.run()); return b;
    }
    private void makeUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL); root.setPadding(dp(14),dp(12),dp(14),dp(12));
        root.setBackgroundColor(Color.rgb(20,22,25));
        TextView title = text("LevelMate connection test", 22);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD); root.addView(title);
        status = text("", 16); status.setPadding(0,dp(8),0,dp(4)); root.addView(status);
        summary = text("Waiting for leveling readings", 14); root.addView(summary);
        LinearLayout top = new LinearLayout(this); top.setGravity(Gravity.CENTER_VERTICAL);
        scanButton = button("Scan for LevelMate", this::scan);
        disconnectButton = button("Disconnect", () -> disconnect("User"));
        top.addView(scanButton, new LinearLayout.LayoutParams(0,dp(52),1));
        top.addView(disconnectButton, new LinearLayout.LayoutParams(0,dp(52),1));
        root.addView(top);
        TextView hint = text("Select your LevelMate. Close the official app first. Keep this screen open during capture.", 13);
        root.addView(hint);
        ListView devices = new ListView(this);
        deviceRows = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1);
        devices.setAdapter(deviceRows);
        devices.setOnItemClickListener((parent,view,position,id) -> {
            if (position >= addresses.size()) return;
            ScanResult result = found.get(addresses.get(position));
            if (result != null) connect(result.getDevice());
        });
        root.addView(devices,new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,dp(110)));
        LinearLayout ops = new LinearLayout(this);
        requestButton = button("Read current values", this::readCurrent);
        Button save = button("Save capture", this::saveCapture);
        ops.addView(requestButton,new LinearLayout.LayoutParams(0,dp(52),1));
        ops.addView(save,new LinearLayout.LayoutParams(0,dp(52),1));
        root.addView(ops);
        logView = text("",12); logView.setTypeface(Typeface.MONOSPACE); logView.setTextIsSelectable(true);
        scroll = new ScrollView(this); scroll.setFillViewport(true); scroll.addView(logView);
        root.addView(scroll,new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,0,1));
        setContentView(root);
        refreshButtons();
    }
    private void append(String event) {
        appendAt(System.currentTimeMillis(), SystemClock.elapsedRealtime(), event);
    }
    private void appendAt(long wall, long elapsed, String event) {
        String line = time.format(new Date(wall)) + " elapsed=" + elapsed + " " + event + "\n";
        try (FileOutputStream out = new FileOutputStream(capture, true)) {
            out.write(line.getBytes(StandardCharsets.UTF_8));
        } catch (Exception error) {
            line += "CAPTURE FILE ERROR: " + error.getClass().getSimpleName() + "\n";
            Toast.makeText(this,"Capture write failed",Toast.LENGTH_SHORT).show();
        }
        console.append(line);
        if (console.length() > 24000) console.delete(0, console.length() - 18000);
        logView.setText(console);
        scroll.post(() -> scroll.fullScroll(ScrollView.FOCUS_DOWN));
    }
    private void setStatus(String value) {
        status.setText(value);
        refreshButtons();
    }
    private void refreshButtons() {
        scanButton.setEnabled(client == null && scanning == null);
        disconnectButton.setEnabled(client != null || scanning != null);
        requestButton.setEnabled(client != null && subscribed && expectedOperation == null && !reading);
    }

    private String[] requiredPermissions() {
        return Build.VERSION.SDK_INT >= 31
                ? new String[] {Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT}
                : new String[] {Manifest.permission.ACCESS_FINE_LOCATION};
    }
    private boolean allowed() {
        for (String permission : requiredPermissions())
            if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) return false;
        return true;
    }
    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == PERMISSION_REQUEST) {
            if (allowed()) scan(); else { append("Bluetooth permission denied"); setStatus("Permission required"); }
        }
    }

    private void scan() {
        if (destroyed || client != null || scanning != null) return;
        if (!allowed()) { requestPermissions(requiredPermissions(), PERMISSION_REQUEST); return; }
        try {
            if (adapter == null || !adapter.isEnabled()) {
                append("Bluetooth unavailable or switched off"); setStatus("Enable Bluetooth in Settings"); return;
            }
            scanner = adapter.getBluetoothLeScanner();
            if (scanner == null) { append("No BLE scanner"); return; }
            found.clear(); addresses.clear(); deviceRows.clear();
            ScanCallback callback = new ScanCallback() {
                @Override public void onScanResult(int callbackType, ScanResult result) {
                    main.post(() -> {
                        if (scanning != this || destroyed) return;
                        try { offer(result); } catch (SecurityException e) { disconnect("Permission revoked"); }
                    });
                }
                @Override public void onScanFailed(int errorCode) {
                    main.post(() -> {
                        if (scanning != this) return;
                        append("SCAN FAILED code=" + errorCode); stopScan(); setStatus("Scan failed");
                    });
                }
            };
            scanning = callback;
            scanner.startScan(null,new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),callback);
            append("SCAN START (12 seconds)"); setStatus("Scanning…");
            main.postDelayed(() -> {
                if (scanning != callback) return;
                stopScan(); setStatus(found.isEmpty() ? "No LevelMate found" : "Select your LevelMate");
                append("SCAN COMPLETE matches=" + found.size());
            },12000);
        } catch (RuntimeException e) {
            stopScan(); append("SCAN ERROR " + e.getClass().getSimpleName()); setStatus("Scan failed");
        }
    }
    private void offer(ScanResult result) {
        String advertised = result.getScanRecord() == null ? null : result.getScanRecord().getDeviceName();
        String name = advertised != null ? advertised : result.getDevice().getName();
        String normalized = name == null ? "" : name.toLowerCase(Locale.US).replace(" ","").replace("-","");
        boolean named = normalized.contains("levelmate") || normalized.contains("lvlmate");
        boolean uuid = result.getScanRecord() != null && result.getScanRecord().getServiceUuids() != null
                && result.getScanRecord().getServiceUuids().contains(new ParcelUuid(SERVICE));
        if (!named && !uuid) return;
        String address = result.getDevice().getAddress();
        if (found.containsKey(address)) { found.put(address,result); return; }
        if (found.size() >= 20) return;
        found.put(address,result); addresses.add(address);
        String label = (name == null ? "Unnamed BLE service match" : name) + "  " + result.getRssi() + " dBm\n" + address;
        deviceRows.add(label);
        append("DISCOVERED " + label.replace('\n',' ') + " nameMatch=" + named + " serviceMatch=" + uuid);
    }
    private void stopScan() {
        ScanCallback old = scanning; scanning = null;
        try { if (old != null && scanner != null) scanner.stopScan(old); }
        catch (RuntimeException e) { append("STOP SCAN " + e.getClass().getSimpleName()); }
        scanner = null; refreshButtons();
    }

    private void connect(BluetoothDevice device) {
        if (client != null || destroyed || !allowed()) return;
        stopScan();
        packets=0; side=null; front=null; temperature=null; channels.clear();
        nextChannel=0; expectedOperation=null; reading=false;
        summary.setText("Waiting for leveling readings");
        try {
            append("CONNECT " + device.getAddress() + " name=" + device.getName());
            setStatus("Connecting…");
            BluetoothGatt next = device.connectGatt(this,false,callbacks,BluetoothDevice.TRANSPORT_LE);
            if (next == null) { append("CONNECT returned null"); setStatus("Connection failed"); return; }
            client=next; refreshButtons();
            main.postDelayed(() -> {
                if (client == next && !subscribed) disconnect("Connection/discovery/subscription timeout");
            },25000);
        } catch (RuntimeException error) {
            append("CONNECT ERROR " + error.getClass().getSimpleName());
            disconnect("Connection failed");
        }
    }

    private final BluetoothGattCallback callbacks = new BluetoothGattCallback() {
        @Override public void onConnectionStateChange(BluetoothGatt gatt,int code,int state) {
            main.post(() -> {
                if (destroyed || client != gatt) return;
                append("GATT STATE status=" + code + " state=" + state);
                if (code != BluetoothGatt.GATT_SUCCESS || state == BluetoothProfile.STATE_DISCONNECTED) {
                    disconnect("Link closed status=" + code); return;
                }
                if (state == BluetoothProfile.STATE_CONNECTED) {
                    setStatus("Connected — discovering services");
                    try { if (!gatt.discoverServices()) disconnect("discoverServices rejected"); }
                    catch (RuntimeException e) { disconnect("Discover error " + e.getClass().getSimpleName()); }
                }
            });
        }
        @Override public void onServicesDiscovered(BluetoothGatt gatt,int code) {
            main.post(() -> {
                if (destroyed || client != gatt) return;
                append("SERVICES status=" + code);
                if (code != BluetoothGatt.GATT_SUCCESS) { disconnect("Service discovery failed"); return; }
                try {
                    for (BluetoothGattService s : gatt.getServices()) {
                        append("SERVICE " + s.getUuid());
                        for (BluetoothGattCharacteristic ch : s.getCharacteristics()) {
                            append("CHAR " + ch.getUuid() + " props=0x" + Integer.toHexString(ch.getProperties()));
                            for (BluetoothGattDescriptor d : ch.getDescriptors()) append("DESC " + d.getUuid());
                        }
                    }
                    BluetoothGattService service = gatt.getService(SERVICE);
                    if (service == null) { disconnect("Expected LevelMate service AA10 missing"); return; }
                    BluetoothGattCharacteristic sideChannel = service.getCharacteristic(SIDE);
                    BluetoothGattCharacteristic frontChannel = service.getCharacteristic(FRONT);
                    if (sideChannel == null || frontChannel == null) { disconnect("Required AA13/AA14 missing"); return; }
                    channels.add(sideChannel); channels.add(frontChannel);
                    BluetoothGattCharacteristic tempChannel = service.getCharacteristic(TEMP);
                    if (tempChannel != null) channels.add(tempChannel);
                    else append("Optional temperature AA20 missing");
                    nextChannel=0; reading=false; advance(gatt);
                } catch (RuntimeException e) { disconnect("Service setup error " + e.getClass().getSimpleName()); }
            });
        }
        @Override public void onDescriptorWrite(BluetoothGatt gatt,BluetoothGattDescriptor d,int code) {
            final UUID id=d.getCharacteristic().getUuid();
            main.post(() -> {
                if (destroyed || client != gatt || reading || !CCCD.equals(d.getUuid()) || !id.equals(expectedOperation)) return;
                append("CCCD " + id + " status=" + code);
                expectedOperation=null;
                if (code != BluetoothGatt.GATT_SUCCESS && !TEMP.equals(id)) { disconnect("Required subscription failed"); return; }
                nextChannel++; advance(gatt);
            });
        }
        @Override public void onCharacteristicChanged(BluetoothGatt gatt,BluetoothGattCharacteristic c,byte[] value) {
            notification(gatt,c.getUuid(),value);
        }
        @Override public void onCharacteristicChanged(BluetoothGatt gatt,BluetoothGattCharacteristic c) {
            if (Build.VERSION.SDK_INT < 33) notification(gatt,c.getUuid(),c.getValue());
        }
        @Override public void onCharacteristicRead(BluetoothGatt gatt,BluetoothGattCharacteristic c,byte[] value,int code) {
            readResult(gatt,c.getUuid(),value,code);
        }
        @Override public void onCharacteristicRead(BluetoothGatt gatt,BluetoothGattCharacteristic c,int code) {
            if (Build.VERSION.SDK_INT < 33) readResult(gatt,c.getUuid(),c.getValue(),code);
        }
    };

    // Android GATT permits only one outstanding operation. Subscribe to each
    // CCCD in sequence, then read the initial snapshot in sequence.
    // No characteristic writes or device configuration changes.
    private void advance(BluetoothGatt gatt) {
        if (destroyed || client != gatt) return;
        if (nextChannel >= channels.size()) {
            expectedOperation=null;
            if (!reading) {
                subscribed=true; reading=true; nextChannel=0;
                append("SUBSCRIPTIONS COMPLETE; reading current values");
                setStatus("Connected — reading initial values");
                advance(gatt);
            } else {
                reading=false; setStatus("Connected — listening");
                append("INITIAL/MANUAL READ COMPLETE");
            }
            return;
        }
        BluetoothGattCharacteristic ch=channels.get(nextChannel);
        UUID id=ch.getUuid();
        boolean accepted=false;
        try {
            if (reading) {
                if ((ch.getProperties() & BluetoothGattCharacteristic.PROPERTY_READ) != 0) {
                    expectedOperation=id; accepted=gatt.readCharacteristic(ch);
                }
            } else {
                int props=ch.getProperties();
                byte[] value=(props & BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0
                        ? BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                        : (props & BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
                          ? BluetoothGattDescriptor.ENABLE_INDICATION_VALUE : null;
                BluetoothGattDescriptor desc=ch.getDescriptor(CCCD);
                if (value != null && desc != null && gatt.setCharacteristicNotification(ch,true)) {
                    expectedOperation=id;
                    if (Build.VERSION.SDK_INT >= 33)
                        accepted=gatt.writeDescriptor(desc,value)==BluetoothStatusCodes.SUCCESS;
                    else { desc.setValue(value); accepted=gatt.writeDescriptor(desc); }
                }
            }
            append((reading?"READ ":"SUBSCRIBE ") + id + " accepted=" + accepted);
            if (!accepted) {
                expectedOperation=null;
                if (!reading && !TEMP.equals(id)) { disconnect("Required subscription rejected"); return; }
                nextChannel++; advance(gatt); return;
            }
            final long operation=++operationSequence;
            // A missing callback leaves Android's GATT queue indeterminate.
            main.postDelayed(() -> {
                if (client==gatt && expectedOperation!=null && expectedOperation.equals(id)
                        && operationSequence==operation)
                    disconnect("GATT operation timeout " + id);
            },5000);
        } catch (RuntimeException e) { disconnect("GATT error " + e.getClass().getSimpleName()); }
        refreshButtons();
    }
    private void readResult(BluetoothGatt gatt, UUID id, byte[] value, int code) {
        final byte[] bytes=value==null?null:value.clone();
        final long wall=System.currentTimeMillis(), elapsed=SystemClock.elapsedRealtime();
        main.post(() -> {
            if (destroyed || client!=gatt || !reading || !id.equals(expectedOperation)) return;
            expectedOperation=null;
            if (code==BluetoothGatt.GATT_SUCCESS) accept(wall,elapsed,"READ",id,bytes);
            else append("READ FAILED " + id + " status=" + code);
            nextChannel++; advance(gatt);
        });
    }
    private void notification(BluetoothGatt gatt, UUID id, byte[] value) {
        if (!SIDE.equals(id) && !FRONT.equals(id) && !TEMP.equals(id)) return;
        final byte[] bytes=value==null?null:value.clone();
        final long wall=System.currentTimeMillis(), elapsed=SystemClock.elapsedRealtime();
        main.post(() -> {
            if (destroyed || client!=gatt) return;
            packets++; accept(wall,elapsed,"NOTIFY #"+packets,id,bytes);
        });
    }
    private void accept(long wall,long elapsed,String kind,UUID id,byte[] bytes) {
        String decoded;
        if (SIDE.equals(id) || FRONT.equals(id)) {
            Integer value=LevelMateProtocol.signed16(bytes);
            if (SIDE.equals(id)) side=value; else front=value;
            decoded=value==null?"INVALID":String.format(Locale.US,"%+.2f in (raw %d)",value*0.25,value);
        } else {
            temperature=LevelMateProtocol.temperature(bytes);
            decoded=temperature==null?"INVALID":String.format(Locale.US,"%.2f C",temperature);
        }
        appendAt(wall,elapsed,kind+" "+id+" bytes="+LevelMateProtocol.hex(bytes)+" decoded="+decoded);
        updateSummary();
    }
    private void updateSummary() {
        String result="Notifications: " + packets;
        if (side!=null && front!=null) {
            double[] c=LevelMateProtocol.corners(side,front);
            result+=String.format(Locale.US,"\nSide %+.2f in | Front %+.2f in\nRaise LF %.2f  RF %.2f  LR %.2f  RR %.2f in",
                    side*0.25,front*0.25,c[0],c[1],c[2],c[3]);
        } else result+="\nWaiting for both valid leveling axes";
        if (temperature!=null) result+=String.format(Locale.US,"\nTemperature %.1f °F",temperature*1.8+32);
        summary.setText(result);
    }
    private void readCurrent() {
        if (client==null || !subscribed || expectedOperation!=null || reading) return;
        nextChannel=0; reading=true;
        append("MANUAL READ SNAPSHOT"); setStatus("Connected — reading");
        advance(client);
    }
    private void disconnect(String reason) {
        stopScan();
        BluetoothGatt old=client; client=null; subscribed=false; expectedOperation=null;
        reading=false; channels.clear(); side=null; front=null; temperature=null;
        if (old!=null) {
            try { old.disconnect(); } catch (RuntimeException ignored) {}
            try { old.close(); } catch (RuntimeException ignored) {}
        }
        summary.setText("No live leveling readings");
        append("DISCONNECT "+reason);
        setStatus("Not connected — "+reason);
    }

    private void saveCapture() {
        Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE); intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_TITLE,"LevelMate-Capture-" + new SimpleDateFormat("yyyyMMdd-HHmmss",Locale.US).format(new Date()) + ".txt");
        startActivityForResult(intent,SAVE_REQUEST);
    }
    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if (request!=SAVE_REQUEST || result!=RESULT_OK || data==null || data.getData()==null) return;
        try (FileInputStream source=new FileInputStream(capture);
             OutputStream destination=getContentResolver().openOutputStream(data.getData(),"wt")) {
            if (destination==null) throw new IllegalStateException("No destination");
            byte[] buffer=new byte[8192];
            int n; while ((n=source.read(buffer))!=-1) destination.write(buffer,0,n);
            Toast.makeText(this,"Capture saved",Toast.LENGTH_LONG).show();
        } catch (Exception e) { append("EXPORT ERROR " + e.getClass().getSimpleName()); }
    }
    @Override protected void onStop() {
        super.onStop();
        if (client!=null || scanning!=null) disconnect("Screen left");
    }
    @Override protected void onDestroy() {
        destroyed=true; disconnect("Activity ended");
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
