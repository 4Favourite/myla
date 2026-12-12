package app.myla.assistant;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.os.Build;
import android.view.accessibility.AccessibilityEvent;

// Used for one thing only: asking Android to take a screenshot when the user has asked
// Myla to. Android itself takes and saves the screenshot (in the gallery). This service is
// declared without the ability to read what is on the screen (see
// res/xml/accessibility_service.xml) and ignores every event.
public class MylaAccessibilityService extends AccessibilityService {

  static volatile MylaAccessibilityService instance;

  @Override
  protected void onServiceConnected() {
    super.onServiceConnected();
    instance = this;
  }

  @Override
  public void onAccessibilityEvent(AccessibilityEvent event) {}

  @Override
  public void onInterrupt() {}

  @Override
  public boolean onUnbind(Intent intent) {
    instance = null;
    return super.onUnbind(intent);
  }

  @Override
  public void onDestroy() {
    instance = null;
    super.onDestroy();
  }

  // True if Android accepted the request. It does not prove the picture was saved.
  boolean screenshot() {
    return Build.VERSION.SDK_INT >= 28 && performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT);
  }
}
