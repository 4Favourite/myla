package app.myla.assistant;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.os.Build;
import android.view.accessibility.AccessibilityEvent;

// Used for one thing only: asking Android to take a screenshot when the user has asked
// Myla to. Android itself takes and saves the screenshot (in the gallery). This service is
// declared without the ability to read what is on the screen (see
// res/xml/accessibility_service.xml). The only thing it keeps is the name of the app that
// is in front, so Myla can tell whether the app it opened really came to the front before
// it takes a screenshot (and not capture the wrong screen).
public class MylaAccessibilityService extends AccessibilityService {

  static volatile MylaAccessibilityService instance;
  static volatile String frontApp = "";

  @Override
  protected void onServiceConnected() {
    super.onServiceConnected();
    instance = this;
  }

  @Override
  public void onAccessibilityEvent(AccessibilityEvent event) {
    try {
      if (event != null && event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && event.getPackageName() != null) {
        frontApp = event.getPackageName().toString();
      }
    } catch (Exception ignored) {
      // an event must never be able to stop this service
    }
  }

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
