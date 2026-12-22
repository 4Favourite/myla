package app.myla.assistant;

import android.app.Notification;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Parcelable;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

// Lets Myla see message notifications (WhatsApp, SMS, Telegram and similar) once the user has
// allowed notification access. The notifications are kept only in memory, never written to disk
// and never uploaded. Banking, payment and other financial apps are ignored, and so is anything
// that looks like a one-time code. Myla reads them out on the phone itself when asked.
public class MylaNotificationListener extends NotificationListenerService {

  static class Item {
    String app = "";
    String title = "";
    String text = "";
    int count = 1;
    long when = 0;
  }

  private static final int MAX_ITEMS = 60;
  private static final Pattern CODE_WORDS = Pattern.compile("(?i)(otp|one[- ]time|verification|security code|passcode|\\bpin\\b|\\bcode\\b)");
  private static final Pattern DIGITS = Pattern.compile("\\d{4,8}");
  private static final String[] MESSAGING = {
    "com.whatsapp",
    "com.whatsapp.w4b",
    "org.telegram.messenger",
    "com.facebook.orca",
    "com.instagram.android",
    "com.google.android.apps.messaging",
    "com.samsung.android.messaging",
    "com.android.mms",
    "org.thoughtcrime.securesms",
    "com.discord"
  };

  static final Map<String, Item> items = new LinkedHashMap<>();
  static volatile boolean connected = false;

  @Override
  public void onListenerConnected() {
    connected = true;
    try {
      StatusBarNotification[] active = getActiveNotifications();
      if (active != null) for (StatusBarNotification sbn : active) store(sbn);
    } catch (Exception ignored) {
      // nothing to read yet
    }
  }

  @Override
  public void onListenerDisconnected() {
    connected = false;
    synchronized (items) {
      items.clear();
    }
  }

  @Override
  public void onNotificationPosted(StatusBarNotification sbn) {
    store(sbn);
  }

  @Override
  public void onNotificationRemoved(StatusBarNotification sbn) {
    synchronized (items) {
      items.remove(sbn.getKey());
    }
  }

  private static boolean isMessagingApp(String pkg) {
    for (String known : MESSAGING) if (known.equals(pkg)) return true;
    return false;
  }

  private static String str(CharSequence value) {
    return value == null ? "" : value.toString().trim();
  }

  private static boolean looksLikeCode(String text) {
    return DIGITS.matcher(text).find() && CODE_WORDS.matcher(text).find();
  }

  private void store(StatusBarNotification sbn) {
    try {
      Notification notification = sbn.getNotification();
      if (notification == null || sbn.isOngoing()) return;
      if ((notification.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;
      String pkg = sbn.getPackageName();
      if (pkg == null || pkg.equals(getPackageName()) || MylaDevicePlugin.looksFinancial(pkg)) return;
      boolean message = Notification.CATEGORY_MESSAGE.equals(notification.category) || isMessagingApp(pkg);
      if (!message) return;
      Bundle extras = notification.extras;
      String title = str(extras.getCharSequence(Notification.EXTRA_TITLE));
      String text = str(extras.getCharSequence(Notification.EXTRA_TEXT));
      int count = 1;
      Parcelable[] messages = extras.getParcelableArray(Notification.EXTRA_MESSAGES);
      if (messages != null && messages.length > 0) {
        count = messages.length;
        Object last = messages[messages.length - 1];
        if (last instanceof Bundle) {
          CharSequence latest = ((Bundle) last).getCharSequence("text");
          if (latest != null && latest.length() > 0) text = latest.toString().trim();
        }
      }
      if (title.isEmpty() && text.isEmpty()) return;
      String label = appLabel(pkg);
      if (MylaDevicePlugin.looksFinancial(label) || MylaDevicePlugin.looksFinancial(title) || looksLikeCode(text)) return;
      Item item = new Item();
      item.app = label;
      item.title = title;
      item.text = text;
      item.count = count;
      item.when = sbn.getPostTime();
      synchronized (items) {
        items.remove(sbn.getKey());
        items.put(sbn.getKey(), item);
        Iterator<String> oldest = items.keySet().iterator();
        while (items.size() > MAX_ITEMS && oldest.hasNext()) {
          oldest.next();
          oldest.remove();
        }
      }
    } catch (Exception ignored) {
      // one odd notification must never stop the listener
    }
  }

  private String appLabel(String pkg) {
    try {
      PackageManager pm = getPackageManager();
      return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
    } catch (Exception e) {
      return pkg.toLowerCase(Locale.ROOT);
    }
  }
}
