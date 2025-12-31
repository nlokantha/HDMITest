package com.c3labs.hdmitest;

import com.c3labs.hdmitest.util.JniCameraCall;

import android.app.Service;
import android.util.Log;
import android.util.Size;
import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;
import android.os.SystemClock;

public class HdmiService extends Service {

    private static String TAG = "HdmiService";

    private boolean loop = true;
    private boolean isHdmiIn = false;
    private final boolean debug = true;
    private OnHdmiStatusListener mOnHdmiStatusListener;
    private Size curDriverDimension = null;

    /**
     * OnHdmiStatusListener
     */
    public interface OnHdmiStatusListener {
        void onHdmiStatusChange(boolean isHdmiIn, Size driverDimension);
    }

    /**
     * HdmiBinder
     */
    public class HdmiBinder extends Binder {
        /**
         * 获取当前Service的实例
         *
         * @return
         */
        public HdmiService getService() {
            return HdmiService.this;
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        Log.i(TAG, "HdmiService onCreate()");
        // Open the native device when service starts
        JniCameraCall.openDevice();
        new Thread(mScanHdmiIn).start();
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        Log.i(TAG, "HdmiService onDestroy()");
        loop = false;
        this.mOnHdmiStatusListener = null;
        // Close native device
        JniCameraCall.closeDevice();
    }

    /**
     * 返回一个Binder对象
     */
    @Override
    public IBinder onBind(Intent intent) {
        return new HdmiBinder();
    }

    @Override
    public boolean onUnbind(Intent intent) {
        Log.i(TAG, "onUnbind");
        loop = false;
        return super.onUnbind(intent);
    }

    public void setOnHdmiStatusListener(OnHdmiStatusListener hdmiStatusListener) {
        this.mOnHdmiStatusListener = hdmiStatusListener;
        if (hdmiStatusListener == null) {
            stopSelf();
        }
    }

    private volatile boolean mPaused = false;
    private final Object pauseLock = new Object();
    private volatile boolean isSamplingPaused = false;

    public void pauseSampling() {
        Log.d(TAG, "pauseSampling: Requesting pause...");
        mPaused = true;
        synchronized (pauseLock) {
            while (!isSamplingPaused) {
                try {
                    // Wait for the loop to verify it has paused
                    Log.d(TAG, "pauseSampling: Waiting for confirmation...");
                    pauseLock.wait(100);
                    // We use a timeout just in case, but it should be fast
                    if (isSamplingPaused)
                        break;
                    // If it timed out and still not paused, we might be stuck in sleep or native
                    // call
                    // loop will check mPaused soon
                } catch (InterruptedException e) {
                    e.printStackTrace();
                }
            }
        }
        // Force close here just to be double sure, though loop should have done it
        // JniCameraCall.closeDevice();
        Log.d(TAG, "pauseSampling: Paused confirmed.");
    }

    public void resumeSampling() {
        Log.d(TAG, "resumeSampling");
        mPaused = false;
        synchronized (pauseLock) {
            pauseLock.notifyAll(); // Wake up the loop if it was waiting
        }
    }

    Runnable mScanHdmiIn = new Runnable() {
        @Override
        public void run() {
            isHdmiIn = false;
            while (loop) {
                if (mPaused) {
                    if (!isSamplingPaused) {
                        Log.d(TAG, "Loop: Pausing now. Closing device.");
                        JniCameraCall.closeDevice();
                        isSamplingPaused = true;
                        synchronized (pauseLock) {
                            pauseLock.notifyAll(); // Notify main thread
                        }
                    }
                    synchronized (pauseLock) {
                        try {
                            pauseLock.wait(500); // Wait here while paused
                        } catch (InterruptedException e) {
                            e.printStackTrace();
                        }
                    }
                    continue;
                }

                if (isSamplingPaused) {
                    // We are waking up
                    Log.d(TAG, "Loop: Resuming. Opening device.");
                    JniCameraCall.openDevice();
                    isSamplingPaused = false;
                }

                int[] format = JniCameraCall.getFormat();
                if (format != null && format.length > 0) {
                    curDriverDimension = new Size(format[0], format[1]);
                    if (debug)
                        Log.i(TAG, "format != null format[2] = " + format[2] + " w=" + format[0] + " h=" + format[1]);
                    if (format[2] != 0 && isHdmiIn != true) {
                        Log.i(TAG, "hdmi is plug");
                        isHdmiIn = true;
                        // wait activity bind service success
                        while (mOnHdmiStatusListener == null) {
                            try {
                                Thread.sleep(200);
                            } catch (InterruptedException e) {
                                e.printStackTrace();
                            }
                            if (!loop)
                                break;
                        }
                        if (mOnHdmiStatusListener != null) {
                            mOnHdmiStatusListener.onHdmiStatusChange(isHdmiIn, curDriverDimension);
                        }
                    } else if (format[2] == 0 && isHdmiIn != false) {
                        Log.i(TAG, "hdmi is unplug");
                        isHdmiIn = false;
                        // wait activity bind service success
                        while (mOnHdmiStatusListener == null) {
                            try {
                                Thread.sleep(200);
                            } catch (InterruptedException e) {
                                e.printStackTrace();
                            }
                            if (!loop)
                                break;
                        }
                        if (mOnHdmiStatusListener != null) {
                            mOnHdmiStatusListener.onHdmiStatusChange(isHdmiIn, curDriverDimension);
                        }
                    } else {
                        // Log.i(TAG, "hdmi is no change");
                    }
                    curDriverDimension = null;
                }
                SystemClock.sleep(500);
            }
        }
    };
}
