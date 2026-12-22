package app.myla.assistant;

import android.app.assist.AssistContent;
import android.app.assist.AssistStructure;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.service.voice.VoiceInteractionSession;

// Runs when the assistant gesture is used: opens Myla as a floating bar over the current app
// and keeps the text on that screen (if the user allowed it) so Myla can answer about it.
public class MylaVoiceInteractionSession extends VoiceInteractionSession {

  public MylaVoiceInteractionSession(Context context) {
    super(context);
  }

  @Override
  public void onShow(Bundle args, int showFlags) {
    super.onShow(args, showFlags);
    ScreenContext.clear();
    // A floating bar over the current app, not a switch to the full Myla app.
    Intent intent = new Intent(getContext(), OverlayActivity.class);
    // A fresh bar on every press, so an old one can never be left half-working.
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
    startAssistantActivity(intent);
  }

  // Android calls this with what is on the screen, if "Use text from screen" is on for Myla.
  @Override
  @SuppressWarnings("deprecation")
  public void onHandleAssist(Bundle data, AssistStructure structure, AssistContent content) {
    super.onHandleAssist(data, structure, content);
    ScreenContext.update(structure);
  }
}
