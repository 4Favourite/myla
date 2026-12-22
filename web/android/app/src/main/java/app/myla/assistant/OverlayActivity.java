package app.myla.assistant;

import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.WindowManager;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import com.getcapacitor.BridgeActivity;

// What the power-button gesture opens: Myla as a see-through panel over whatever app you are
// in, instead of switching to the full Myla app. It runs the same web app in a transparent
// window; the page notices it is in the overlay and shows only the voice panel.
public class OverlayActivity extends BridgeActivity {

  private boolean visible = false;

  // Capacitor switches every screen to its own opaque theme once the window is open, which
  // is what hid the app behind the bar. Keep Myla's see-through theme instead.
  @Override
  public void setTheme(int resid) {
    int capacitorTheme = getResources().getIdentifier("AppTheme_NoActionBar", "style", getPackageName());
    if (resid == capacitorTheme) return;
    super.setTheme(resid);
  }

  @Override
  protected void onStart() {
    super.onStart();
    visible = true;
  }

  // If you leave the bar (for example Myla opened another app) close it after a while, so an
  // old bar is never left behind. The delay lets Myla finish what she is saying.
  @Override
  protected void onStop() {
    super.onStop();
    visible = false;
    new Handler(Looper.getMainLooper()).postDelayed(
      new Runnable() {
        @Override
        public void run() {
          if (!visible && !isFinishing()) finish();
        }
      },
      20000
    );
  }

  @Override
  public void onCreate(Bundle savedInstanceState) {
    registerPlugin(MylaDevicePlugin.class);
    super.onCreate(savedInstanceState);
    if (getBridge() != null && getBridge().getWebView() != null) {
      getBridge().getWebView().setBackgroundColor(Color.TRANSPARENT);
    }
    // The app's own theme is applied after this window opens, so make everything see-through again.
    getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
    getWindow().getDecorView().setBackgroundColor(Color.TRANSPARENT);
    getWindow().clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
    final View content = findViewById(android.R.id.content);
    content.setBackgroundColor(Color.TRANSPARENT);
    ViewCompat.setOnApplyWindowInsetsListener(
      content,
      (view, insets) -> {
        Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
        Insets keyboard = insets.getInsets(WindowInsetsCompat.Type.ime());
        view.setPadding(0, 0, 0, Math.max(bars.bottom, keyboard.bottom));
        return WindowInsetsCompat.CONSUMED;
      }
    );
    ViewCompat.requestApplyInsets(content);
  }
}
