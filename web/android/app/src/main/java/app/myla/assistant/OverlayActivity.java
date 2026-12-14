package app.myla.assistant;

import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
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
