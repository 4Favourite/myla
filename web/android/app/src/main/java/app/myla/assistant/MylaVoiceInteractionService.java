package app.myla.assistant;

import android.service.voice.VoiceInteractionService;

// Lets Android offer Myla as the phone's "digital assistant". When the user picks it
// (Settings, Apps, Default apps, Digital assistant app), the assistant gesture, such as a
// long press of the power button, opens Myla's voice screen. It does not listen in the
// background: nothing is recorded until Myla's voice screen is open.
public class MylaVoiceInteractionService extends VoiceInteractionService {}
