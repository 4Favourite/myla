package app.myla.assistant;

import android.content.Intent;
import android.speech.RecognitionService;
import android.speech.SpeechRecognizer;

// Android expects an assistant to name a recognition service. Myla does its listening
// inside its own voice screen, so this one does nothing and is not offered to other apps.
public class MylaRecognitionService extends RecognitionService {

  @Override
  protected void onStartListening(Intent recognizerIntent, Callback listener) {
    try {
      listener.error(SpeechRecognizer.ERROR_CLIENT);
    } catch (Exception ignored) {
      // nothing to report to
    }
  }

  @Override
  protected void onCancel(Callback listener) {}

  @Override
  protected void onStopListening(Callback listener) {}
}
