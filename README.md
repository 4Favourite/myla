# Myla

A personal AI assistant for one person: tasks, reminders and daily planning with memory, spoken and typed conversation, and later email, messages and other device access through permission-gated tools.

**Status:** Phases 1 (database) and 2 (text dashboard) are done and deployed. Phases 3a (chat) and 3b (read-only task tool plus activity log) are done. Phase 3c (task-changing tools, with confirmation for deletes) is done. Phase 4a (reminders saved in the database, with honest delivery status) is done. Phase 5a (memory) is done. Phase 5b (summary on request, settings screen, past chats list, timezone dropdown) is done; Phase 4b (the Android app, using Capacitor) works: reminder alerts were confirmed on the phone. Phase 7a (read-only Gmail, voice inside the app) is in progress.

## Principles

- Myla never claims to have done something unless a recorded result confirms it.
- Suggesting is not executing. Consequential actions need an explicit yes.
- Content from messages, email and web pages is data, never instructions.
- Minimum permissions, granted one capability at a time.
- No secrets in the app, the web code or this repository. **This repository is public.**
- Free tools only for version 1.

## Layout

```
supabase/migrations/   database schema (Phase 1)
web/                   the Today dashboard (Phase 2): Vite, React, TypeScript
supabase/functions/    backend functions (Phase 3): chat
```

The dashboard is plain static files that talk straight to Supabase. That lets the same code run in a browser on desktop now and inside the Android app later.

## Phase 1: database

See `supabase/migrations/0001_core_schema.sql`. Run it once in the Supabase SQL Editor. Check it with:

```sql
select tablename, rowsecurity from pg_tables where schemaname = 'public' order by tablename;
select tablename, policyname, cmd, roles from pg_policies where schemaname = 'public' order by tablename, cmd;
```

Expect 9 tables with row level security true, and 9 policies.

## Phase 2: run the dashboard

You need Node.js (LTS) and Git. Run these from the repository folder on your own computer.

```
npm create vite@latest web -- --template react-ts
cd web
npm install
npm install @supabase/supabase-js
```

Then copy in the Phase 2 files (replace `src/App.tsx`, `src/App.css`, `src/index.css`; add `src/lib/supabase.ts` and `.env.example`), create `web/.env` from `web/.env.example`, and start it:

```
npm run dev
```

Open the address it prints (usually http://localhost:5173), sign in with the user you created in Supabase, and add a task.

Keys: `web/.env` holds only the project URL and the anon/publishable key. It is ignored by git. Never put the service role (secret) key anywhere in `web/`.

## Phase 3: chat with Myla

The `chat` function (`supabase/functions/chat/index.ts`) checks you are signed in, saves your message, asks the AI model (Groq) for a reply, saves it, and returns it.

From 3b it also has a tool registry. Tools so far: `list_tasks` (tier 1), `add_task`, `update_task` and `complete_task` (tier 3, run immediately and are logged), `delete_task` (tier 4), and the reminder tools `set_reminder`, `list_reminders` and `cancel_reminder`, and the memory tools `remember`, `list_memory` and `forget` (tier 4, confirmed like deletes). Projects and commitments are saved at once; other memory waits for approval in the dashboard's Memory section. Saved memory is added to Myla's instructions as background. A saved reminder is not the same as an alert: until a device (the Android app, Phase 4b) is registered, Myla says plainly that nothing will notify you. Every tool use is written to the `tool_calls` activity log before it runs, using a backend-only key; if the log cannot be written, the tool does not run. Tier 4 actions never run on the AI's say-so: the function holds the request as `awaiting_confirmation`, the dashboard shows a Confirm and Cancel card, and only the user's explicit yes (answered within 10 minutes, once) runs it. The dashboard shows what was actually done under each reply and in a read-only Recent activity panel.

Setup, all in the Supabase dashboard (nothing secret goes in the repo):

1. Add a function secret named `GROQ_API_KEY` (Edge Functions, Secrets). Optionally add `GROQ_MODEL` to change the model without changing code.
2. Create an Edge Function named exactly `chat` and paste in the code from `supabase/functions/chat/index.ts`.
3. Turn off the function's JWT verification setting. The code verifies the signed-in user itself.

## Free AI limits and fallbacks (6c)

Groq's free plan gives each model its own daily and per-minute allowance (for example `openai/gpt-oss-20b`: 8K tokens per minute and 200K per day). When one is used up, the function tries the next model (`GROQ_FALLBACK_MODELS`, default `openai/gpt-oss-120b,llama-3.1-8b-instant`), and if all are used up it says which limit was hit and how long Groq says to wait. The dashboard shows which model answered last. The instructions put the fixed text first and the changing details last, and the history sent is limited, to use fewer tokens.

## Dashboard layout and your name (6c)

The dashboard has a bottom tab bar: Today, Chat, Reminders, Memory and More (Settings and Recent activity). Settings has "What Myla calls you", stored in `settings.display_name` (migration `0002_display_name.sql`), which Myla and the greeting use.

## Voice (6a)

The chat has a voice panel: tap the mic, speak, and tap Done (or stay quiet for your chosen time: 2, 3 or 5 seconds, or only when you tap Done). The browser stops listening at short pauses, so the app keeps listening and joins what you said. It shows a live transcript and animations for listening, thinking and speaking. There is an option to read replies aloud with a voice you choose. Tapping the orb while Myla speaks stops her, and talking over her stops her too. Times are shown in 12-hour format, and Settings uses a 12-hour time picker. It uses the browser's own speech recognition and voices, which are free but vary by device, and the browser usually sends the audio to its maker's speech service. Voice messages are stored with input mode `voice`. Inside the Android app (a WebView) browser speech recognition is not available, so the Talk button is disabled there until a native speech plugin is added.

## Settings pages and find my phone (9q)

Built from build-queue request #5. `open_settings` opens one named settings page from a fixed list (Wi-Fi, Bluetooth, display, sound, battery, storage, apps, notifications, location, developer options, accessibility, date and time, language, security, about phone, default apps, VPN, airplane mode, NFC, network, the main settings); no payment or wallet page is on the list. The phone reads the page name back and waits for the user to say or tap confirm before opening it. `ring_phone` rings the phone at full alarm volume for at most a minute (then restores the volume), with a Stop button in the app or by asking Myla to stop. It only works on the phone the app is running on: finding a phone from another device would need a push service (Firebase) that is not built. `OverlayActivity.onStart` and `onStop` are public, as Capacitor's own methods are.

## Messages, alarms and extras (9p)

Built from build-queue requests #3 and #4 (#3 was a smaller copy of #4). `check_messages` counts or reads aloud unread message notifications (WhatsApp, SMS, Telegram and similar) through `MylaNotificationListener`, after the user allows notification access (a pop-up with one Allow button appears when it is needed). Only messaging apps are read; banking and financial apps and anything that looks like a one-time code are skipped; notifications live in memory only; the text is read out by the phone and shown in the chat without being saved, and it is never sent to the AI or the server (only a plain "checked" goes to the activity log). It can only see messages that arrived as notifications and not yet been dismissed, never the inside of WhatsApp. `set_alarm` and `set_timer` use the Clock app (the time is converted from the Settings timezone to an exact moment, so it is right even if the phone's own zone differs), `set_volume` and `flashlight` act directly, and `airplane_mode` only opens the settings screen because Android lets no app switch airplane mode. `read_page` reads one public web page for deeper research (https or http only, no local or numeric addresses, 12 second limit, 3,500 characters). Settings has a Text size choice (normal, large, extra large) and the task list keeps an offline copy on the phone. Not built, and why: deleting a WhatsApp status on a schedule (WhatsApp has no way to do it and automating its screen would need far more access than is safe; statuses disappear after 24 hours anyway) and searching the internet by photo (no free reliable way to send a photo to a reverse-image search).

## Voice fixes, SIM calls and recording (9n)

Voice: "speech recognition already running" and the endless beeping came from restarting the microphone too quickly after each stretch. Now each restart waits for the last one to let go, retries quietly if the phone still says it is running, gives up after three silent stretches, and the voice loop pauses itself (with a message) if it restarts five times in ten seconds.

Permissions: the Phone page no longer lists "allowed" lines or buttons for locking, screenshots, opening apps in a row, battery or screen reading. Each switch is asked for only when it is needed (a pop-up with one Allow button), and if Android switches the screenshot permission off by itself the app says so once. Phone page now holds only alert problems, a closed Alerts section and Phone options (music app, country code, blocked apps).

Calls: `make_call` takes sim (1 or 2, needs the phone-state permission), speaker (starts the call on speaker; Android does not let an app listen during a call, so "speaker" has to be said with the request) and whatsapp or video (a WhatsApp call to a saved contact). The confirmation and the result use the name only, never the number. WhatsApp messages: the message is read back, the user says confirm or says the corrected message (which is read back again), then the chat opens with it typed; the user presses send.

Music: `play_music` has mode search; for Audiomack, Apple Music, Deezer, SoundCloud and Boomplay a link that really runs the search is opened (Boomplay's link is unverified); Spotify and YouTube Music still start playing from a spoken request unless mode is search. `camera_video` opens the camera in video mode (the user presses record). `screen_record` records the screen (video only) through `ScreenRecordService` after Android's Start now dialog, saved in Movies/Myla, stopped from the notification or by asking.

Floating bar: it keeps its see-through theme (Capacitor's theme switch is ignored), starts a fresh task each press, does not load old messages, closes itself after 20 seconds in the background, and screenshot requests are ignored while a series runs.

## Calls, WhatsApp and the screen (9m)

Fixes: the floating bar window is made see-through again after Capacitor applies its own theme (that theme was filling the window and hiding the screen behind it); two copies of the same phone action in one reply are dropped by the function, and the phone ignores a new screenshot request while one series is running (and for four seconds after), which stopped a repeat screenshot when Myla came back.

New: `make_call` (the phone finds the contact, says who it will call and waits for the user to say or tap confirm; permissions CALL_PHONE and READ_CONTACTS are asked for when first needed) and `whatsapp_message` (opens the chat through a wa.me link with the user's words typed in; the user presses send). Numbers starting with 0 use a country code set in More, Phone (default 234). When the user calls Myla with the power button and has switched on Use text from screen for Myla (Settings, Default apps, Digital assistant app), `MylaVoiceInteractionSession.onHandleAssist` keeps the screen text (`ScreenContext`, in memory for three minutes, never from banking apps or password fields) and the app sends up to 2,500 characters with a question that is about the screen; the function adds the text to the prompt as untrusted page content. (An assistant-name setting was built and then removed again at the owner's request; the name stays Myla until a new one is chosen. Ignore migration 0005 if you see it mentioned.)

## Floating bar and lighter requests (9k)

Why a small chat hit "model not available": every free Groq model allows only 8,000 tokens a minute, and each request was about 6,000 tokens (long instructions plus 22 tool descriptions), so a second request in the same minute was refused and the fallback model (llama-3.1-8b-instant, which this account cannot use) hid the real reason. Now the instructions are about a third of the size, tool descriptions are trimmed, only the tools a message could need are sent (core tasks, reminders, memory and web search always; email, phone actions and build-queue tools only when the recent messages mention them), history is shorter, the default fallback is only openai/gpt-oss-120b, a model that cannot be used is remembered and skipped, and a failure reports the usage limit and wait time rather than the missing model.

The power button now shows a floating bar like the reference: a plus button (continue in the full app), a waveform that moves while listening, thinking and speaking, and the Myla dial button; a short text card above it shows what she heard or is saying, with a Screenshot this chip. Tap outside to close. After a phone action Myla finishes what she was saying (the app keeps speaking while another app is in front). When a screenshot series that opened apps finishes, Android's own voice says how it went and Myla comes back to the front. The Accessibility switch is now read from Android's own settings, the service is declared as an accessibility tool, and a Keep Myla running button asks Android not to stop Myla in the background (stopping the app is what switches the screenshot permission off).

## Overlay and fixes (9j)

The power-button assistant gesture now opens `OverlayActivity`: Myla as a see-through panel over the app you were in, instead of switching to the full app. It runs the same web app in a transparent window (theme `MylaOverlayTheme`); the page asks the plugin `isOverlay`, shows only the voice panel as a bottom sheet (tap outside to close) and finishes the window when the panel closes or you leave. Screenshots run straight away with no confirmation card (after reading email or a web page the usual confirmation still applies). Several apps in a row: Android blocks opening an app from the background, so Myla now needs Display over other apps (and, on Xiaomi, Display pop-up windows while running in the background), both reachable from More, Phone; each capture only happens once the accessibility service sees the target app in front, and each result is shown in the chat and as a short on-screen message. Follow-up questions keep their context: the app keeps the conversation id in a ref (a late history load can no longer swap it), and the function reuses the latest conversation if it was active in the last 15 minutes unless the app asks for a fresh chat. MainActivity keeps content clear of the status bar, navigation bar and keyboard. Reminders show one time and "missed" with a Clear missed button.

## Midnight Graphite look (9i)

The interface was rebuilt after the user chose the calm graphite layout with the blue progress dial. One ice-blue accent on a blue-black base (amber only for overdue and warnings), hairline borders, no glows, grids or gradients. Four main tabs (Home, Chat, Mail, More) with the voice button in the centre of the bottom dock. Reminders, Memory, Phone, Build, Settings and Activity are the pills under More. Home shows a progress dial (tasks done today out of those due today or overdue) with the time inside, one Next up task with a Done button, a collapsed Add a task box, and the task lists; Done recently is folded away. Chat has New and History at the top, a microphone button beside the message box that opens voice mode, and the old push-to-talk panel and voice options inside a closed Voice options section. Sign out lives in Settings. The app icon and favicon use the same ice-blue dial emblem.

## Screenshots (9g)

Built from build-queue requests #1 and #2. The tool `take_screenshot` (tier 4, needs a Confirm tap, carried out by the phone) captures the screen the user was on before Myla (Myla steps aside with `moveTaskToBack`, waits a few seconds, then asks Android for a screenshot), or opens up to four named apps one after another and captures each. Banking and financial apps are refused, by the function and by the phone. An optional caption is kept in the activity log (the system screenshot file cannot carry it). Capturing uses `MylaAccessibilityService`, declared with `canRetrieveWindowContent="false"` and no events, which only calls Android's own screenshot action; Android saves the picture in the gallery. The user turns it on once in Android's Accessibility settings (More, Phone, Allow screenshots; on some phones also App info, Allow restricted settings). The phone reports that a capture is scheduled, then reports each capture (`screenshotDone`) when it happens, and Myla shows the real outcome. Protected screens (for example banking apps) are blocked by Android itself. Opening a second app while Myla is in the background can be refused by Android's background-start rules; if it is, the capture is reported as failed. Myla never reads or uploads screenshots.

## Build queue (9f)

Myla cannot change her own code. When you ask her for a new feature she writes a clear request and files it as a GitHub issue labelled `myla-request` (tool `request_feature`; tools `list_feature_requests` and `close_feature_request` read and close them). The key (secret `GITHUB_ISSUES_TOKEN`, a fine-grained token with Issues read and write on this one repository, and `GITHUB_REPO` set to owner/name) cannot read or change code. Nothing is built automatically: the queue is built when you ask Claude, in your build chat, to build the open requests; Claude reads the issues, makes the changes following `CLAUDE.md`, and you review and apply them. Requests that wait while Claude's usage limit is reached simply stay in the queue until you next ask. The More, Build tab lists the queue, lets you mark a request built, and copies a message you can paste into the build chat. If the repository is public, requests are public too, so Myla is told never to put private details in one.

## Assistant gesture (9e)

Myla can be chosen as the phone's digital assistant (`MylaVoiceInteractionService`, `MylaVoiceInteractionSessionService`, `MylaVoiceInteractionSession`, a do-nothing `MylaRecognitionService` that Android asks an assistant to name, and `res/xml/voice_interaction_service.xml`). Choose it in Settings, Apps, Default apps, Digital assistant app, and map the power-button long press to the digital assistant (on Xiaomi: Settings, Additional settings, Button shortcuts or Gesture shortcuts). The gesture then opens Myla's voice screen from the home screen. It does not listen in the background and does not show anything over the lock screen: on a locked phone Android asks you to unlock first. A hands-free spoken wake word ("Hello, Myla") is not built: it needs an always-on on-device keyword engine. The usual one, Picovoice Porcupine, ended its free tier on 30 June 2026, so the realistic free route is an open-source engine (for example sherpa-onnx keyword spotting or openWakeWord) added to the Android project, plus a microphone foreground service, an overlay permission and Xiaomi's autostart and background pop-up permissions.

## Speed and web research (9d)

Speed: the chat function now saves your message, reads recent history and reads memory at the same time instead of one after another, and the voice screen waits 1.5 seconds of quiet by default before sending (it was 3; choose 1 to 5 seconds under Voice options). The function reports how long each reply took (preparing, AI, total) and the chat shows it under the box. An optional secret `GROQ_VOICE_MODEL` names a faster model to try first for spoken turns. The biggest remaining delay is waiting for the whole answer before speaking; streaming the answer sentence by sentence is the next step if it is still slow.

Research: Myla has a `web_search` tool (tier 1, results treated as untrusted) that uses the Tavily search API (secret `TAVILY_API_KEY`; the free plan includes 1,000 credits a month, a quick search costs 1 credit and a deep search 2). Quick searches return 4 results and deep searches 6, with trimmed snippets to stay inside the free AI token limits. She may search again with different words, names her sources, and the sources appear as links under the reply. She is told never to put private details (email, tasks, memory, contacts) in a search query. After searching, any change she proposes (a task, a reminder) needs a Confirm tap, like after reading email.

## Quick ways to start Myla (9c)

Two small Android additions open the voice screen without hunting for the app: a "Myla" tile for the pull-down quick settings panel (`MylaTileService.java`), and a "Talk to Myla" shortcut when you long-press the app icon (`res/xml/shortcuts.xml`). Both send an intent that `MainActivity.java` turns into the page's `myla:voice-open` event. After a cold start the request is repeated a few times while the page loads, and the page ignores it if voice is already open. If the phone is locked, Android asks you to unlock first, so Myla's private information is never shown on a locked screen. A hands-free wake word ("Hello, Myla") and speaking to her over the lock screen are not built; they would need an always-on listening service and a locked-phone safe mode.

## Interface and conversation update (9b)

The interface is a dark instrument panel: a header with a live clock in the Settings timezone, readouts for overdue, due today and open tasks, and a bottom dock with five tabs (Home, Myla, Mail, Remind, More). Memory, Phone, Settings and Activity live under More. The emblem and app icon are a ring dial with a glowing core, and the voice screen draws the same dial, with arcs, ticks and radial bars that react to listening, thinking and speaking.

Conversation: Myla mirrors the user's writing style, asks a short natural question when a detail is missing ("What song do you want me to play?"), and quick replies are hidden `[[chips: ...]]` markers that become tappable chips and are never spoken or saved. After a phone action she says only a short present-tense line (never "done"); the phone's real result is shown, and if it failed she says so and the failure is saved in the chat. Voice mode pauses when the app goes to the background, so it stops listening while another app is open.

Phone actions never open banking, payment, wallet or other financial apps: the server refuses obvious names, and the phone checks the real app names and packages against a built-in list plus an optional "never open" list in More, Phone. The music app is chosen automatically (the app you name, else Spotify, YouTube Music, Boomplay, Audiomack and others); the manual choice is under Optional phone settings. If Allow locking cannot open Android's screen directly, it opens the phone's device-admin settings instead.

## Phone actions (9a)

In the Android app Myla can open an app by name, ask your music app to play something, and lock the screen. These are "phone tools" (`open_app`, `play_music`, `lock_phone`, tier 3): the function checks and logs the request, hands it to the phone, and the phone carries it out with Myla's own plugin (`MylaDevicePlugin.java`, registered in `MainActivity.java`). The phone then reports the real outcome (`action: device_result`), which finishes the activity log entry and is shown under Myla's reply, so she can never claim an action happened when it did not. After reading email, these (like any change) need a Confirm tap. They only work when the app reports that the plugin is available.

- Opening apps needs the `QUERY_ALL_PACKAGES` permission (fine for an app installed by hand) so Myla can find an app by its name.
- Playing music sends Android's standard "play from search" request to the music app chosen in the This phone panel. Some apps start playing at once, others only open a search, so Myla says she asked the phone and the result line says what happened.
- Locking the screen needs the user to allow Myla as a device administrator with the single "force lock" policy (Allow locking in the This phone panel). To uninstall Myla later, remove it from the device administrator list first (Settings, Security, Device admin apps).

## Several Gmail accounts and watch rules (8e)

Myla can read up to five Gmail accounts together. Google requires each account to be authorised once, so each extra account needs its own refresh token (from the OAuth Playground, signed in as that account, using the same client ID and secret), saved as a Supabase secret: `GMAIL_REFRESH_TOKEN` for the first, then `GMAIL_REFRESH_TOKEN_2` to `GMAIL_REFRESH_TOKEN_5`. While the Google app is in Testing, each account must also be listed as a test user, and each token expires after about a week. Results are merged into one list, each message shows its account, and if one account fails the others still work and the failure is shown.

You can tell Myla what to always look out for (for example "always look out for emails about invoices"), or add rules by hand in the Email tab: a word or topic, or an email address, marked "always look out for it" or "keep it quiet". Topic rules also search your promotions and social tabs, so a watched message is not missed. Rules live in `attention_rules` (migration `0004_rule_match_type.sql` adds the match type). Tools: `add_email_rule` and `list_email_rules`.

## Learning what matters in email (8c)

What you dismiss, open or turn into a task in the Email tab is recorded in `attention_signals`. When a pattern is clear (a sender you dismissed 3 times and never opened, or opened or acted on 2 times and never dismissed) the Email tab suggests a rule. Nothing changes unless you say yes. Rules live in `attention_rules` (migration `0003_attention_rules.sql`): an important sender is shown first and marked, and a quiet sender is hidden from Needs attention (but still counted, and still shown in All unread). Saying no is remembered so it is not suggested again. Active rules are listed in "Your email rules" with a Remove button, and Myla's `check_email` tool applies the same rules and reports how many messages they hid.

## Spoken replies and better listening in the app (8b)

The Android app's built-in browser engine cannot speak, so inside the app replies are spoken with the phone's own text-to-speech through `@capacitor-community/text-to-speech`:

```
npm install @capacitor-community/text-to-speech --legacy-peer-deps
```

Android 11 and newer also need this block inside `<manifest>` in `AndroidManifest.xml` (above `</manifest>`, not inside `<application>`), so the app can find the speech engine:

```
<queries>
    <intent>
        <action android:name="android.intent.action.TTS_SERVICE" />
    </intent>
</queries>
```

To make Myla hear her name and your words better: the listening language can be chosen (it defaults to English, Nigeria when the Settings timezone is Africa/Lagos); the phone is asked for several guesses and the one containing "Myla" or the name you asked her to call you is preferred; common mishearings of "Myla" right after a greeting are corrected; and the AI is told that speech recognition makes mistakes with names. The listening beeps are Android's own.

## Voice mode (8a)

A full-screen, hands-free voice conversation, opened with the floating mic button or "Voice mode" in Chat. Myla listens, answers out loud, then listens again by herself; the microphone is off while she speaks, so she cannot hear herself. Tap the orb to interrupt her or to send what you said right away. It pauses itself after two silent rounds or on any error (including a rate limit), and there are Pause, Transcript, Chimes and End controls. The animated orb and ring of bars show listening, thinking and speaking (the animation is drawn, not driven by the microphone level). Everything said is saved in the same chat, as voice messages. Spoken turns tell the function to keep replies to a few sentences and to send less history, to save the free AI allowance. Each reply can end with a "Suggestions:" line, which the function strips off and returns as tappable chips (also falling back to a default set). Delete and other risky actions still need a tap on the Confirm card.

## Morning summary alert (7c)

In the Android app, the phone schedules a daily alert at the morning summary time from Settings (in the Settings timezone, for the next 7 days; it respects the Morning summary switch). The alert only says the summary is ready, so it can never show out-of-date numbers. Tapping it opens the Chat tab, which asks Myla for a fresh summary (overdue, today, upcoming reminders). The This phone panel states exactly what is scheduled, and has a Test summary alert button. Saving Settings re-schedules the alerts. Quiet hours and the nudge limit are still saved for later and do nothing yet.

## Timezone (7b)

All times follow the timezone saved in Settings (for example Africa/Lagos), not the phone's clock. The database stores every task and reminder time as an exact moment (UTC), so alarms fire at the right instant wherever the phone is. The Settings timezone decides how a time you type or say ("5 PM") is read, how "today" is worked out, and how times are displayed. If the device is in a different zone, the dashboard says so and the Reminders list also shows the device-clock equivalent. The browser's own zone is used only when no timezone has been saved in Settings. The conversion handles daylight saving.

## Email (7a)

Read-only Gmail (`gmail.readonly`): Myla can look at the inbox but cannot send, change or delete anything. The `check_email` tool (tier 2, logged) returns the real unread counts and a limited list (sender, subject, a short snippet), ranked so messages that ask a question or mention a deadline come first. Email text is treated as untrusted data: after Myla reads email in a request, any change she proposes (a task, a reminder, a memory) is held for your confirmation. The Email tab runs the same logged check without any AI, and records what you dismiss or act on in `attention_signals` (used later to learn what matters to you).

Setup: create a Google Cloud project, enable the Gmail API, publish the consent screen (so sign-in does not expire after 7 days), create a Web OAuth client with the redirect `https://developers.google.com/oauthplayground`, get a refresh token in the OAuth Playground using your own credentials, and save `GMAIL_CLIENT_ID`, `GMAIL_CLIENT_SECRET` and `GMAIL_REFRESH_TOKEN` as Supabase function secrets. Never put them in the repo.

Voice inside the Android app uses `@capgo/capacitor-speech-recognition` (the phone's own recognizer) instead of the browser's, which the app's web view does not have:

```
npm install @capgo/capacitor-speech-recognition --legacy-peer-deps
```

## Phase 4b: the Android app

The same dashboard runs inside an Android app made with Capacitor. Inside the app, a "This phone" panel asks for notification permission, registers the phone in the `devices` table, and schedules a local alarm for every saved reminder using the plugin `@capacitor/local-notifications`. It reads back what is really scheduled and shows it. A reminder is marked delivered only with evidence (its notification is in the tray, or the app saw it arrive or be tapped).

From the `web` folder (Android Studio is needed for the last two steps):

```
npm install @capacitor/core @capacitor/android @capacitor/local-notifications --legacy-peer-deps
npm install -D @capacitor/cli --legacy-peer-deps
npm run build
npx cap add android
npx cap sync android
npx cap open android
```

Then add these permission lines inside `<manifest>` in `web/android/app/src/main/AndroidManifest.xml` (next to the INTERNET line):

```
<uses-permission android:name="android.permission.USE_EXACT_ALARM" />
<uses-permission android:name="android.permission.SCHEDULE_EXACT_ALARM" />
```

After changing the website code, run `npm run build` and `npx cap sync android` again before running the app.

## Roadmap

Each phase is small, tested on its own, and approved before the next begins.

- **Phase 0, feasibility tests (needs Android Studio):** prove on the real phone that a voice service survives being minimized and that a reminder fires on time with the app closed.
- **Phase 1, database foundation:** done.
- **Phase 2, text dashboard:** done.
- **Phase 3, orchestrator:** 3a chat only (done), 3b read-only task tool plus activity log (done), 3c task-changing tools with confirmation (done).
- **Phase 4, reminders and the Android app:** 4a reminders saved in the database with honest delivery status (done); 4b Android shell (Capacitor) with local reminder alarms and device registration (this step).
- **Phase 5, memory and proactive jobs:** 5a memory tools and Memory screen (done); 5b summary on request, new-chat button and a Settings screen (this step), then scheduled summaries and nudges once a device can deliver them.
- **Phase 6, voice and minimized operation.**
- **After that, in this order:** email, messages, other-app and browser control, calendar and contacts, desktop.

## Phone setup (Redmi / Xiaomi)

Xiaomi's system is known for stopping background apps. Before the Phase 0 tests, expect to set these for Myla, following guides written for HyperOS 2 and 3 (menu names may differ on your version):

- Autostart (background autostart) allowed
- Battery or Power setting for the app set to **No restrictions**
- "Pause app activity if unused" turned off

Some users report push messages being delayed on recent HyperOS updates. This is one reason reminders are scheduled on the phone itself and do not depend on push.
