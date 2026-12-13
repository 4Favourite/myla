package app.myla.assistant;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.service.voice.VoiceInteractionSession;

// Runs when the assistant gesture is used: opens Myla's voice screen.
public class MylaVoiceInteractionSession extends VoiceInteractionSession {

  public MylaVoiceInteractionSession(Context context) {
    super(context);
  }

  @Override
  public void onShow(Bundle args, int showFlags) {
    super.onShow(args, showFlags);
    // A see-through panel over the current app, not a switch to the full Myla app.
    Intent intent = new Intent(getContext(), OverlayActivity.class);
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    startAssistantActivity(intent);
    hide();
  }
}
