package app.myla.assistant;

import android.os.Bundle;
import android.service.voice.VoiceInteractionSession;
import android.service.voice.VoiceInteractionSessionService;

public class MylaVoiceInteractionSessionService extends VoiceInteractionSessionService {

  @Override
  public VoiceInteractionSession onNewSession(Bundle args) {
    return new MylaVoiceInteractionSession(this);
  }
}
