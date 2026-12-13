package app.myla.assistant;

import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {

  // Sent by the Quick Settings tile and the "Talk to Myla" icon shortcut.
  static final String VOICE_ACTION = "app.myla.assistant.VOICE";

  @Override
  public void onCreate(Bundle savedInstanceState) {
    // Register Myla's own phone-actions plugin before the app starts.
    registerPlugin(MylaDevicePlugin.class);
    super.onCreate(savedInstanceState);
    keepClearOfSystemBars();
    handleVoiceIntent(getIntent());
  }

  // Newer Android draws apps under the status bar and the navigation bar. Keep Myla's
  // content clear of them (and above the keyboard), on the app's own dark background.
  private void keepClearOfSystemBars() {
    getWindow().getDecorView().setBackgroundColor(Color.parseColor("#070B14"));
    WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView()).setAppearanceLightStatusBars(false);
    WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView()).setAppearanceLightNavigationBars(false);
    final View content = findViewById(android.R.id.content);
    ViewCompat.setOnApplyWindowInsetsListener(
      content,
      (view, insets) -> {
        Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
        Insets keyboard = insets.getInsets(WindowInsetsCompat.Type.ime());
        view.setPadding(bars.left, bars.top, bars.right, Math.max(bars.bottom, keyboard.bottom));
        return WindowInsetsCompat.CONSUMED;
      }
    );
    ViewCompat.requestApplyInsets(content);
  }

  @Override
  protected void onNewIntent(Intent intent) {
    super.onNewIntent(intent);
    setIntent(intent);
    handleVoiceIntent(intent);
  }

  // Opens the voice screen. The page may still be loading after a cold start, so the
  // request is sent a few times; the page ignores it if voice is already open.
  private void handleVoiceIntent(Intent intent) {
    if (intent == null || !VOICE_ACTION.equals(intent.getAction())) return;
    Handler handler = new Handler(Looper.getMainLooper());
    int[] delays = {600, 1800, 3500};
    for (int delay : delays) {
      handler.postDelayed(
        new Runnable() {
          @Override
          public void run() {
            if (getBridge() != null) getBridge().triggerWindowJSEvent("myla:voice-open");
          }
        },
        delay
      );
    }
  }
}
