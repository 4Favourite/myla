package app.myla.assistant;

import android.app.assist.AssistStructure;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.text.InputType;
import android.view.View;

// The text on the screen when the user called Myla with the power button. Android hands it to
// the default assistant only if the user turned on "Use text from screen" for Myla. It is kept
// in memory only, for a few minutes, never from banking or financial apps, and never from
// password fields. It is used only when the user asks Myla about their screen.
final class ScreenContext {

  private static final int LIMIT = 6000;

  static volatile String text = "";
  static volatile String packageName = "";
  static volatile long at = 0;

  private ScreenContext() {}

  static void clear() {
    text = "";
    packageName = "";
    at = 0;
  }

  static void update(AssistStructure structure) {
    clear();
    if (structure == null) return;
    String pkg = "";
    ComponentName component = structure.getActivityComponent();
    if (component != null) pkg = component.getPackageName();
    if (MylaDevicePlugin.looksFinancial(pkg)) return;
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < structure.getWindowNodeCount() && out.length() < LIMIT; i++) {
      collect(structure.getWindowNodeAt(i).getRootViewNode(), out, 0);
    }
    String result = out.toString().trim();
    if (MylaDevicePlugin.looksFinancial(result.length() > 400 ? result.substring(0, 400) : result)) return;
    text = result;
    packageName = pkg;
    at = System.currentTimeMillis();
  }

  private static void collect(AssistStructure.ViewNode node, StringBuilder out, int depth) {
    if (node == null || out.length() >= LIMIT || depth > 40) return;
    if (node.getVisibility() != View.VISIBLE) return;
    int variation = node.getInputType() & InputType.TYPE_MASK_VARIATION;
    boolean password =
      variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
      variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
      variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
      variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD;
    if (!password) {
      CharSequence t = node.getText();
      if (t != null && t.length() > 0) {
        out.append(t).append('\n');
      } else {
        CharSequence d = node.getContentDescription();
        if (d != null && d.length() > 0) out.append(d).append('\n');
      }
    }
    for (int i = 0; i < node.getChildCount(); i++) collect(node.getChildAt(i), out, depth + 1);
  }

  static String appLabel(Context context) {
    if (packageName.isEmpty()) return "";
    try {
      PackageManager pm = context.getPackageManager();
      return pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString();
    } catch (Exception e) {
      return packageName;
    }
  }
}
