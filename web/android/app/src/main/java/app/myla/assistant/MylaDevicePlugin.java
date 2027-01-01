package app.myla.assistant;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.SearchManager;
import android.app.admin.DevicePolicyManager;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.RingtoneManager;
import android.media.projection.MediaProjectionManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.PowerManager;
import android.os.Looper;
import android.provider.AlarmClock;
import android.provider.ContactsContract;
import android.provider.MediaStore;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.provider.Settings;
import android.telecom.PhoneAccountHandle;
import android.telecom.TelecomManager;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.widget.Toast;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PermissionState;
import com.getcapacitor.PluginMethod;
import androidx.activity.result.ActivityResult;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import com.getcapacitor.annotation.ActivityCallback;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

// Myla's phone actions: open an app, ask a music app to play something, lock the screen.
// Every method answers honestly with what really happened.
// Banking, payment and other financial apps are never opened (see BLOCKED_* below).
@CapacitorPlugin(
  name = "MylaDevice",
  permissions = {
    @Permission(alias = "calls", strings = { Manifest.permission.CALL_PHONE }),
    @Permission(alias = "contacts", strings = { Manifest.permission.READ_CONTACTS }),
    @Permission(alias = "phoneState", strings = { Manifest.permission.READ_PHONE_STATE })
  }
)
public class MylaDevicePlugin extends Plugin {

  // Apps whose name or package contains any of these are never opened.
  private static final String[] BLOCKED_WORDS = {
    "bank", "banking", "wallet", "finance", "financial", "fintech", "money", "loan", "credit",
    "invest", "trading", "crypto", "forex", "paypal", "paystack", "flutterwave", "opay",
    "palmpay", "kuda", "moniepoint", "piggyvest", "cowrywise", "chipper", "venmo", "revolut",
    "binance", "coinbase", "mpesa", "m-pesa", "gtbank", "gtco", "zenith", "stanbic", "ecobank",
    "fcmb", "wema", "sterling", "fidelity", "polaris", "keystone", "paytm", "phonepe",
    "googlepay", "gpay", "cashapp", "spay", "samsungpay"
  };

  // Short words that only count when they are a whole word in the app's name.
  private static final String[] BLOCKED_WHOLE_WORDS = { "pay", "cash", "uba", "gtb", "wise" };

  // Music apps tried, in order, when the user has not chosen one.
  private static final String[] MUSIC_PACKAGES = {
    "com.spotify.music",
    "com.google.android.apps.youtube.music",
    "com.afmobi.boomplayer",
    "com.audiomack",
    "com.apple.android.music",
    "deezer.android.app",
    "com.amazon.mp3",
    "com.soundcloud.android"
  };

  private static class AppEntry {
    final String label;
    final String packageName;

    AppEntry(String label, String packageName) {
      this.label = label;
      this.packageName = packageName;
    }
  }

  private List<String> readList(PluginCall call, String key) {
    List<String> out = new ArrayList<>();
    JSArray array = call.getArray(key);
    if (array != null) {
      for (int i = 0; i < array.length(); i++) {
        String value = array.optString(i, "").trim().toLowerCase(Locale.ROOT);
        if (value.length() >= 2) out.add(value);
      }
    }
    return out;
  }

  static boolean looksFinancial(String text) {
    String t = text.toLowerCase(Locale.ROOT);
    for (String word : BLOCKED_WORDS) if (t.contains(word)) return true;
    String[] parts = t.split("[^a-z0-9]+");
    for (String part : parts) {
      for (String whole : BLOCKED_WHOLE_WORDS) if (part.equals(whole)) return true;
    }
    return false;
  }

  private boolean textIsBlocked(String text, List<String> extra) {
    if (looksFinancial(text)) return true;
    String t = text.toLowerCase(Locale.ROOT);
    for (String word : extra) if (t.contains(word)) return true;
    return false;
  }

  private boolean appIsBlocked(AppEntry app, List<String> extra) {
    return textIsBlocked(app.label, extra) || textIsBlocked(app.packageName, extra);
  }

  private List<AppEntry> launchableApps() {
    PackageManager pm = getContext().getPackageManager();
    Intent main = new Intent(Intent.ACTION_MAIN, null);
    main.addCategory(Intent.CATEGORY_LAUNCHER);
    List<ResolveInfo> infos = pm.queryIntentActivities(main, 0);
    List<AppEntry> apps = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    for (ResolveInfo info : infos) {
      String pkg = info.activityInfo.packageName;
      if (!seen.add(pkg)) continue;
      CharSequence label = info.loadLabel(pm);
      apps.add(new AppEntry(label == null ? pkg : label.toString(), pkg));
    }
    Collections.sort(apps, new Comparator<AppEntry>() {
      @Override
      public int compare(AppEntry a, AppEntry b) {
        return a.label.toLowerCase(Locale.ROOT).compareTo(b.label.toLowerCase(Locale.ROOT));
      }
    });
    return apps;
  }

  private AppEntry findApp(String query) {
    String q = query.trim().toLowerCase(Locale.ROOT);
    if (q.isEmpty()) return null;
    List<AppEntry> apps = launchableApps();
    for (AppEntry a : apps) if (a.label.toLowerCase(Locale.ROOT).equals(q)) return a;
    for (AppEntry a : apps) if (a.label.toLowerCase(Locale.ROOT).startsWith(q)) return a;
    for (AppEntry a : apps) if (a.label.toLowerCase(Locale.ROOT).contains(q)) return a;
    for (AppEntry a : apps) {
      String label = a.label.toLowerCase(Locale.ROOT);
      if (label.length() > 2 && q.contains(label)) return a;
    }
    String squashed = q.replace(" ", "");
    for (AppEntry a : apps) if (a.packageName.toLowerCase(Locale.ROOT).contains(squashed)) return a;
    return null;
  }

  private String detectMusicPackage() {
    PackageManager pm = getContext().getPackageManager();
    for (String pkg : MUSIC_PACKAGES) {
      if (pm.getLaunchIntentForPackage(pkg) != null) return pkg;
    }
    return "";
  }

  @PluginMethod
  public void listApps(PluginCall call) {
    List<String> extra = readList(call, "blocked");
    JSArray list = new JSArray();
    for (AppEntry app : launchableApps()) {
      if (appIsBlocked(app, extra)) continue; // blocked apps are not even offered
      JSObject entry = new JSObject();
      entry.put("name", app.label);
      entry.put("packageName", app.packageName);
      list.put(entry);
    }
    JSObject result = new JSObject();
    result.put("apps", list);
    call.resolve(result);
  }

  @PluginMethod
  public void openApp(PluginCall call) {
    String name = call.getString("name", "");
    List<String> extra = readList(call, "blocked");
    JSObject result = new JSObject();
    if (textIsBlocked(name, extra)) {
      result.put("opened", false);
      result.put("blocked", true);
      result.put("reason", "I don't open banking or financial apps.");
      call.resolve(result);
      return;
    }
    AppEntry app = findApp(name);
    if (app == null) {
      result.put("opened", false);
      result.put("reason", "No app named \"" + name + "\" was found on this phone.");
      call.resolve(result);
      return;
    }
    if (appIsBlocked(app, extra)) {
      result.put("opened", false);
      result.put("blocked", true);
      result.put("reason", "I don't open banking or financial apps.");
      call.resolve(result);
      return;
    }
    Intent intent = getContext().getPackageManager().getLaunchIntentForPackage(app.packageName);
    if (intent == null) {
      result.put("opened", false);
      result.put("reason", app.label + " has no screen that can be opened.");
      call.resolve(result);
      return;
    }
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    try {
      getContext().startActivity(intent);
      result.put("opened", true);
      result.put("label", app.label);
      result.put("packageName", app.packageName);
    } catch (Exception e) {
      result.put("opened", false);
      result.put("reason", "Android would not open " + app.label + ": " + e.getMessage());
    }
    call.resolve(result);
  }

  // Links that open a search in the music app and run it (typing the words into the search box is not enough).
  private Uri searchLink(String pkg, String query) {
    String q = Uri.encode(query);
    switch (pkg) {
      case "com.spotify.music":
        return Uri.parse("spotify:search:" + q);
      case "com.google.android.apps.youtube.music":
        return Uri.parse("https://music.youtube.com/search?q=" + q);
      case "com.audiomack":
        return Uri.parse("https://audiomack.com/search?q=" + q);
      case "com.apple.android.music":
        return Uri.parse("https://music.apple.com/search?term=" + q);
      case "deezer.android.app":
        return Uri.parse("deezer://www.deezer.com/search/" + q);
      case "com.soundcloud.android":
        return Uri.parse("https://soundcloud.com/search?q=" + q);
      case "com.afmobi.boomplayer":
        return Uri.parse("https://www.boomplay.com/search/default/" + q);
      default:
        return null;
    }
  }

  @PluginMethod
  public void playMusic(PluginCall call) {
    String query = call.getString("query", "");
    String pkg = call.getString("packageName", "");
    String appName = call.getString("appName", "");
    String mode = call.getString("mode", "play");
    List<String> extra = readList(call, "blocked");
    JSObject result = new JSObject();
    if (query.trim().isEmpty()) {
      result.put("started", false);
      result.put("reason", "There was nothing to play.");
      call.resolve(result);
      return;
    }
    String label = "";
    if (!appName.trim().isEmpty()) {
      AppEntry named = findApp(appName);
      if (named != null) {
        if (appIsBlocked(named, extra)) {
          result.put("started", false);
          result.put("reason", "I don't open banking or financial apps.");
          call.resolve(result);
          return;
        }
        pkg = named.packageName;
        label = named.label;
      }
    }
    if (pkg.isEmpty()) pkg = detectMusicPackage();
    if (!pkg.isEmpty() && label.isEmpty()) {
      AppEntry chosen = findApp(pkg);
      if (chosen != null) label = chosen.label;
    }
    // Spotify and YouTube Music start playing from a spoken request. Every other app gets a
    // search that really runs, so the results are on screen.
    boolean playsFromRequest = pkg.equals("com.spotify.music") || pkg.equals("com.google.android.apps.youtube.music");
    Uri link = pkg.isEmpty() ? null : searchLink(pkg, query);
    if (link != null && (mode.equals("search") || !playsFromRequest)) {
      try {
        Intent view = new Intent(Intent.ACTION_VIEW, link);
        view.setPackage(pkg);
        view.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        getContext().startActivity(view);
        result.put("started", true);
        result.put("searched", true);
        if (!label.isEmpty()) result.put("label", label);
        call.resolve(result);
        return;
      } catch (Exception ignored) {
        // fall through to the play request
      }
    }
    Intent intent = new Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH);
    intent.putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*");
    intent.putExtra(SearchManager.QUERY, query);
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    if (!pkg.isEmpty()) intent.setPackage(pkg);
    try {
      getContext().startActivity(intent);
      result.put("started", true);
      if (!label.isEmpty()) result.put("label", label);
    } catch (ActivityNotFoundException e) {
      Intent launch = pkg.isEmpty() ? null : getContext().getPackageManager().getLaunchIntentForPackage(pkg);
      if (launch != null) {
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
          getContext().startActivity(launch);
          result.put("started", false);
          result.put("opened_app_only", true);
          if (!label.isEmpty()) result.put("label", label);
        } catch (Exception inner) {
          result.put("started", false);
          result.put("reason", "The music app would not open: " + inner.getMessage());
        }
      } else {
        result.put("started", false);
        result.put("reason", "I could not find a music app that accepts play requests on this phone.");
      }
    } catch (Exception e) {
      result.put("started", false);
      result.put("reason", "Android would not start the music: " + e.getMessage());
    }
    call.resolve(result);
  }

  private ComponentName adminComponent() {
    return new ComponentName(getContext(), MylaAdminReceiver.class);
  }

  @PluginMethod
  public void adminStatus(PluginCall call) {
    DevicePolicyManager dpm = (DevicePolicyManager) getContext().getSystemService(Context.DEVICE_POLICY_SERVICE);
    JSObject result = new JSObject();
    result.put("active", dpm != null && dpm.isAdminActive(adminComponent()));
    call.resolve(result);
  }

  // Opens Android's own screen where the user allows Myla to lock the screen.
  @PluginMethod
  public void requestAdmin(PluginCall call) {
    Intent intent = new Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN);
    intent.putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, adminComponent());
    intent.putExtra(
      DevicePolicyManager.EXTRA_ADD_EXPLANATION,
      "This lets Myla lock your screen when you ask. It cannot do anything else."
    );
    JSObject result = new JSObject();
    try {
      if (getActivity() != null) {
        getActivity().startActivity(intent);
      } else {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        getContext().startActivity(intent);
      }
      result.put("requested", true);
    } catch (Exception e) {
      result.put("requested", false);
      result.put("reason", "Android would not open the screen: " + e.getMessage());
    }
    call.resolve(result);
  }

  // Fallback: open the phone's own list of device administrator apps (or security settings).
  @PluginMethod
  public void openAdminSettings(PluginCall call) {
    JSObject result = new JSObject();
    Intent list = new Intent();
    list.setComponent(new ComponentName("com.android.settings", "com.android.settings.DeviceAdminSettings"));
    list.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    try {
      getContext().startActivity(list);
      result.put("opened", true);
      call.resolve(result);
      return;
    } catch (Exception ignored) {
      // fall through to the general security settings
    }
    try {
      Intent security = new Intent(Settings.ACTION_SECURITY_SETTINGS);
      security.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
      getContext().startActivity(security);
      result.put("opened", true);
    } catch (Exception e) {
      result.put("opened", false);
    }
    call.resolve(result);
  }

  @PluginMethod
  public void lockScreen(PluginCall call) {
    DevicePolicyManager dpm = (DevicePolicyManager) getContext().getSystemService(Context.DEVICE_POLICY_SERVICE);
    JSObject result = new JSObject();
    if (dpm == null || !dpm.isAdminActive(adminComponent())) {
      result.put("locked", false);
      result.put("reason", "Myla is not allowed to lock the screen yet.");
      result.put("needs", "admin");
      call.resolve(result);
      return;
    }
    try {
      dpm.lockNow();
      result.put("locked", true);
    } catch (Exception e) {
      result.put("locked", false);
      result.put("reason", "Android would not lock the screen: " + e.getMessage());
    }
    call.resolve(result);
  }

  // ---- The see-through panel (power-button gesture) ----

  @PluginMethod
  public void isOverlay(PluginCall call) {
    JSObject result = new JSObject();
    result.put("overlay", getActivity() instanceof OverlayActivity);
    call.resolve(result);
  }

  @PluginMethod
  public void finishOverlay(PluginCall call) {
    Activity activity = getActivity();
    if (activity instanceof OverlayActivity) activity.finish();
    call.resolve();
  }

  // ---- Opening apps while Myla is in the background (needed for several screenshots in a row) ----

  @PluginMethod
  public void backgroundStatus(PluginCall call) {
    JSObject result = new JSObject();
    result.put("overlay", Settings.canDrawOverlays(getContext()));
    call.resolve(result);
  }

  @PluginMethod
  public void openOverlaySettings(PluginCall call) {
    JSObject result = new JSObject();
    try {
      Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getContext().getPackageName()));
      intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
      getContext().startActivity(intent);
      result.put("opened", true);
    } catch (Exception e) {
      result.put("opened", false);
    }
    call.resolve(result);
  }

  // Xiaomi keeps one more switch ("Display pop-up windows while running in the background").
  @PluginMethod
  public void openAppPermissions(PluginCall call) {
    JSObject result = new JSObject();
    try {
      Intent xiaomi = new Intent("miui.intent.action.APP_PERM_EDITOR");
      xiaomi.setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity");
      xiaomi.putExtra("extra_pkgname", getContext().getPackageName());
      xiaomi.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
      getContext().startActivity(xiaomi);
      result.put("opened", true);
      call.resolve(result);
      return;
    } catch (Exception ignored) {
      // not a Xiaomi phone, or the screen moved: use the normal app info screen
    }
    try {
      Intent details = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getContext().getPackageName()));
      details.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
      getContext().startActivity(details);
      result.put("opened", true);
    } catch (Exception e) {
      result.put("opened", false);
    }
    call.resolve(result);
  }

  // Android's settings for the digital assistant (where "Use text from screen" is switched on).
  @PluginMethod
  public void openAssistantSettings(PluginCall call) {
    JSObject result = new JSObject();
    String[] actions = { Settings.ACTION_VOICE_INPUT_SETTINGS, Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS };
    for (String action : actions) {
      try {
        Intent intent = new Intent(action);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        getContext().startActivity(intent);
        result.put("opened", true);
        call.resolve(result);
        return;
      } catch (Exception ignored) {
        // try the next screen
      }
    }
    result.put("opened", false);
    call.resolve(result);
  }

  // ---- What is on the screen (only if "Use text from screen" is on for Myla) ----

  @PluginMethod
  public void screenContext(PluginCall call) {
    JSObject result = new JSObject();
    boolean fresh = ScreenContext.at > 0 && System.currentTimeMillis() - ScreenContext.at < 3 * 60 * 1000;
    boolean has = fresh && ScreenContext.text != null && !ScreenContext.text.isEmpty();
    result.put("available", has);
    result.put("app", has ? ScreenContext.appLabel(getContext()) : "");
    result.put("text", has ? ScreenContext.text : "");
    call.resolve(result);
  }

  // ---- Calls and WhatsApp drafts ----

  @PluginMethod
  public void callStatus(PluginCall call) {
    JSObject result = new JSObject();
    result.put("calls", getPermissionState("calls") == PermissionState.GRANTED);
    result.put("contacts", getPermissionState("contacts") == PermissionState.GRANTED);
    result.put("sim", getPermissionState("phoneState") == PermissionState.GRANTED);
    call.resolve(result);
  }

  // Asks only for what is missing (the SIM permission only when a SIM was named).
  @PluginMethod
  public void requestCallPermissions(PluginCall call) {
    boolean wantSim = call.getBoolean("sim", false);
    List<String> missing = new ArrayList<>();
    if (getPermissionState("calls") != PermissionState.GRANTED) missing.add("calls");
    if (getPermissionState("contacts") != PermissionState.GRANTED) missing.add("contacts");
    if (wantSim && getPermissionState("phoneState") != PermissionState.GRANTED) missing.add("phoneState");
    if (missing.isEmpty()) {
      callStatus(call);
      return;
    }
    requestPermissionForAliases(missing.toArray(new String[0]), call, "callPermissionsDone");
  }

  @PermissionCallback
  private void callPermissionsDone(PluginCall call) {
    callStatus(call);
  }

  private static String digitsOnly(String text) {
    return text == null ? "" : text.replaceAll("[^0-9]", "");
  }

  @PluginMethod
  public void findContacts(PluginCall call) {
    JSObject result = new JSObject();
    JSArray matches = new JSArray();
    if (getPermissionState("contacts") != PermissionState.GRANTED) {
      result.put("denied", true);
      result.put("matches", matches);
      call.resolve(result);
      return;
    }
    String name = call.getString("name", "").trim();
    if (!name.isEmpty()) {
      Cursor cursor = null;
      try {
        cursor = getContext().getContentResolver().query(
          ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
          new String[] { ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER },
          ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " LIKE ?",
          new String[] { "%" + name + "%" },
          null
        );
        Set<String> seen = new HashSet<>();
        while (cursor != null && cursor.moveToNext() && matches.length() < 6) {
          String display = cursor.getString(0);
          String number = cursor.getString(1);
          if (number == null || !seen.add(digitsOnly(number))) continue;
          JSObject match = new JSObject();
          match.put("name", display);
          match.put("number", number);
          matches.put(match);
        }
      } catch (Exception ignored) {
        // return what was found
      } finally {
        if (cursor != null) cursor.close();
      }
    }
    result.put("matches", matches);
    call.resolve(result);
  }

  // Finds the phone account of SIM 1 or SIM 2 (needs the phone-state permission).
  @SuppressLint("MissingPermission")
  private PhoneAccountHandle findSimAccount(int simNumber) {
    if (getPermissionState("phoneState") != PermissionState.GRANTED) return null;
    try {
      TelecomManager telecom = (TelecomManager) getContext().getSystemService(Context.TELECOM_SERVICE);
      List<PhoneAccountHandle> accounts = telecom.getCallCapablePhoneAccounts();
      SubscriptionManager subs = (SubscriptionManager) getContext().getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE);
      SubscriptionInfo info = subs.getActiveSubscriptionInfoForSimSlotIndex(simNumber - 1);
      if (info != null) {
        for (PhoneAccountHandle handle : accounts) {
          String id = handle.getId();
          if (id == null) continue;
          if (id.equals(String.valueOf(info.getSubscriptionId())) || (info.getIccId() != null && id.contains(info.getIccId()))) {
            return handle;
          }
        }
      }
      // the order of the phone's accounts usually follows its SIM slots
      if (accounts.size() >= simNumber) return accounts.get(simNumber - 1);
    } catch (Exception ignored) {
      // fall back to the phone's usual SIM
    }
    return null;
  }

  // A WhatsApp voice or video call to a saved contact (WhatsApp adds a call entry to the contact).
  @PluginMethod
  public void whatsappCall(PluginCall call) {
    String name = call.getString("name", "").trim();
    boolean video = call.getBoolean("video", false);
    JSObject result = new JSObject();
    if (getPermissionState("contacts") != PermissionState.GRANTED) {
      result.put("opened", false);
      result.put("reason", "Myla is not allowed to read your contacts yet.");
      call.resolve(result);
      return;
    }
    String mime = video ? "vnd.android.cursor.item/vnd.com.whatsapp.video.call" : "vnd.android.cursor.item/vnd.com.whatsapp.voip.call";
    long dataId = -1;
    Cursor cursor = null;
    try {
      cursor = getContext().getContentResolver().query(
        ContactsContract.Data.CONTENT_URI,
        new String[] { ContactsContract.Data._ID },
        ContactsContract.Data.MIMETYPE + "=? AND " + ContactsContract.Data.DISPLAY_NAME + " LIKE ?",
        new String[] { mime, "%" + name + "%" },
        null
      );
      if (cursor != null && cursor.moveToFirst()) dataId = cursor.getLong(0);
    } catch (Exception ignored) {
      // handled below
    } finally {
      if (cursor != null) cursor.close();
    }
    if (dataId < 0) {
      result.put("opened", false);
      result.put("reason", "I could not find " + name + " on WhatsApp calls. They need to be a saved contact who uses WhatsApp.");
      call.resolve(result);
      return;
    }
    try {
      Intent intent = new Intent(Intent.ACTION_VIEW);
      intent.setDataAndType(Uri.parse("content://com.android.contacts/data/" + dataId), mime);
      intent.setPackage("com.whatsapp");
      intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
      getContext().startActivity(intent);
      result.put("opened", true);
    } catch (Exception e) {
      result.put("opened", false);
      result.put("reason", "WhatsApp would not start the call: " + e.getMessage());
    }
    call.resolve(result);
  }

  // ---- Alarms, timers, volume, flashlight, airplane settings ----

  @PluginMethod
  public void setAlarm(PluginCall call) {
    int hour = call.getInt("hour", 0);
    int minute = call.getInt("minute", 0);
    String label = call.getString("label", "");
    JSArray days = call.getArray("days");
    JSObject result = new JSObject();
    try {
      Intent intent = new Intent(AlarmClock.ACTION_SET_ALARM);
      intent.putExtra(AlarmClock.EXTRA_HOUR, hour);
      intent.putExtra(AlarmClock.EXTRA_MINUTES, minute);
      intent.putExtra(AlarmClock.EXTRA_SKIP_UI, true);
      if (!label.isEmpty()) intent.putExtra(AlarmClock.EXTRA_MESSAGE, label);
      ArrayList<Integer> repeat = new ArrayList<>();
      if (days != null) {
        for (int i = 0; i < days.length(); i++) {
          String day = days.optString(i, "");
          if (day.equals("mon")) repeat.add(Calendar.MONDAY);
          else if (day.equals("tue")) repeat.add(Calendar.TUESDAY);
          else if (day.equals("wed")) repeat.add(Calendar.WEDNESDAY);
          else if (day.equals("thu")) repeat.add(Calendar.THURSDAY);
          else if (day.equals("fri")) repeat.add(Calendar.FRIDAY);
          else if (day.equals("sat")) repeat.add(Calendar.SATURDAY);
          else if (day.equals("sun")) repeat.add(Calendar.SUNDAY);
        }
      }
      if (!repeat.isEmpty()) intent.putIntegerArrayListExtra(AlarmClock.EXTRA_DAYS, repeat);
      intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
      getContext().startActivity(intent);
      result.put("started", true);
    } catch (Exception e) {
      result.put("started", false);
      result.put("reason", "The Clock app would not set the alarm: " + e.getMessage());
    }
    call.resolve(result);
  }

  @PluginMethod
  public void setTimer(PluginCall call) {
    int seconds = call.getInt("seconds", 60);
    String label = call.getString("label", "");
    JSObject result = new JSObject();
    try {
      Intent intent = new Intent(AlarmClock.ACTION_SET_TIMER);
      intent.putExtra(AlarmClock.EXTRA_LENGTH, seconds);
      intent.putExtra(AlarmClock.EXTRA_SKIP_UI, true);
      if (!label.isEmpty()) intent.putExtra(AlarmClock.EXTRA_MESSAGE, label);
      intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
      getContext().startActivity(intent);
      result.put("started", true);
    } catch (Exception e) {
      result.put("started", false);
      result.put("reason", "The Clock app would not start the timer: " + e.getMessage());
    }
    call.resolve(result);
  }

  @PluginMethod
  public void setVolume(PluginCall call) {
    String name = call.getString("stream", "media");
    int level = call.getInt("level", -1);
    String change = call.getString("change", "");
    JSObject result = new JSObject();
    AudioManager audio = (AudioManager) getContext().getSystemService(Context.AUDIO_SERVICE);
    if (audio == null) {
      result.put("done", false);
      result.put("reason", "Android would not give access to the volume.");
      call.resolve(result);
      return;
    }
    int stream = AudioManager.STREAM_MUSIC;
    if (name.equals("ring")) stream = AudioManager.STREAM_RING;
    else if (name.equals("alarm")) stream = AudioManager.STREAM_ALARM;
    else if (name.equals("notification")) stream = AudioManager.STREAM_NOTIFICATION;
    int max = audio.getStreamMaxVolume(stream);
    int current = audio.getStreamVolume(stream);
    int step = Math.max(1, Math.round(max * 0.15f));
    int target = current;
    if (level >= 0) target = Math.round(max * level / 100f);
    else if (change.equals("up")) target = Math.min(max, current + step);
    else if (change.equals("down")) target = Math.max(0, current - step);
    else if (change.equals("mute")) target = 0;
    else if (change.equals("max")) target = max;
    try {
      audio.setStreamVolume(stream, target, AudioManager.FLAG_SHOW_UI);
      result.put("done", true);
      result.put("percent", max == 0 ? 0 : Math.round(100f * target / max));
    } catch (SecurityException e) {
      result.put("done", false);
      result.put("reason", "Android needs Do Not Disturb access before an app can change that volume.");
    } catch (Exception e) {
      result.put("done", false);
      result.put("reason", "Android would not change the volume: " + e.getMessage());
    }
    call.resolve(result);
  }

  @PluginMethod
  public void flashlight(PluginCall call) {
    boolean on = call.getBoolean("on", true);
    JSObject result = new JSObject();
    try {
      CameraManager manager = (CameraManager) getContext().getSystemService(Context.CAMERA_SERVICE);
      for (String id : manager.getCameraIdList()) {
        CameraCharacteristics characteristics = manager.getCameraCharacteristics(id);
        Boolean flash = characteristics.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
        Integer facing = characteristics.get(CameraCharacteristics.LENS_FACING);
        if (Boolean.TRUE.equals(flash) && facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) {
          manager.setTorchMode(id, on);
          result.put("done", true);
          call.resolve(result);
          return;
        }
      }
      result.put("done", false);
      result.put("reason", "This phone has no flashlight that Myla can reach.");
    } catch (Exception e) {
      result.put("done", false);
      result.put("reason", "Android would not switch the flashlight: " + e.getMessage());
    }
    call.resolve(result);
  }

  @PluginMethod
  public void openAirplaneSettings(PluginCall call) {
    JSObject result = new JSObject();
    try {
      Intent intent = new Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS);
      intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
      getContext().startActivity(intent);
      result.put("opened", true);
    } catch (Exception e) {
      result.put("opened", false);
    }
    call.resolve(result);
  }

  // ---- Settings pages (only these, none about payments) and "find my phone" ----

  @PluginMethod
  public void openSettingsPage(PluginCall call) {
    String page = call.getString("page", "");
    String action;
    switch (page) {
      case "wifi": action = Settings.ACTION_WIFI_SETTINGS; break;
      case "bluetooth": action = Settings.ACTION_BLUETOOTH_SETTINGS; break;
      case "display": action = Settings.ACTION_DISPLAY_SETTINGS; break;
      case "sound": action = Settings.ACTION_SOUND_SETTINGS; break;
      case "battery": action = Settings.ACTION_BATTERY_SAVER_SETTINGS; break;
      case "storage": action = Settings.ACTION_INTERNAL_STORAGE_SETTINGS; break;
      case "apps": action = Settings.ACTION_APPLICATION_SETTINGS; break;
      case "notifications": action = Settings.ACTION_APP_NOTIFICATION_SETTINGS; break;
      case "location": action = Settings.ACTION_LOCATION_SOURCE_SETTINGS; break;
      case "developer": action = Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS; break;
      case "accessibility": action = Settings.ACTION_ACCESSIBILITY_SETTINGS; break;
      case "date": action = Settings.ACTION_DATE_SETTINGS; break;
      case "language": action = Settings.ACTION_LOCALE_SETTINGS; break;
      case "security": action = Settings.ACTION_SECURITY_SETTINGS; break;
      case "about": action = Settings.ACTION_DEVICE_INFO_SETTINGS; break;
      case "default_apps": action = Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS; break;
      case "vpn": action = Settings.ACTION_VPN_SETTINGS; break;
      case "airplane": action = Settings.ACTION_AIRPLANE_MODE_SETTINGS; break;
      case "nfc": action = Settings.ACTION_NFC_SETTINGS; break;
      case "network": action = Settings.ACTION_WIRELESS_SETTINGS; break;
      case "settings": action = Settings.ACTION_SETTINGS; break;
      default: action = null;
    }
    JSObject result = new JSObject();
    if (action == null) {
      result.put("opened", false);
      result.put("reason", "That is not a settings page I open.");
      call.resolve(result);
      return;
    }
    try {
      Intent intent = new Intent(action);
      if (page.equals("notifications")) intent.putExtra(Settings.EXTRA_APP_PACKAGE, getContext().getPackageName());
      intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
      getContext().startActivity(intent);
      result.put("opened", true);
    } catch (Exception e) {
      result.put("opened", false);
      result.put(
        "reason",
        page.equals("developer")
          ? "Developer options are not switched on yet. In About phone, tap Build number seven times first."
          : "Android would not open that page: " + e.getMessage()
      );
    }
    call.resolve(result);
  }

  private static MediaPlayer ringPlayer;
  private static int ringSavedVolume = -1;
  private static final Handler ringHandler = new Handler(Looper.getMainLooper());

  private static void stopRinging(Context context) {
    ringHandler.removeCallbacksAndMessages(null);
    try {
      if (ringPlayer != null) {
        ringPlayer.stop();
        ringPlayer.release();
      }
    } catch (Exception ignored) {
      // already stopped
    }
    ringPlayer = null;
    if (ringSavedVolume >= 0) {
      try {
        AudioManager audio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        if (audio != null) audio.setStreamVolume(AudioManager.STREAM_ALARM, ringSavedVolume, 0);
      } catch (Exception ignored) {
        // the volume stays where it is
      }
      ringSavedVolume = -1;
    }
  }

  // Rings the phone loudly (alarm volume, up to a minute) so it can be found.
  @PluginMethod
  public void ringPhone(PluginCall call) {
    final Context appContext = getContext().getApplicationContext();
    String action = call.getString("action", "start");
    JSObject result = new JSObject();
    if (action.equals("stop")) {
      boolean wasRinging = ringPlayer != null;
      stopRinging(appContext);
      result.put("done", true);
      result.put("wasRinging", wasRinging);
      call.resolve(result);
      return;
    }
    try {
      stopRinging(appContext);
      AudioManager audio = (AudioManager) appContext.getSystemService(Context.AUDIO_SERVICE);
      ringSavedVolume = audio.getStreamVolume(AudioManager.STREAM_ALARM);
      audio.setStreamVolume(AudioManager.STREAM_ALARM, audio.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0);
      android.net.Uri sound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
      if (sound == null) sound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
      MediaPlayer player = new MediaPlayer();
      player.setAudioAttributes(
        new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
      );
      player.setDataSource(appContext, sound);
      player.setLooping(true);
      player.prepare();
      player.start();
      ringPlayer = player;
      ringHandler.postDelayed(
        new Runnable() {
          @Override
          public void run() {
            stopRinging(appContext);
          }
        },
        60000
      );
      result.put("done", true);
    } catch (Exception e) {
      stopRinging(appContext);
      result.put("done", false);
      result.put("reason", "Android would not ring the phone: " + e.getMessage());
    }
    call.resolve(result);
  }

  // ---- Message notifications (only if the user allowed notification access) ----

  private boolean notificationAccessOn() {
    return NotificationManagerCompat.getEnabledListenerPackages(getContext()).contains(getContext().getPackageName());
  }

  @PluginMethod
  public void notificationStatus(PluginCall call) {
    JSObject result = new JSObject();
    result.put("allowed", notificationAccessOn());
    call.resolve(result);
  }

  @PluginMethod
  public void openNotificationAccess(PluginCall call) {
    JSObject result = new JSObject();
    try {
      Intent intent = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS);
      intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
      getContext().startActivity(intent);
      result.put("opened", true);
    } catch (Exception e) {
      result.put("opened", false);
    }
    call.resolve(result);
  }

  // The unread message notifications, newest first. The content stays on the phone.
  @PluginMethod
  public void readNotifications(PluginCall call) {
    String app = call.getString("app", "").trim().toLowerCase(Locale.ROOT);
    JSObject result = new JSObject();
    if (!notificationAccessOn()) {
      result.put("allowed", false);
      result.put("items", new JSArray());
      call.resolve(result);
      return;
    }
    List<MylaNotificationListener.Item> snapshot = new ArrayList<>();
    synchronized (MylaNotificationListener.items) {
      snapshot.addAll(MylaNotificationListener.items.values());
    }
    JSArray list = new JSArray();
    for (int i = snapshot.size() - 1; i >= 0 && list.length() < 15; i--) {
      MylaNotificationListener.Item item = snapshot.get(i);
      if (!app.isEmpty() && !item.app.toLowerCase(Locale.ROOT).contains(app)) continue;
      JSObject entry = new JSObject();
      entry.put("app", item.app);
      entry.put("title", item.title);
      entry.put("text", item.text);
      entry.put("count", item.count);
      entry.put("when", item.when);
      list.put(entry);
    }
    result.put("allowed", true);
    result.put("items", list);
    call.resolve(result);
  }

  // ---- Camera and screen recording ----

  @PluginMethod
  public void openCameraVideo(PluginCall call) {
    JSObject result = new JSObject();
    try {
      Intent intent = new Intent(MediaStore.INTENT_ACTION_VIDEO_CAMERA);
      intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
      getContext().startActivity(intent);
      result.put("opened", true);
    } catch (Exception e) {
      result.put("opened", false);
      result.put("reason", "Android would not open the camera: " + e.getMessage());
    }
    call.resolve(result);
  }

  // Android always shows its own "Start now" dialog first. After it, recording runs in a service.
  @PluginMethod
  public void startScreenRecording(PluginCall call) {
    if (ScreenRecordService.running) {
      JSObject already = new JSObject();
      already.put("started", false);
      already.put("reason", "The screen is already being recorded.");
      call.resolve(already);
      return;
    }
    MediaProjectionManager manager = (MediaProjectionManager) getContext().getSystemService(Context.MEDIA_PROJECTION_SERVICE);
    startActivityForResult(call, manager.createScreenCaptureIntent(), "recordPermissionResult");
  }

  @ActivityCallback
  private void recordPermissionResult(PluginCall call, ActivityResult result) {
    if (call == null) return;
    JSObject out = new JSObject();
    if (result.getResultCode() == Activity.RESULT_OK && result.getData() != null) {
      Intent service = new Intent(getContext(), ScreenRecordService.class);
      service.setAction(ScreenRecordService.ACTION_START);
      service.putExtra("resultCode", result.getResultCode());
      service.putExtra("data", result.getData());
      ContextCompat.startForegroundService(getContext(), service);
      out.put("started", true);
      // step aside so the recording shows the other apps
      Activity activity = getActivity();
      if (activity instanceof OverlayActivity) activity.finish();
      else if (activity != null) activity.moveTaskToBack(true);
    } else {
      out.put("started", false);
      out.put("reason", "You did not allow screen recording.");
    }
    call.resolve(out);
  }

  @PluginMethod
  public void stopScreenRecording(PluginCall call) {
    JSObject out = new JSObject();
    if (!ScreenRecordService.running) {
      out.put("stopped", false);
      out.put("reason", "The screen is not being recorded.");
    } else {
      try {
        Intent service = new Intent(getContext(), ScreenRecordService.class);
        service.setAction(ScreenRecordService.ACTION_STOP);
        getContext().startService(service);
        out.put("stopped", true);
      } catch (Exception e) {
        out.put("stopped", false);
        out.put("reason", "Use the Stop button in the recording notification.");
      }
    }
    call.resolve(out);
  }

  @PluginMethod
  public void placeCall(PluginCall call) {
    String number = call.getString("number", "").trim();
    JSObject result = new JSObject();
    if (number.isEmpty()) {
      result.put("started", false);
      result.put("reason", "There was no number to call.");
    } else if (getPermissionState("calls") != PermissionState.GRANTED) {
      result.put("started", false);
      result.put("reason", "Myla is not allowed to make calls yet.");
    } else {
      try {
        Intent intent = new Intent(Intent.ACTION_CALL, Uri.parse("tel:" + Uri.encode(number)));
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        int sim = call.getInt("sim", 0) == null ? 0 : call.getInt("sim", 0);
        boolean speaker = call.getBoolean("speaker", false);
        if (sim > 0) {
          PhoneAccountHandle handle = findSimAccount(sim);
          if (handle != null) intent.putExtra(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, handle);
          else result.put("note", "I could not choose SIM " + sim + ", so the phone used its usual SIM.");
        }
        if (speaker) intent.putExtra(TelecomManager.EXTRA_START_CALL_WITH_SPEAKERPHONE, true);
        getContext().startActivity(intent);
        if (speaker) {
          // some phones ignore the request above, so also switch the speaker on once connected
          final Context appContext = getContext().getApplicationContext();
          new Handler(Looper.getMainLooper()).postDelayed(
            new Runnable() {
              @Override
              public void run() {
                try {
                  AudioManager audio = (AudioManager) appContext.getSystemService(Context.AUDIO_SERVICE);
                  if (audio != null) audio.setSpeakerphoneOn(true);
                } catch (Exception ignored) {
                  // the phone keeps its own choice
                }
              }
            },
            3500
          );
        }
        result.put("started", true);
      } catch (Exception e) {
        result.put("started", false);
        result.put("reason", "Android would not start the call: " + e.getMessage());
      }
    }
    call.resolve(result);
  }

  // Opens a WhatsApp chat with the message typed in. The user presses send.
  @PluginMethod
  public void openWhatsAppChat(PluginCall call) {
    String number = digitsOnly(call.getString("number", ""));
    String text = call.getString("text", "");
    JSObject result = new JSObject();
    if (number.length() < 7) {
      result.put("opened", false);
      result.put("reason", "That does not look like a phone number.");
      call.resolve(result);
      return;
    }
    Uri uri = Uri.parse("https://wa.me/" + number + "?text=" + Uri.encode(text));
    PackageManager pm = getContext().getPackageManager();
    String[] packages = { "com.whatsapp", "com.whatsapp.w4b" };
    for (String pkg : packages) {
      if (pm.getLaunchIntentForPackage(pkg) == null) continue;
      Intent intent = new Intent(Intent.ACTION_VIEW, uri);
      intent.setPackage(pkg);
      intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
      try {
        getContext().startActivity(intent);
        result.put("opened", true);
        call.resolve(result);
        return;
      } catch (Exception ignored) {
        // try the next one
      }
    }
    result.put("opened", false);
    result.put("reason", "WhatsApp is not installed on this phone, or Android would not open it.");
    call.resolve(result);
  }

  // ---- Screenshots (through the accessibility service, which can only ask for a screenshot) ----

  // True when the Accessibility switch for Myla is on in Android's settings. (The service can be
  // on but not yet started after the app restarts; Android starts it again by itself.)
  private boolean accessibilitySwitchOn() {
    try {
      String enabled = Settings.Secure.getString(getContext().getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
      if (enabled == null) return false;
      String mine = getContext().getPackageName() + "/" + MylaAccessibilityService.class.getName();
      String shortForm = getContext().getPackageName() + "/." + MylaAccessibilityService.class.getSimpleName();
      return enabled.contains(mine) || enabled.contains(shortForm);
    } catch (Exception e) {
      return false;
    }
  }

  @PluginMethod
  public void screenshotStatus(PluginCall call) {
    JSObject result = new JSObject();
    result.put("enabled", MylaAccessibilityService.instance != null || accessibilitySwitchOn());
    result.put("running", MylaAccessibilityService.instance != null);
    call.resolve(result);
  }

  // Keeps Android from stopping Myla in the background (which also switches services off).
  @PluginMethod
  public void batteryStatus(PluginCall call) {
    PowerManager pm = (PowerManager) getContext().getSystemService(Context.POWER_SERVICE);
    JSObject result = new JSObject();
    result.put("exempt", pm != null && pm.isIgnoringBatteryOptimizations(getContext().getPackageName()));
    call.resolve(result);
  }

  @PluginMethod
  public void requestBatteryExemption(PluginCall call) {
    JSObject result = new JSObject();
    try {
      Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getContext().getPackageName()));
      intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
      getContext().startActivity(intent);
      result.put("opened", true);
    } catch (Exception e) {
      result.put("opened", false);
    }
    call.resolve(result);
  }

  // The "+" in the panel: continue in the full Myla app.
  @PluginMethod
  public void openMyla(PluginCall call) {
    Context appContext = getContext().getApplicationContext();
    Intent intent = new Intent(appContext, MainActivity.class);
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    try {
      appContext.startActivity(intent);
    } catch (Exception ignored) {
      // nothing to do
    }
    Activity activity = getActivity();
    if (activity instanceof OverlayActivity) activity.finish();
    call.resolve();
  }

  @PluginMethod
  public void openAccessibilitySettings(PluginCall call) {
    JSObject result = new JSObject();
    try {
      Intent intent = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
      intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
      getContext().startActivity(intent);
      result.put("opened", true);
    } catch (Exception e) {
      result.put("opened", false);
    }
    call.resolve(result);
  }

  // Speaks with Android's own voice, so it works even when Myla's window is gone.
  private void speakAloud(final Context ctx, final String text) {
    final TextToSpeech[] holder = new TextToSpeech[1];
    holder[0] = new TextToSpeech(ctx, new TextToSpeech.OnInitListener() {
      @Override
      public void onInit(int status) {
        final TextToSpeech engine = holder[0];
        if (status != TextToSpeech.SUCCESS || engine == null) return;
        engine.setLanguage(Locale.getDefault());
        engine.setOnUtteranceProgressListener(new UtteranceProgressListener() {
          @Override
          public void onStart(String utteranceId) {}

          @Override
          public void onDone(String utteranceId) {
            engine.shutdown();
          }

          @Override
          public void onError(String utteranceId) {
            engine.shutdown();
          }
        });
        engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "myla-screenshots");
      }
    });
  }

  // One series at a time, and a short quiet time afterwards, so nothing is captured twice.
  private static volatile long screenshotBusyUntil = 0;

  private static class Sequence {
    int remaining;
    boolean returnToMyla;
    final List<String> done = new ArrayList<>();
    final List<String> failed = new ArrayList<>();
    Activity origin;
  }

  // When every capture has been reported: say how it went, and bring Myla back if apps were opened.
  private void finishSequence(final Context appContext, final Sequence seq) {
    String text;
    if (seq.failed.isEmpty()) {
      text = seq.done.size() == 1 ? "Done. I took the screenshot." : "Done. I took " + seq.done.size() + " screenshots. They are in your gallery.";
    } else if (seq.done.isEmpty()) {
      text = "Sorry, I could not take the screenshot of " + join(seq.failed) + ".";
    } else {
      text = "I took the screenshot of " + join(seq.done) + ", but not of " + join(seq.failed) + ".";
    }
    screenshotBusyUntil = System.currentTimeMillis() + 4000;
    speakAloud(appContext, text);
    if (seq.returnToMyla) {
      Intent back = new Intent(appContext, MainActivity.class);
      back.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP);
      try {
        appContext.startActivity(back);
      } catch (Exception ignored) {
        // Android may refuse without the display-over-other-apps permission
      }
      if (seq.origin instanceof OverlayActivity && !seq.origin.isFinishing()) seq.origin.finish();
    }
  }

  private String join(List<String> items) {
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < items.size(); i++) {
      if (i > 0) out.append(i == items.size() - 1 ? " and " : ", ");
      out.append(items.get(i));
    }
    return out.toString();
  }

  private void reportCapture(final Context appContext, final Sequence seq, final String label, boolean ok, String reason) {
    if (ok) seq.done.add(label);
    else seq.failed.add(label);
    seq.remaining--;
    if (seq.remaining <= 0) {
      new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
        @Override
        public void run() {
          finishSequence(appContext, seq);
        }
      }, 1200);
    }

    JSObject event = new JSObject();
    event.put("label", label);
    event.put("ok", ok);
    event.put("reason", reason);
    event.put("needs", reason.contains("display over other apps") ? "overlay" : "");
    notifyListeners("screenshotDone", event, true);
    // A short message on screen as well: the app window may be gone by now.
    String text = ok ? "Screenshot requested: " + label : "Screenshot failed: " + label + ". " + reason;
    Toast.makeText(appContext, text, Toast.LENGTH_LONG).show();
  }

  // Captures once the target app is in front. If it is not in front yet, it waits a little
  // longer once; if it still is not, it says so instead of capturing the wrong screen.
  private void scheduleCapture(
    final Handler handler,
    final Context appContext,
    final Sequence seq,
    long at,
    final String label,
    final String targetPackage,
    final boolean[] opened
  ) {
    handler.postDelayed(
      new Runnable() {
        @Override
        public void run() {
          final MylaAccessibilityService service = MylaAccessibilityService.instance;
          if (service == null) {
            reportCapture(appContext, seq, label, false, "Screenshots were switched off.");
            return;
          }
          if (targetPackage.isEmpty()) {
            reportCapture(appContext, seq, label, service.screenshot(), "Android did not accept the screenshot request.");
            return;
          }
          if (!opened[0]) {
            reportCapture(appContext, seq, label, false, "Android did not let me open it. Allow Myla to display over other apps and, on Xiaomi, to display pop-up windows in the background (More, Phone).");
            return;
          }
          if (targetPackage.equals(MylaAccessibilityService.frontApp)) {
            reportCapture(appContext, seq, label, service.screenshot(), "Android did not accept the screenshot request.");
            return;
          }
          handler.postDelayed(
            new Runnable() {
              @Override
              public void run() {
                MylaAccessibilityService again = MylaAccessibilityService.instance;
                if (again != null && targetPackage.equals(MylaAccessibilityService.frontApp)) {
                  reportCapture(appContext, seq, label, again.screenshot(), "Android did not accept the screenshot request.");
                } else {
                  reportCapture(appContext, seq, label, false, "It did not come to the front, so I did not capture the wrong screen. Allow Myla to display over other apps and, on Xiaomi, to display pop-up windows in the background (More, Phone).");
                }
              }
            },
            1800
          );
        }
      },
      at
    );
  }

  // Takes a screenshot of the screen behind Myla (apps empty) or opens each app in turn and
  // captures it. It reports back that it is scheduled; each capture is reported later with
  // the screenshotDone event and a short on-screen message.
  @PluginMethod
  public void takeScreenshots(PluginCall call) {
    JSObject result = new JSObject();
    if (MylaAccessibilityService.instance == null) {
      result.put("scheduled", false);
      result.put("reason", "Screenshots are switched off. Turn on Myla screenshots in Accessibility.");
      result.put("needs", "screenshots");
      call.resolve(result);
      return;
    }
    if (System.currentTimeMillis() < screenshotBusyUntil) {
      result.put("scheduled", false);
      result.put("reason", "A screenshot is already in progress.");
      call.resolve(result);
      return;
    }
    List<String> extra = readList(call, "blocked");
    JSArray names = call.getArray("apps");
    Integer delayArg = call.getInt("delayMs", 3000);
    long delay = Math.max(1000, Math.min(8000, delayArg == null ? 3000 : delayArg));
    List<AppEntry> targets = new ArrayList<>();
    StringBuilder skipped = new StringBuilder();
    int wanted = 0;
    if (names != null) {
      for (int i = 0; i < names.length() && targets.size() < 4; i++) {
        String name = names.optString(i, "").trim();
        if (name.isEmpty()) continue;
        wanted++;
        AppEntry app = textIsBlocked(name, extra) ? null : findApp(name);
        if (app == null || appIsBlocked(app, extra)) {
          if (skipped.length() > 0) skipped.append(", ");
          skipped.append(name);
          continue;
        }
        targets.add(app);
      }
    }
    if (wanted > 0 && targets.isEmpty()) {
      result.put("scheduled", false);
      result.put("reason", "I could not open " + skipped + " (not found, or a banking or financial app, which I never open).");
      call.resolve(result);
      return;
    }
    final Context appContext = getContext().getApplicationContext();
    final PackageManager pm = appContext.getPackageManager();
    Handler handler = new Handler(Looper.getMainLooper());
    screenshotBusyUntil = System.currentTimeMillis() + (targets.isEmpty() ? delay + 3000 : targets.size() * (delay + 1500) + 12000);
    final Sequence seq = new Sequence();
    seq.origin = getActivity();
    seq.returnToMyla = !targets.isEmpty();
    seq.remaining = targets.isEmpty() ? 1 : targets.size();
    long at = 0;
    if (targets.isEmpty()) {
      // The screen behind Myla: step aside a moment before the capture, so her short reply
      // can still be spoken, then capture.
      final Activity activity = seq.origin;
      if (activity instanceof OverlayActivity) {
        handler.postDelayed(new Runnable() {
          @Override
          public void run() {
            if (!activity.isFinishing()) activity.finish();
          }
        }, Math.max(500, delay - 900));
      } else if (activity != null) {
        activity.moveTaskToBack(true);
      }
      at = delay;
      scheduleCapture(handler, appContext, seq, at, "the screen you were on", "", new boolean[] { true });
      result.put("count", 1);
    } else {
      for (final AppEntry app : targets) {
        final boolean[] opened = { false };
        handler.postDelayed(
          new Runnable() {
            @Override
            public void run() {
              Intent launch = pm.getLaunchIntentForPackage(app.packageName);
              if (launch == null) return;
              launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
              try {
                appContext.startActivity(launch);
                opened[0] = true;
              } catch (Exception ignored) {
                // reported when the capture time comes
              }
            }
          },
          at
        );
        at += delay;
        scheduleCapture(handler, appContext, seq, at, app.label, app.packageName, opened);
        at += 1500;
      }
      result.put("count", targets.size());
    }
    result.put("scheduled", true);
    if (skipped.length() > 0) result.put("skipped", skipped.toString());
    call.resolve(result);
  }
}
