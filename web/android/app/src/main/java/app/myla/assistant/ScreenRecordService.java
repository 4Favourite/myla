package app.myla.assistant;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.MediaRecorder;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.util.DisplayMetrics;
import android.widget.Toast;
import androidx.core.app.NotificationCompat;

// Records the screen (video only) after the user taps Start now in Android's own dialog.
// The file is saved in Movies/Myla. A notification with a Stop button stays while it records.
public class ScreenRecordService extends Service {

  static final String ACTION_START = "app.myla.assistant.RECORD_START";
  static final String ACTION_STOP = "app.myla.assistant.RECORD_STOP";
  private static final String CHANNEL = "myla_recording";
  private static final int NOTIFICATION_ID = 4417;

  static volatile boolean running = false;

  private MediaProjection projection;
  private MediaRecorder recorder;
  private VirtualDisplay display;
  private ParcelFileDescriptor file;

  @Override
  public IBinder onBind(Intent intent) {
    return null;
  }

  @Override
  public int onStartCommand(Intent intent, int flags, int startId) {
    String action = intent == null ? null : intent.getAction();
    if (ACTION_STOP.equals(action)) {
      stopRecording();
      stopSelf();
      return START_NOT_STICKY;
    }
    if (ACTION_START.equals(action) && !running) {
      showNotification();
      try {
        startRecording(intent.getIntExtra("resultCode", 0), (Intent) intent.getParcelableExtra("data"));
      } catch (Exception e) {
        toast("Screen recording could not start: " + e.getMessage());
        stopRecording();
        stopSelf();
      }
    }
    return START_NOT_STICKY;
  }

  private void showNotification() {
    NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
    if (Build.VERSION.SDK_INT >= 26 && manager != null) {
      manager.createNotificationChannel(new NotificationChannel(CHANNEL, "Screen recording", NotificationManager.IMPORTANCE_LOW));
    }
    Intent stop = new Intent(this, ScreenRecordService.class);
    stop.setAction(ACTION_STOP);
    PendingIntent stopIntent = PendingIntent.getService(this, 1, stop, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    Notification notification = new NotificationCompat.Builder(this, CHANNEL)
      .setSmallIcon(R.drawable.ic_myla_tile)
      .setContentTitle("Recording the screen")
      .setContentText("Tap Stop to finish and save it.")
      .setOngoing(true)
      .addAction(0, "Stop", stopIntent)
      .build();
    if (Build.VERSION.SDK_INT >= 29) {
      startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
    } else {
      startForeground(NOTIFICATION_ID, notification);
    }
  }

  private void startRecording(int resultCode, Intent data) throws Exception {
    MediaProjectionManager manager = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
    projection = manager.getMediaProjection(resultCode, data);
    projection.registerCallback(
      new MediaProjection.Callback() {
        @Override
        public void onStop() {
          stopRecording();
        }
      },
      new Handler(Looper.getMainLooper())
    );

    DisplayMetrics metrics = getResources().getDisplayMetrics();
    int width = Math.min(metrics.widthPixels, 1080);
    int height = Math.round(metrics.heightPixels * (width / (float) metrics.widthPixels));
    width -= width % 2;
    height -= height % 2;

    ContentValues values = new ContentValues();
    values.put(MediaStore.Video.Media.DISPLAY_NAME, "Myla-" + System.currentTimeMillis() + ".mp4");
    values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
    if (Build.VERSION.SDK_INT >= 29) values.put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/Myla");
    Uri uri = getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values);
    file = getContentResolver().openFileDescriptor(uri, "w");

    recorder = new MediaRecorder();
    recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE);
    recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
    recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
    recorder.setVideoSize(width, height);
    recorder.setVideoFrameRate(30);
    recorder.setVideoEncodingBitRate(6_000_000);
    recorder.setOutputFile(file.getFileDescriptor());
    recorder.prepare();
    display = projection.createVirtualDisplay(
      "MylaRecording",
      width,
      height,
      metrics.densityDpi,
      DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
      recorder.getSurface(),
      null,
      null
    );
    recorder.start();
    running = true;
  }

  private void stopRecording() {
    boolean wasRunning = running;
    running = false;
    try {
      if (recorder != null) recorder.stop();
    } catch (RuntimeException ignored) {
      // nothing was recorded yet
    }
    try {
      if (recorder != null) recorder.release();
    } catch (Exception ignored) {
      // already released
    }
    recorder = null;
    if (display != null) display.release();
    display = null;
    if (projection != null) projection.stop();
    projection = null;
    try {
      if (file != null) file.close();
    } catch (Exception ignored) {
      // already closed
    }
    file = null;
    if (wasRunning) toast("Screen recording saved in Movies/Myla.");
  }

  private void toast(final String text) {
    new Handler(Looper.getMainLooper()).post(
      new Runnable() {
        @Override
        public void run() {
          Toast.makeText(getApplicationContext(), text, Toast.LENGTH_LONG).show();
        }
      }
    );
  }

  @Override
  public void onDestroy() {
    stopRecording();
    super.onDestroy();
  }
}
