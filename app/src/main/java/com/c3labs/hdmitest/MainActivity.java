package com.c3labs.hdmitest;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CameraMetadata;
import android.hardware.camera2.CaptureRequest;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.util.Log;
import android.util.Size;
import android.view.Surface;
import android.view.TextureView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.graphics.Insets;

import java.util.Arrays;

public class MainActivity extends AppCompatActivity {
    private static final String TAG = "MainActivity";
    private TextureView textureView;
    private CameraDevice cameraDevice;
    private CameraCaptureSession cameraCaptureSessions;
    private CaptureRequest.Builder captureRequestBuilder;
    private Size imageDimension;
    private HdmiService mHdmiService;
    private boolean mPaused = false;
    private Handler mBackgroundHandler;
    private HandlerThread mBackgroundThread;
    private android.util.Range<Integer> bestFpsRange;
    private Surface mSurface;

    private static final int REQUEST_CAMERA_PERMISSION = 200;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_main);
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main), (v, insets) -> {
            Insets systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom);
            return insets;
        });

        textureView = findViewById(R.id.textureView);
        textureView.setSurfaceTextureListener(textureListener);
    }

    TextureView.SurfaceTextureListener textureListener = new TextureView.SurfaceTextureListener() {
        @Override
        public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
            Log.d(TAG, "onSurfaceTextureAvailable");
            tryOpenCamera();
        }

        @Override
        public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) {
        }

        @Override
        public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
            closeCamera();
            return true;
        }

        @Override
        public void onSurfaceTextureUpdated(SurfaceTexture surface) {
        }
    };

    private final ServiceConnection conn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            Log.i(TAG, "onServiceConnected");
            mHdmiService = ((HdmiService.HdmiBinder) service).getService();
            mHdmiService.setOnHdmiStatusListener(new HdmiService.OnHdmiStatusListener() {
                @Override
                public void onHdmiStatusChange(boolean isHdmiIn, Size driverDimension) {
                    if (mPaused)
                        return;
                    Log.i(TAG, "onHdmiStatusChange isHdmiIn = " + isHdmiIn);

                    if (driverDimension != null) {
                        imageDimension = driverDimension;
                    }

                    if (isHdmiIn && imageDimension != null) {
                        runOnUiThread(() -> tryOpenCamera());
                    } else {
                        runOnUiThread(() -> closeCamera());
                    }
                }
            });
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            mHdmiService = null;
        }
    };

    private void tryOpenCamera() {
        if (mPaused) {
            Log.i(TAG, "tryOpenCamera: activity paused; skip");
            return;
        }

        if (textureView.isAvailable() && imageDimension != null) {
            // Pause the HDMI service sampling to avoid driver conflicts
            if (mHdmiService != null) {
                mHdmiService.pauseSampling();
            }
            // Add a delay to allow native driver to clean up
            new Handler().postDelayed(() -> openCamera(), 2000);
        } else {
            Log.i(TAG, "tryOpenCamera: Waiting for surface or dimen. Surface=" + textureView.isAvailable() + " Dimen="
                    + imageDimension);
        }
    }

    private void openCamera() {
        if (cameraDevice != null)
            return; // Already opened

        Log.d(TAG, "openCamera");
        CameraManager manager = null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            manager = (CameraManager) getSystemService(Context.CAMERA_SERVICE);
        }
        try {
            String cameraId = selectCameraId(manager);
            if (cameraId == null) {
                Log.e(TAG, "No usable camera found");
                return;
            }
            Log.d(TAG, "Opening camera: " + cameraId);

            if (ActivityCompat.checkSelfPermission(this,
                    Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, new String[] { Manifest.permission.CAMERA },
                        REQUEST_CAMERA_PERMISSION);
                return;
            }
            manager.openCamera(cameraId, stateCallback, mBackgroundHandler);
        } catch (CameraAccessException e) {
            e.printStackTrace();
        }
    }

    /**
     * Prefer external facing camera; fallback to last id.
     */
    private String selectCameraId(CameraManager manager) throws CameraAccessException {
        String[] cameraIds = manager.getCameraIdList();
        if (cameraIds == null || cameraIds.length == 0) {
            return null;
        }

        String lastId = cameraIds[cameraIds.length - 1];
        for (String cid : cameraIds) {
            CameraCharacteristics chars = manager.getCameraCharacteristics(cid);
            Integer facing = chars.get(CameraCharacteristics.LENS_FACING);
            Log.d(TAG, "Camera ID: " + cid + " Facing: " + facing);

            android.hardware.camera2.params.StreamConfigurationMap map = chars
                    .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            if (map != null) {
                Size[] sizes = map.getOutputSizes(SurfaceTexture.class);
                if (sizes != null) {
                    Log.d(TAG, "Supported sizes for " + cid + ": " + Arrays.toString(sizes));
                    if (imageDimension != null) {
                        Size chosen = chooseBestSize(imageDimension, sizes);
                        Log.d(TAG, "Best size found: " + chosen);
                        // Do NOT overwrite imageDimension. Trust HdmiService.
                        // if (chosen != null) {
                        // imageDimension = chosen;
                        // }
                    }
                }
            }

            android.util.Range<Integer>[] rates = chars
                    .get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
            if (rates != null) {
                bestFpsRange = chooseStableFpsRange(rates);
            }
            Log.d(TAG, "Selected FPS Range: " + bestFpsRange);

            if (facing != null && facing == CameraCharacteristics.LENS_FACING_EXTERNAL) {
                return cid;
            }
        }
        return lastId; // fallback heuristic
    }

    private Size chooseBestSize(Size desired, Size[] candidates) {
        Size best = null;
        for (Size s : candidates) {
            if (s.getWidth() == desired.getWidth() && s.getHeight() == desired.getHeight()) {
                return s; // exact match
            }
            if (best == null) {
                best = s;
                continue;
            }
            // Prefer the smallest size that is >= desired; else keep previous best
            boolean notSmaller = s.getWidth() >= desired.getWidth() && s.getHeight() >= desired.getHeight();
            boolean bestNotSmaller = best.getWidth() >= desired.getWidth() && best.getHeight() >= desired.getHeight();
            if (notSmaller && !bestNotSmaller) {
                best = s;
            } else if (notSmaller == bestNotSmaller) {
                int area = s.getWidth() * s.getHeight();
                int bestArea = best.getWidth() * best.getHeight();
                if (area < bestArea) {
                    best = s;
                }
            }
        }
        return best;
    }

    /**
     * Prefer a fixed FPS range at or below 30 to avoid overloading HDMI/camera
     * drivers.
     */
    private android.util.Range<Integer> chooseStableFpsRange(android.util.Range<Integer>[] ranges) {
        android.util.Range<Integer> bestFixedUnder30 = null;
        android.util.Range<Integer> lowestFixed = null;
        android.util.Range<Integer> lowestVariable = null;
        for (android.util.Range<Integer> r : ranges) {
            Log.d(TAG, "FPS Range: " + r.toString());
            boolean isFixed = r.getLower().equals(r.getUpper());
            if (isFixed) {
                if (r.getUpper() <= 30) {
                    if (bestFixedUnder30 == null || r.getUpper() > bestFixedUnder30.getUpper()) {
                        bestFixedUnder30 = r;
                    }
                }
                if (lowestFixed == null || r.getUpper() < lowestFixed.getUpper()) {
                    lowestFixed = r;
                }
            } else {
                if (lowestVariable == null || r.getUpper() < lowestVariable.getUpper()
                        || (r.getUpper().equals(lowestVariable.getUpper())
                                && r.getLower() < lowestVariable.getLower())) {
                    lowestVariable = r;
                }
            }
        }
        // Prefer fixed <=30 first
        if (bestFixedUnder30 != null) {
            return bestFixedUnder30;
        }
        // Then variable <=30
        if (lowestVariable != null && lowestVariable.getUpper() <= 30) {
            return lowestVariable;
        }
        // Then any variable range (like 15-60) to avoid forcing high fixed rates
        if (lowestVariable != null) {
            return lowestVariable;
        }
        // Only as last resort use fixed high rate
        if (lowestFixed != null) {
            return lowestFixed;
        }
        return ranges[0];
    }

    @SuppressLint("NewApi")
    private final CameraDevice.StateCallback stateCallback = new CameraDevice.StateCallback() {
        @Override
        public void onOpened(@NonNull CameraDevice camera) {
            Log.d(TAG, "onOpened");
            cameraDevice = camera;
            createCameraPreview();
        }

        @Override
        public void onDisconnected(@NonNull CameraDevice camera) {
            Log.d(TAG, "onDisconnected");
            cameraDevice.close();
            if (mHdmiService != null) {
                mHdmiService.resumeSampling();
            }
        }

        @Override
        public void onError(@NonNull CameraDevice camera, int error) {
            Log.e(TAG, "onError: " + error);
            if (cameraDevice != null) {
                cameraDevice.close();
                cameraDevice = null;
            }
            if (mHdmiService != null) {
                mHdmiService.resumeSampling();
            }
            runOnUiThread(() -> Toast.makeText(MainActivity.this, "Camera error: " + error, Toast.LENGTH_SHORT).show());
        }
    };

    @SuppressLint("NewApi")
    private void createCameraPreview() {
        try {
            Log.d(TAG, "createCameraPreview with dimen: " + imageDimension);
            SurfaceTexture texture = textureView.getSurfaceTexture();
            assert texture != null;
            texture.setDefaultBufferSize(imageDimension.getWidth(), imageDimension.getHeight());

            mSurface = new Surface(texture);
            captureRequestBuilder = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            captureRequestBuilder.addTarget(mSurface);

            Log.d(TAG, "Creating capture session...");

            cameraDevice.createCaptureSession(Arrays.asList(mSurface), new CameraCaptureSession.StateCallback() {
                @Override
                public void onConfigured(@NonNull CameraCaptureSession cameraCaptureSession) {
                    Log.e(TAG, ">>> onConfigured START <<<");
                    if (cameraDevice == null) {
                        Log.w(TAG, "Camera closed before session configured");
                        return;
                    }
                    cameraCaptureSessions = cameraCaptureSession;
                    Log.e(TAG, ">>> About to call updatePreview() <<<");
                    try {
//                        updatePreview();
                        Log.e(TAG, ">>> updatePreview() returned successfully <<<");
                    } catch (Exception e) {
                        Log.e(TAG, ">>> updatePreview FAILED <<<", e);
                    }
                    Log.e(TAG, ">>> onConfigured END <<<");
                }

                @Override
                public void onConfigureFailed(@NonNull CameraCaptureSession cameraCaptureSession) {
                    Log.e(TAG, "onConfigureFailed");
                    Toast.makeText(MainActivity.this, "Configuration failed", Toast.LENGTH_SHORT).show();
                }
            }, mBackgroundHandler);
        } catch (CameraAccessException e) {
            e.printStackTrace();
        }
    }

    private void updatePreview() {
        Log.d(TAG, "updatePreview: #########################");
        if (null == cameraDevice) {
            Log.e(TAG, "updatePreview: cameraDevice is null");
            return;
        }

        try {
            Log.d(TAG, "updatePreview: Creating TEMPLATE_PREVIEW request...");
            // Use TEMPLATE_PREVIEW for display (standard behavior)
            captureRequestBuilder = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);

            // Reuse the existing surface
            if (mSurface != null) {
                captureRequestBuilder.addTarget(mSurface);
            } else {
                Log.e(TAG, "updatePreview: mSurface is null!");
                return;
            }

            Log.d(TAG, "updatePreview: Setting CONTROL_MODE_AUTO and FPS range: " + bestFpsRange);

            // Re-enable AUTO mode so AE state works, BUT we must explicitly disable AF/AE
            // for HDMI
//            captureRequestBuilder.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO);
//            captureRequestBuilder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF);
//            captureRequestBuilder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF);

            // Set FPS range if found
            if (bestFpsRange != null) {
                captureRequestBuilder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, bestFpsRange);
            }

            cameraCaptureSessions.setRepeatingRequest(captureRequestBuilder.build(),
                    new CameraCaptureSession.CaptureCallback() {
                        @Override
                        public void onCaptureStarted(@NonNull CameraCaptureSession session,
                                @NonNull CaptureRequest request, long timestamp, long frameNumber) {
                            super.onCaptureStarted(session, request, timestamp, frameNumber);
                            if (frameNumber % 30 == 0) {
                                Log.d(TAG, "onCaptureStarted: frame=" + frameNumber);
                            }
                        }

                        @Override
                        public void onCaptureFailed(@NonNull CameraCaptureSession session,
                                @NonNull CaptureRequest request,
                                @NonNull android.hardware.camera2.CaptureFailure failure) {
                            super.onCaptureFailed(session, request, failure);
                            Log.e(TAG, "onCaptureFailed: reason=" + failure.getReason());
                        }
                    }, mBackgroundHandler);
            Log.d(TAG, "Preview request submitted successfully");
        } catch (CameraAccessException e) {
            Log.e(TAG, "Failed to submit preview request", e);
            e.printStackTrace();
        }
    }

    private void closeCamera() {
        if (cameraCaptureSessions != null) {
            try {
                cameraCaptureSessions.stopRepeating();
                cameraCaptureSessions.abortCaptures();
            } catch (Exception e) {
                Log.w(TAG, "closeCamera: unable to stop session", e);
            }
            cameraCaptureSessions.close();
            cameraCaptureSessions = null;
        }
        if (null != cameraDevice) {
            cameraDevice.close();
            cameraDevice = null;
        }
        if (mSurface != null) {
            mSurface.release();
            mSurface = null;
        }
        if (mHdmiService != null) {
            mHdmiService.resumeSampling();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        mPaused = false;
        startBackgroundThread();
        if (textureView.isAvailable()) {
            // Bind service
            Intent intent = new Intent(this, HdmiService.class);
            bindService(intent, conn, Context.BIND_AUTO_CREATE);
        } else {
            textureView.setSurfaceTextureListener(textureListener);
            // When texture available, we should probably bind service then?
            // But simpler to bind here and let the callback wait/check texture.
            // Actually callback calls openCamera -> checks permissions -> ...
            Intent intent = new Intent(this, HdmiService.class);
            bindService(intent, conn, Context.BIND_AUTO_CREATE);
        }
    }

    @Override
    protected void onPause() {
        mPaused = true;
        closeCamera();
        stopBackgroundThread();
        try {
            unbindService(conn);
        } catch (Exception e) {
            e.printStackTrace();
        }
        super.onPause();
    }

    private void startBackgroundThread() {
        mBackgroundThread = new HandlerThread("Camera Background");
        mBackgroundThread.start();
        mBackgroundHandler = new Handler(mBackgroundThread.getLooper());
    }

    private void stopBackgroundThread() {
        if (mBackgroundThread != null) {
            mBackgroundThread.quitSafely();
            try {
                mBackgroundThread.join();
                mBackgroundThread = null;
                mBackgroundHandler = null;
            } catch (InterruptedException e) {
                e.printStackTrace();
            }
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
            @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_CAMERA_PERMISSION) {
            if (grantResults[0] == PackageManager.PERMISSION_DENIED) {
                Toast.makeText(this, "Camera permission needed", Toast.LENGTH_LONG).show();
                finish();
            } else {
                openCamera(); // Retry
            }
        }
    }
}