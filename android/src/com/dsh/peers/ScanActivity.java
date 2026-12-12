package com.dsh.peers;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Bundle;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;
import androidx.camera.core.Preview;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.LifecycleRegistry;

import com.google.common.util.concurrent.ListenableFuture;
import com.google.mlkit.vision.barcode.BarcodeScanner;
import com.google.mlkit.vision.barcode.BarcodeScannerOptions;
import com.google.mlkit.vision.barcode.BarcodeScanning;
import com.google.mlkit.vision.barcode.common.Barcode;
import com.google.mlkit.vision.common.InputImage;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 相机取景识别连接码二维码。
 * 采用通用组件 CameraX（预览/自动方向/自动对焦）+ ML Kit（端侧解码），
 * 不再手写 Camera2 旋转矩阵，方向、对焦、识别均由组件处理。
 * 命中 DSHG1- 连接码即落盘并返回首页。
 */
public class ScanActivity extends Activity implements LifecycleOwner {

    private static final int REQ_CAMERA = 1;

    private final LifecycleRegistry registry = new LifecycleRegistry(this);

    private PreviewView previewView;
    private ExecutorService worker;
    private BarcodeScanner scanner;
    private ProcessCameraProvider cameraProvider;
    private volatile boolean done = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE);
        worker = Executors.newSingleThreadExecutor();
        BarcodeScannerOptions options = new BarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
                .build();
        scanner = BarcodeScanning.getClient(options);
        buildLayout();
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera();
        } else {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
        }
    }

    private void buildLayout() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        // CameraX 预览：方向、比例、连续对焦全部由组件处理。
        previewView = new PreviewView(this);
        root.addView(previewView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // 中央圆角取景框叠加。
        View overlay = new View(this) {
            @Override
            protected void onDraw(Canvas c) {
                int w = getWidth(), h = getHeight();
                int size = Math.min(w, h) - dp(70);
                int left = (w - size) / 2, top = (h - size) / 2;
                Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(dp(3));
                p.setColor(0xFF35689B);
                RectF rect = new RectF(left, top, left + size, top + size);
                c.drawRoundRect(rect, dp(14), dp(14), p);
            }
        };
        root.addView(overlay, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        TextView tip = new TextView(this);
        tip.setText("将连接码二维码放入框内，自动识别");
        tip.setTextColor(Color.WHITE);
        tip.setTextSize(15);
        tip.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        tp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        tp.bottomMargin = dp(120);
        root.addView(tip, tp);

        // 顶部返回条：留出状态栏高度，避免与系统栏重叠。
        int statusBar = 0;
        int resId = getResources().getIdentifier("status_bar_height", "dimen", "android");
        if (resId > 0) statusBar = getResources().getDimensionPixelSize(resId);

        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.VERTICAL);
        topBar.setPadding(0, statusBar, 0, 0);

        TextView back = new TextView(this);
        back.setText("‹ 返回");
        back.setTextColor(Color.WHITE);
        back.setTextSize(18);
        back.setPadding(dp(18), dp(14), dp(18), dp(14));
        back.setOnClickListener(v -> finish());
        topBar.addView(back);

        root.addView(topBar, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START));

        setContentView(root);
    }

    private void startCamera() {
        ListenableFuture<ProcessCameraProvider> future = ProcessCameraProvider.getInstance(this);
        future.addListener(() -> {
            try {
                cameraProvider = future.get();

                Preview preview = new Preview.Builder().build();
                preview.setSurfaceProvider(previewView.getSurfaceProvider());

                ImageAnalysis analysis = new ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        // 提高分析帧分辨率，中距离小码也有足够像素可解。
                        .setTargetResolution(new android.util.Size(1280, 720))
                        .build();
                analysis.setAnalyzer(worker, this::analyze);

                CameraSelector back = CameraSelector.DEFAULT_BACK_CAMERA;
                cameraProvider.unbindAll();
                cameraProvider.bindToLifecycle(this, back, preview, analysis);
            } catch (Exception e) {
                Log.e("Scan", "camera bind failed", e);
                Toast.makeText(ScanActivity.this, "相机打不开", Toast.LENGTH_SHORT).show();
                finish();
            }
        }, getMainExecutor());
    }

    private void analyze(@NonNull ImageProxy image) {
        if (done || scanner == null || image.getImage() == null) {
            image.close();
            return;
        }
        try {
            InputImage input = InputImage.fromMediaImage(
                    image.getImage(), image.getImageInfo().getRotationDegrees());
            scanner.process(input)
                    .addOnSuccessListener(codes -> {
                        for (Barcode b : codes) {
                            String v = b.getRawValue() != null
                                    ? b.getRawValue() : b.getDisplayValue();
                            if (v != null && !v.isEmpty()) {
                                handle(v);
                                break;
                            }
                        }
                    })
                    .addOnCompleteListener(t -> image.close());
        } catch (Exception e) {
            image.close();
        }
    }

    private void handle(String raw) {
        if (done) return;
        ConnectionCode cc = ConnectionCode.parse(raw);
        if (cc == null) return; // 不是本应用连接码，继续等下一帧。
        done = true;
        onScanned(cc);
    }

    private void onScanned(ConnectionCode code) {
        try {
            new NetworkStore(this).add(code);
        } catch (Exception e) {
            Toast.makeText(this, "保存失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
        Vibrator v = (Vibrator) getSystemService(VIBRATOR_SERVICE);
        if (v != null) {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                v.vibrate(VibrationEffect.createOneShot(80, VibrationEffect.DEFAULT_AMPLITUDE));
            } else {
                v.vibrate(60);
            }
        }
        Toast.makeText(this, "已加入网络 " + code.net, Toast.LENGTH_SHORT).show();
        finish();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_CAMERA && grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startCamera();
        } else {
            Toast.makeText(this, "需要相机权限才能扫码", Toast.LENGTH_SHORT).show();
            finish();
        }
    }

    // ---- LifecycleOwner 转发，供 CameraX 绑定与自动解绑 ----

    @NonNull
    @Override
    public Lifecycle getLifecycle() {
        return registry;
    }

    @Override
    protected void onStart() {
        super.onStart();
        registry.handleLifecycleEvent(Lifecycle.Event.ON_START);
    }

    @Override
    protected void onResume() {
        super.onResume();
        registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME);
    }

    @Override
    protected void onPause() {
        registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE);
        super.onPause();
    }

    @Override
    protected void onStop() {
        registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY);
        if (cameraProvider != null) cameraProvider.unbindAll();
        if (scanner != null) scanner.close();
        if (worker != null) worker.shutdown();
        super.onDestroy();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
