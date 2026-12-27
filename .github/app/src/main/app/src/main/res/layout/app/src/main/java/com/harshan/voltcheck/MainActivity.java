package com.harshan.voltcheck;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {

    private TextView tvStatus, tvWatts, tvTier, tvCurrent, tvVoltage, tvTemp, tvEta, tvDiagnosis;
    private Button btnDiagnose;

    private BatteryManager batteryManager;
    private Handler handler = new Handler();
    private boolean isCharging = false;
    private float batteryTemp = 0f;
    private float batteryVoltage = 0f;
    private int batteryLevel = 0;

    private boolean isTesting = false;
    private List<Double> wattSamples = new ArrayList<>();
    private long lastAlertTime = 0;
    private static final String CHANNEL_ID = "voltcheck_alerts";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        tvStatus = findViewById(R.id.tvStatus);
        tvWatts = findViewById(R.id.tvWatts);
        tvTier = findViewById(R.id.tvTier);
        tvCurrent = findViewById(R.id.tvCurrent);
        tvVoltage = findViewById(R.id.tvVoltage);
        tvTemp = findViewById(R.id.tvTemp);
        tvEta = findViewById(R.id.tvEta);
        tvDiagnosis = findViewById(R.id.tvDiagnosis);
        btnDiagnose = findViewById(R.id.btnDiagnose);

        batteryManager = (BatteryManager) getSystemService(Context.BATTERY_SERVICE);
        createNotificationChannel();

        registerReceiver(batteryReceiver, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));

        btnDiagnose.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startBottleneckTest();
            }
        });

        handler.post(updateRunnable);
    }

    private BroadcastReceiver batteryReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            int status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING
                    || status == BatteryManager.BATTERY_STATUS_FULL;

            int tempRaw = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0);
            batteryTemp = tempRaw / 10.0f;

            int voltRaw = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0);
            batteryVoltage = voltRaw / 1000.0f;

            batteryLevel = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, 0);
        }
    };

    private Runnable updateRunnable = new Runnable() {
        @Override
        public void run() {
            updateReadings();
            handler.postDelayed(this, 1000);
        }
    };

    private void updateReadings() {
        long currentMicroAmps = 0;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            currentMicroAmps = batteryManager.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
        }

        double currentMa = Math.abs(currentMicroAmps) / 1000.0;
        if (currentMa < 10 && Math.abs(currentMicroAmps) > 50) {
            currentMa = Math.abs(currentMicroAmps);
        }

        double watts = (currentMa / 1000.0) * batteryVoltage;

        tvCurrent.setText(String.format(Locale.US, "%.0f mA", currentMa));
        tvVoltage.setText(String.format(Locale.US, "%.2f V", batteryVoltage));
        tvTemp.setText(String.format(Locale.US, "%.1f °C", batteryTemp));
        tvWatts.setText(String.format(Locale.US, "%.1f W", watts));

        if (isCharging) {
            tvStatus.setText("Charging • Level: " + batteryLevel + "%");
            if (watts >= 30) {
                tvTier.setText("SUPER / FAST CHARGE");
                tvWatts.setTextColor(0xFF3FB950);
            } else if (watts >= 12) {
                tvTier.setText("STANDARD FAST");
                tvWatts.setTextColor(0xFF58A6FF);
            } else {
                tvTier.setText("SLOW / TRICKLE");
                tvWatts.setTextColor(0xFFF85149);
            }

            double remainingMah = 5000.0 * ((100 - batteryLevel) / 100.0);
            if (currentMa > 100) {
                int mins = (int) ((remainingMah / currentMa) * 60);
                tvEta.setText(mins + " min");
            } else {
                tvEta.setText("Calculating...");
            }

            if (isTesting) {
                wattSamples.add(watts);
            }

            if (System.currentTimeMillis() - lastAlertTime > 120000) {
                if (batteryTemp >= 41.0f) {
                    sendAlert("High Battery Heat Warning",
                            "Battery reached " + batteryTemp + "°C. Charging speed may throttle.");
                    lastAlertTime = System.currentTimeMillis();
                } else if (watts < 6.0 && batteryLevel < 80) {
                    sendAlert("Slow Charging Detected",
                            "Only " + String.format(Locale.US, "%.1fW", watts) + ". Check cable or adapter.");
                    lastAlertTime = System.currentTimeMillis();
                }
            }
        } else {
            tvStatus.setText("Unplugged • Level: " + batteryLevel + "%");
            tvTier.setText("DISCHARGING");
            tvWatts.setTextColor(0xFF8B949E);
            tvEta.setText("--");
        }
    }

    private void startBottleneckTest() {
        if (!isCharging) {
            tvDiagnosis.setText("Please plug in your charger first, then tap Run Test.");
            return;
        }
        isTesting = true;
        wattSamples.clear();
        btnDiagnose.setEnabled(false);
        btnDiagnose.setText("Scanning cable & adapter (10s)...");
        tvDiagnosis.setText("Analyzing live wattage stability, voltage drop, and temperature...");

        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                finishBottleneckTest();
            }
        }, 10000);
    }

    private void finishBottleneckTest() {
        isTesting = false;
        btnDiagnose.setEnabled(true);
        btnDiagnose.setText("Run 10s Cable / Adapter Test");

        if (wattSamples.isEmpty()) {
            tvDiagnosis.setText("No charging data captured. Make sure the charger stays plugged in.");
            return;
        }

        double minW = Double.MAX_VALUE, maxW = 0, sumW = 0;
        for (double w : wattSamples) {
            if (w < minW) minW = w;
            if (w > maxW) maxW = w;
            sumW += w;
        }
        double avgW = sumW / wattSamples.size();
        double dropPct = maxW > 0 ? ((maxW - minW) / maxW) * 100.0 : 0;

        String verdict;
        if (batteryTemp >= 39.5f) {
            verdict = "RESULT: PHONE THERMAL THROTTLING\nYour cable and adapter are likely fine. Battery temp is "
                    + batteryTemp + "°C, so your phone is lowering power to stay cool. Remove case or stop heavy use.";
        } else if (avgW < 8.0) {
            verdict = "RESULT: ADAPTER / HANDSHAKE PROBLEM\nAverage power is only "
                    + String.format(Locale.US, "%.1fW", avgW)
                    + ". The charger isn't negotiating fast charge. Test with another wall brick first.";
        } else if (dropPct > 28.0) {
            verdict = "RESULT: FAULTY CABLE OR LOOSE PORT\nPower fluctuated by "
                    + String.format(Locale.US, "%.0f%%", dropPct)
                    + " (" + String.format(Locale.US, "%.1fW", minW) + " to "
                    + String.format(Locale.US, "%.1fW", maxW)
                    + "). Try flipping the USB-C connector 180° or swapping the wire.";
        } else {
            verdict = "RESULT: HEALTHY CHARGING\nStable average of "
                    + String.format(Locale.US, "%.1fW", avgW)
                    + " with only " + String.format(Locale.US, "%.0f%%", dropPct)
                    + " fluctuation at " + batteryTemp + "°C.";
        }
        tvDiagnosis.setText(verdict);
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID, "VoltCheck Alerts", NotificationManager.IMPORTANCE_HIGH);
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) manager.createNotificationChannel(channel);
        }
    }

    private void sendAlert(String title, String message) {
        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder = new Notification.Builder(this, CHANNEL_ID);
        } else {
            builder = new Notification.Builder(this);
        }
        builder.setSmallIcon(android.R.drawable.ic_lock_idle_charging)
                .setContentTitle(title)
                .setContentText(message)
                .setAutoCancel(true);

        NotificationManager manager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager != null) manager.notify((int) System.currentTimeMillis(), builder.build());
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacks(updateRunnable);
        try {
            unregisterReceiver(batteryReceiver);
        } catch (Exception ignored) {}
    }
}
