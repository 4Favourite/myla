package app.myla.assistant;

import android.app.PendingIntent;
import android.content.Intent;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

// A "Myla" tile for the pull-down quick settings panel. Tapping it opens Myla's voice
// screen. If the phone is locked, Android asks you to unlock first.
public class MylaTileService extends TileService {

  @Override
  public void onStartListening() {
    Tile tile = getQsTile();
    if (tile != null) {
      tile.setState(Tile.STATE_INACTIVE);
      tile.updateTile();
    }
  }

  @Override
  @SuppressWarnings("deprecation")
  public void onClick() {
    Intent intent = new Intent(this, MainActivity.class);
    intent.setAction(MainActivity.VOICE_ACTION);
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    if (Build.VERSION.SDK_INT >= 34) {
      PendingIntent pending = PendingIntent.getActivity(
        this,
        0,
        intent,
        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
      );
      startActivityAndCollapse(pending);
    } else {
      startActivityAndCollapse(intent);
    }
  }
}
