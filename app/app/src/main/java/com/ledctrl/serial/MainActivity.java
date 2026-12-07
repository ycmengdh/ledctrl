package com.ledctrl.serial;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import com.hoho.android.usbserial.driver.UsbSerialDriver;
import com.hoho.android.usbserial.driver.UsbSerialPort;
import com.hoho.android.usbserial.driver.UsbSerialProber;
import com.hoho.android.usbserial.util.SerialInputOutputManager;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final String USB_PERMISSION = "com.ledctrl.serial.USB_PERMISSION";
    private static final String REQUEST_TOKEN = "request_token";
    private static final int BAUD_RATE = 9600;
    private static final int WRITE_TIMEOUT_MS = 1000;
    private static final int MAX_LOG_CHARS = 12_000;
    private static final String HEX_DIGITS = "0123456789ABCDEF";
    private static final int FRAME_HEADER = 0xA0;
    private static final int MAX_BRIGHTNESS = 255;
    private static final int SLIDER_INTERVAL_MS = 50;
    private static final int NO_PENDING_BRIGHTNESS = -1;

    private final ExecutorService serialWorker = Executors.newSingleThreadExecutor();
    private final List<Button> sendButtons = new ArrayList<>();
    private UsbManager usbManager;
    private Session session;
    private UsbSerialPort permissionPort;
    private PendingIntent permissionIntent;
    private String permissionToken;
    private Button connectButton;
    private EditText brightnessInput;
    private SeekBar brightnessSlider;
    private TextView brightnessStatus;
    private int pendingSliderBrightness = NO_PENDING_BRIGHTNESS;
    private final Runnable flushSlider = this::sendPendingSliderBrightness;
    private int lastNonzeroBrightness;
    private TextView status;
    private ScrollView logScroll;
    private TextView logView;

    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (USB_PERMISSION.equals(intent.getAction())) {
                if (permissionPort == null
                        || !permissionToken.equals(intent.getStringExtra(REQUEST_TOKEN))) {
                    return;
                }
                UsbSerialPort port = permissionPort;
                clearPermissionRequest();
                if (usbManager.hasPermission(port.getDriver().getDevice())) {
                    openPort(port);
                } else {
                    updateControls("未获得 USB 串口权限");
                }
            } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(intent.getAction())) {
                UsbDevice detached = detachedDevice(intent);
                if (session != null && session.device.equals(detached)) {
                    disconnect("USB 串口已拔出");
                } else if (permissionPort != null
                        && permissionPort.getDriver().getDevice().equals(detached)) {
                    disconnect("USB 串口已拔出");
                }
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        usbManager = (UsbManager) getSystemService(USB_SERVICE);
        lastNonzeroBrightness = getPreferences(MODE_PRIVATE).getInt("last_brightness", MAX_BRIGHTNESS);
        createUi();
        IntentFilter filter = new IntentFilter(USB_PERMISSION);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerLegacyUsbReceiver(filter);
        }
        updateControls("未连接");
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private void registerLegacyUsbReceiver(IntentFilter filter) {
        // Before API 33, a signature permission restricts the app's permission callback.
        registerReceiver(usbReceiver, filter, getPackageName() + ".permission.USB_RECEIVER", null);
    }

    private void createUi() {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setFocusableInTouchMode(true);
        content.setBackgroundColor(Color.rgb(242, 247, 247));
        int padding = dp(16);
        content.setPadding(padding, padding, padding, padding);
        if (Build.VERSION.SDK_INT >= 35) {
            content.setOnApplyWindowInsetsListener((view, insets) -> {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout());
                view.setPadding(padding + bars.left, padding + bars.top,
                        padding + bars.right, padding + bars.bottom);
                return insets;
            });
        }
        setContentView(content);

        TextView title = new TextView(this);
        title.setText(R.string.app_name);
        title.setTextSize(25);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        content.addView(title);

        TextView parameters = new TextView(this);
        parameters.setText(R.string.serial_parameters);
        parameters.setTextSize(14);
        content.addView(parameters);

        LinearLayout connectionRow = new LinearLayout(this);
        connectionRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        status = new TextView(this);
        status.setTextSize(14);
        connectionRow.addView(status, new LinearLayout.LayoutParams(0, -2, 1));
        connectButton = new Button(this);
        connectButton.setOnClickListener(view -> {
            if (session == null) {
                selectPort();
            } else {
                disconnect("已断开");
            }
        });
        connectionRow.addView(connectButton);
        content.addView(connectionRow);

        LinearLayout powerRow = new LinearLayout(this);
        Button turnOn = addSendButton(powerRow, R.string.led_on,
                () -> applySelectedBrightness(lastNonzeroBrightness));
        Button turnOff = addSendButton(powerRow, R.string.led_off, () -> applySelectedBrightness(0));
        turnOn.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        turnOff.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        content.addView(powerRow);

        LinearLayout brightnessRow = new LinearLayout(this);
        brightnessRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        brightnessInput = new EditText(this);
        brightnessInput.setHint(R.string.brightness_hint);
        brightnessInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        brightnessInput.setFilters(new InputFilter[] {new InputFilter.LengthFilter(3)});
        brightnessInput.setSingleLine(true);
        brightnessInput.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        brightnessInput.setText(Integer.toString(lastNonzeroBrightness));
        brightnessInput.setOnEditorActionListener((view, action, event) -> {
            if (action == android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                    && session != null && session.ready) {
                applyBrightness();
                return true;
            }
            return false;
        });
        brightnessRow.addView(brightnessInput, new LinearLayout.LayoutParams(0, -2, 1));
        addSendButton(brightnessRow, R.string.brightness_apply, this::applyBrightness);
        content.addView(brightnessRow);

        brightnessSlider = new SeekBar(this);
        brightnessSlider.setMax(MAX_BRIGHTNESS);
        brightnessSlider.setProgress(lastNonzeroBrightness);
        brightnessSlider.setContentDescription(getString(R.string.brightness_hint));
        brightnessSlider.setMinimumHeight(dp(48));
        brightnessSlider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser) {
                    brightnessInput.setError(null);
                    brightnessInput.setText(Integer.toString(progress));
                    if (pendingSliderBrightness == NO_PENDING_BRIGHTNESS) {
                        seekBar.postDelayed(flushSlider, SLIDER_INTERVAL_MS);
                    }
                    pendingSliderBrightness = progress;
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                seekBar.removeCallbacks(flushSlider);
                sendPendingSliderBrightness();
            }
        });
        content.addView(brightnessSlider, new LinearLayout.LayoutParams(-1, -2));

        brightnessStatus = new TextView(this);
        brightnessStatus.setText(R.string.brightness_unconfirmed);
        content.addView(brightnessStatus);

        LinearLayout logHeader = new LinearLayout(this);
        logHeader.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView logTitle = new TextView(this);
        logTitle.setText(R.string.serial_log);
        logTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        logHeader.addView(logTitle, new LinearLayout.LayoutParams(0, -2, 1));
        Button clear = new Button(this, null, android.R.attr.borderlessButtonStyle);
        clear.setText("清空");
        clear.setOnClickListener(view -> logView.setText("", TextView.BufferType.EDITABLE));
        logHeader.addView(clear);
        content.addView(logHeader);

        logScroll = new ScrollView(this);
        GradientDrawable logBackground = new GradientDrawable();
        logBackground.setColor(Color.rgb(20, 39, 43));
        logBackground.setCornerRadius(dp(10));
        logScroll.setBackground(logBackground);
        logView = new TextView(this);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setTextColor(Color.rgb(208, 246, 234));
        logView.setTextSize(14);
        logView.setPadding(dp(12), dp(12), dp(12), dp(12));
        logView.setText("", TextView.BufferType.EDITABLE);
        logScroll.addView(logView);
        content.addView(logScroll, new LinearLayout.LayoutParams(-1, 0, 1));
    }

    private Button addSendButton(LinearLayout row, int label, Runnable action) {
        Button button = new Button(this);
        button.setText(label);
        button.setOnClickListener(view -> action.run());
        row.addView(button);
        sendButtons.add(button);
        return button;
    }

    private void applyBrightness() {
        int brightness;
        try {
            brightness = Integer.parseInt(brightnessInput.getText().toString());
        } catch (NumberFormatException error) {
            brightness = -1;
        }
        if (brightness < 0 || brightness > MAX_BRIGHTNESS) {
            brightnessInput.setError(getString(R.string.brightness_invalid));
            return;
        }
        applySelectedBrightness(brightness);
        ((android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                .hideSoftInputFromWindow(brightnessInput.getWindowToken(), 0);
        brightnessInput.clearFocus();
    }

    private void applySelectedBrightness(int brightness) {
        cancelPendingSliderBrightness();
        brightnessSlider.setProgress(brightness);
        brightnessInput.setError(null);
        brightnessInput.setText(Integer.toString(brightness));
        sendBrightness(brightness, false);
    }

    private void cancelPendingSliderBrightness() {
        brightnessSlider.removeCallbacks(flushSlider);
        pendingSliderBrightness = NO_PENDING_BRIGHTNESS;
    }

    private void sendPendingSliderBrightness() {
        Session current = session;
        if (pendingSliderBrightness == NO_PENDING_BRIGHTNESS || current == null
                || !current.ready || current.stopping || current.sliderWriteInProgress) {
            return;
        }
        int brightness = pendingSliderBrightness;
        pendingSliderBrightness = NO_PENDING_BRIGHTNESS;
        sendBrightness(brightness, true);
    }

    private void selectPort() {
        List<UsbSerialPort> ports = new ArrayList<>();
        for (UsbSerialDriver driver : UsbSerialProber.getDefaultProber().findAllDrivers(usbManager)) {
            ports.addAll(driver.getPorts());
        }
        if (ports.isEmpty()) {
            if (usbManager.getDeviceList().isEmpty()) {
                updateControls("未检测到 USB 设备，请检查 OTG 连接");
            } else {
                List<String> ids = new ArrayList<>();
                for (UsbDevice device : usbManager.getDeviceList().values()) {
                    ids.add(String.format(Locale.ROOT, "%04X:%04X",
                            device.getVendorId(), device.getProductId()));
                }
                updateControls("未识别到 USB 串口设备");
                appendLog("检测到 USB 设备 " + TextUtils.join(", ", ids));
            }
        } else if (ports.size() == 1) {
            requestPermission(ports.get(0));
        } else {
            String[] names = new String[ports.size()];
            for (int i = 0; i < ports.size(); i++) {
                names[i] = portLabel(ports.get(i));
            }
            new AlertDialog.Builder(this)
                    .setTitle("选择 USB 串口")
                    .setItems(names, (dialog, index) -> requestPermission(ports.get(index)))
                    .setNegativeButton("取消", null)
                    .show();
        }
    }

    private void requestPermission(UsbSerialPort port) {
        UsbDevice device = port.getDriver().getDevice();
        if (usbManager.hasPermission(device)) {
            openPort(port);
            return;
        }

        permissionPort = port;
        permissionToken = UUID.randomUUID().toString();
        Intent result = new Intent(USB_PERMISSION).setPackage(getPackageName())
                .putExtra(REQUEST_TOKEN, permissionToken);
        // The immutable callback keeps our token. The USB manager reports the grant separately.
        permissionIntent = PendingIntent.getBroadcast(this, 0, result,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_CANCEL_CURRENT);
        updateControls("等待 USB 授权…");
        try {
            usbManager.requestPermission(device, permissionIntent);
        } catch (RuntimeException error) {
            clearPermissionRequest();
            updateControls("无法请求 USB 权限");
            appendLog("USB 授权失败 · " + error);
        }
    }

    private void clearPermissionRequest() {
        if (permissionIntent != null) {
            permissionIntent.cancel();
        }
        permissionIntent = null;
        permissionPort = null;
        permissionToken = null;
    }

    private void openPort(UsbSerialPort port) {
        Session current = new Session(port);
        session = current;
        updateControls("正在连接…");
        serialWorker.execute(() -> {
            if (current.stopping) {
                return;
            }
            try {
                current.connection = usbManager.openDevice(current.device);
                if (current.connection == null) {
                    throw new IOException("无法打开 USB 设备");
                }
                port.open(current.connection);
                port.setParameters(BAUD_RATE, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE);
                port.setFlowControl(UsbSerialPort.FlowControl.NONE);
                if (current.stopping) {
                    return;
                }
                current.reader = new SerialInputOutputManager(port, new SerialInputOutputManager.Listener() {
                    @Override
                    public void onNewData(byte[] data) {
                        String line = "RX  " + toHex(data);
                        runOnUiThread(() -> {
                            if (session == current) {
                                appendLog(line);
                                for (byte value : data) {
                                    acceptEchoByte(current, value & 0xFF);
                                }
                            }
                        });
                    }

                    @Override
                    public void onRunError(Exception error) {
                        serialFailed(current, "接收失败", error);
                    }
                });
                current.reader.start();
                runOnUiThread(() -> {
                    if (session == current && !current.stopping) {
                        current.ready = true;
                        updateControls("已连接 · " + portLabel(port));
                    }
                });
            } catch (IOException | RuntimeException error) {
                serialFailed(current, "连接失败", error);
            }
        });
    }

    private void acceptEchoByte(Session current, int value) {
        if (current.echoLength == 0) {
            if (value == FRAME_HEADER) {
                current.echoLength = 1;
            }
        } else if (current.echoLength == 1) {
            current.echoBrightness = value;
            current.echoLength = 2;
        } else if (value == ((FRAME_HEADER + current.echoBrightness) & 0xFF)) {
            int brightness = current.echoBrightness;
            current.echoLength = 0;
            brightnessStatus.setText(getString(R.string.brightness_confirmed, brightness));
            if (brightness > 0) {
                lastNonzeroBrightness = brightness;
                getPreferences(MODE_PRIVATE).edit().putInt("last_brightness", brightness).apply();
            }
        } else if (current.echoBrightness == FRAME_HEADER) {
            current.echoBrightness = value;
        } else {
            current.echoLength = value == FRAME_HEADER ? 1 : 0;
        }
    }

    private static byte[] brightnessFrame(int brightness) {
        return new byte[] {(byte) FRAME_HEADER, (byte) brightness, (byte) (FRAME_HEADER + brightness)};
    }

    private void sendBrightness(int brightness, boolean fromSlider) {
        Session current = session;
        if (current == null || !current.ready || current.stopping) {
            return;
        }
        byte[] frame = brightnessFrame(brightness);
        if (fromSlider) {
            current.sliderWriteInProgress = true;
        }
        serialWorker.execute(() -> {
            if (current.stopping) {
                return;
            }
            try {
                current.port.write(frame, WRITE_TIMEOUT_MS);
                runOnUiThread(() -> {
                    if (session != current) {
                        return;
                    }
                    appendLog("TX  " + toHex(frame));
                    if (fromSlider) {
                        current.sliderWriteInProgress = false;
                        if (pendingSliderBrightness != NO_PENDING_BRIGHTNESS) {
                            brightnessSlider.removeCallbacks(flushSlider);
                            brightnessSlider.postDelayed(flushSlider, SLIDER_INTERVAL_MS);
                        }
                    }
                });
            } catch (IOException | RuntimeException error) {
                serialFailed(current, "发送失败", error);
            }
        });
    }

    private void serialFailed(Session current, String message, Exception error) {
        if (current.stopping) {
            return;
        }
        current.stopping = true;
        runOnUiThread(() -> {
            if (session == current) {
                appendLog(message + " · " + error);
                disconnect(message + "，请重新连接");
            }
        });
    }

    private void disconnect(String message) {
        cancelPendingSliderBrightness();
        clearPermissionRequest();
        Session current = session;
        session = null;
        if (current != null) {
            current.stopping = true;
            serialWorker.execute(current::close);
        }
        brightnessStatus.setText(R.string.brightness_unconfirmed);
        updateControls(message);
    }

    private void updateControls(String message) {
        status.setText(message);
        connectButton.setEnabled(permissionPort == null && (session == null || session.ready));
        connectButton.setText(session == null ? "连接 USB 串口" : "断开");
        brightnessSlider.setEnabled(session != null && session.ready);
        for (Button button : sendButtons) {
            button.setEnabled(session != null && session.ready);
        }
    }

    private void appendLog(String line) {
        Editable log = logView.getEditableText();
        log.append(line).append('\n');
        if (log.length() > MAX_LOG_CHARS) {
            int firstNewline = TextUtils.indexOf(log, '\n', log.length() - MAX_LOG_CHARS);
            log.delete(0, firstNewline + 1);
        }
        logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private static String portLabel(UsbSerialPort port) {
        UsbDevice device = port.getDriver().getDevice();
        String product = device.getProductName();
        if (TextUtils.isEmpty(product)) {
            product = String.format(Locale.ROOT, "%04X:%04X",
                    device.getVendorId(), device.getProductId());
        }
        return product + " / 端口 " + (port.getPortNumber() + 1);
    }

    @SuppressWarnings("deprecation")
    private static UsbDevice detachedDevice(Intent intent) {
        if (Build.VERSION.SDK_INT >= 33) {
            return intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice.class);
        }
        return intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
    }

    private static String toHex(byte[] data) {
        StringBuilder text = new StringBuilder(data.length * 3);
        for (byte value : data) {
            if (text.length() > 0) {
                text.append(' ');
            }
            text.append(HEX_DIGITS.charAt((value & 0xFF) >>> 4));
            text.append(HEX_DIGITS.charAt(value & 0x0F));
        }
        return text.toString();
    }

    @Override
    protected void onDestroy() {
        unregisterReceiver(usbReceiver);
        disconnect("已断开");
        serialWorker.shutdown();
        super.onDestroy();
    }

    private static final class Session {
        final UsbSerialPort port;
        final UsbDevice device;
        volatile boolean stopping;
        boolean ready;
        boolean sliderWriteInProgress;
        int echoLength;
        int echoBrightness;
        UsbDeviceConnection connection;
        SerialInputOutputManager reader;

        Session(UsbSerialPort port) {
            this.port = port;
            this.device = port.getDriver().getDevice();
        }

        void close() {
            if (reader != null) {
                reader.stop();
            }
            if (port.isOpen()) {
                try {
                    port.close();
                } catch (IOException ignored) {
                    // The adapter may already have been unplugged.
                }
            } else if (connection != null) {
                connection.close();
            }
        }
    }
}
