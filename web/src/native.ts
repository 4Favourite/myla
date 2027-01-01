import { Capacitor, registerPlugin } from '@capacitor/core'
import type { PluginListenerHandle } from '@capacitor/core'
import { LocalNotifications } from '@capacitor/local-notifications'
import { SpeechRecognition } from '@capgo/capacitor-speech-recognition'
import { TextToSpeech } from '@capacitor-community/text-to-speech'
import { supabase } from './lib/supabase'

// Everything here only runs inside the Android app. In a normal browser the
// dashboard never calls any of it.
export const isNative = Capacitor.isNativePlatform()

const DEVICE_KEY = 'myla.deviceId'
const CHANNEL_ID = 'reminders'
const TEST_ID = 2147483000
const SUMMARY_TEST_ID = 2147483001
const SUMMARY_BASE_ID = 2147000000 // 7 ids from here are the daily morning summary alerts
const SUMMARY_DAYS = 7

function isReserved(id: number): boolean {
  return id === TEST_ID || id === SUMMARY_TEST_ID || (id >= SUMMARY_BASE_ID && id < SUMMARY_BASE_ID + SUMMARY_DAYS)
}

export type PhoneStatus = {
  notifications: 'granted' | 'denied' | 'not asked'
  exactAlarms: 'granted' | 'denied' | 'unknown'
  scheduledHere: number
  confirmed: number
  syncedAt: Date | null
  problem: string | null
  summary: string
}

// Android needs whole-number notification ids, so each reminder gets a stable one.
export function notificationId(uuid: string): number {
  let hash = 0
  for (let i = 0; i < uuid.length; i++) {
    hash = (hash * 31 + uuid.charCodeAt(i)) | 0
  }
  return hash === 0 || isReserved(hash) ? 1 : hash
}

async function readPermissions(): Promise<Pick<PhoneStatus, 'notifications' | 'exactAlarms'>> {
  const permission = await LocalNotifications.checkPermissions()
  const notifications =
    permission.display === 'granted' ? 'granted' : permission.display === 'denied' ? 'denied' : 'not asked'
  let exactAlarms: PhoneStatus['exactAlarms'] = 'unknown'
  try {
    const exact = (await LocalNotifications.checkExactNotificationSetting()) as unknown as Record<string, string>
    exactAlarms = exact.exact_alarm === 'granted' ? 'granted' : 'denied'
  } catch {
    // some Android versions have no such setting
  }
  return { notifications, exactAlarms }
}

export async function requestNotifications(): Promise<void> {
  await LocalNotifications.requestPermissions()
}

export async function openExactAlarmSettings(): Promise<void> {
  await LocalNotifications.changeExactNotificationSetting()
}

async function ensureChannel(): Promise<void> {
  await LocalNotifications.createChannel({
    id: CHANNEL_ID,
    name: 'Reminders',
    description: 'Reminders you set with Myla',
    importance: 5,
    visibility: 1,
    vibration: true,
  })
}

// Tell the database this phone exists, so Myla knows alerts are possible.
async function registerDevice(permissions: Record<string, string>): Promise<string> {
  const stored = localStorage.getItem(DEVICE_KEY)
  const patch = { last_seen_at: new Date().toISOString(), granted_permissions: permissions }
  if (stored) {
    const { data, error } = await supabase.from('devices').update(patch).eq('id', stored).select('id')
    if (!error && data && data.length > 0) return stored
  }
  const { data, error } = await supabase
    .from('devices')
    .insert({ name: 'Android phone', platform: 'android', ...patch })
    .select('id')
    .single()
  if (error || !data) throw new Error(`Could not register this phone: ${error?.message ?? 'unknown error'}`)
  localStorage.setItem(DEVICE_KEY, data.id as string)
  return data.id as string
}

async function markDelivered(reminderId: string, deviceId: string | null): Promise<boolean> {
  const { data, error } = await supabase
    .from('reminders')
    .update({ status: 'delivered', delivered_at: new Date().toISOString(), delivered_on_device: deviceId })
    .eq('id', reminderId)
    .eq('status', 'scheduled')
    .select('id')
  return !error && !!data && data.length > 0
}

// A reminder counts as delivered only with evidence: its notification is showing
// in the notification tray, or the app saw it arrive or be tapped.
async function confirmDelivered(deviceId: string): Promise<number> {
  const shown = (await LocalNotifications.getDeliveredNotifications()).notifications
  const shownIds = new Set(shown.map((n) => n.id))
  if (shownIds.size === 0) return 0
  const { data, error } = await supabase
    .from('reminders')
    .select('id')
    .eq('status', 'scheduled')
    .lte('remind_at', new Date().toISOString())
    .limit(100)
  if (error || !data) return 0
  let count = 0
  for (const row of data) {
    if (shownIds.has(notificationId(row.id as string)) && (await markDelivered(row.id as string, deviceId))) count++
  }
  return count
}

// Makes this phone's alarms match the saved reminders, then reports what is
// really scheduled (read back from the phone, not assumed).
export async function syncPhone(): Promise<PhoneStatus> {
  const permissions = await readPermissions()
  const status: PhoneStatus = { ...permissions, scheduledHere: 0, confirmed: 0, syncedAt: null, problem: null, summary: '' }
  if (permissions.notifications !== 'granted') return status

  await ensureChannel()
  const deviceId = await registerDevice({
    notifications: permissions.notifications,
    exact_alarms: permissions.exactAlarms,
  })
  status.confirmed = await confirmDelivered(deviceId)

  const { data, error } = await supabase
    .from('reminders')
    .select('id, title, remind_at')
    .eq('status', 'scheduled')
    .gt('remind_at', new Date().toISOString())
    .order('remind_at', { ascending: true })
    .limit(60)
  if (error) throw new Error(`Could not read your reminders: ${error.message}`)
  const rows = data ?? []

  const wanted = new Set(rows.map((r) => notificationId(r.id as string)))
  const pending = (await LocalNotifications.getPending()).notifications
  const pendingIds = new Set(pending.map((n) => n.id))

  const stale = pending.filter((n) => !isReserved(n.id) && !wanted.has(n.id))
  if (stale.length > 0) {
    await LocalNotifications.cancel({ notifications: stale.map((n) => ({ id: n.id })) })
  }

  const missing = rows.filter((r) => !pendingIds.has(notificationId(r.id as string)))
  if (missing.length > 0) {
    await LocalNotifications.schedule({
      notifications: missing.map((r) => ({
        id: notificationId(r.id as string),
        title: 'Reminder',
        body: r.title as string,
        channelId: CHANNEL_ID,
        extra: { reminderId: r.id },
        schedule: { at: new Date(r.remind_at as string), allowWhileIdle: true },
      })),
    })
  }

  const after = (await LocalNotifications.getPending()).notifications
  status.scheduledHere = after.filter((n) => wanted.has(n.id)).length
  if (status.scheduledHere < rows.length) {
    status.problem = `Only ${status.scheduledHere} of ${rows.length} reminders could be scheduled on this phone.`
  }
  try {
    status.summary = await syncMorningSummary()
  } catch (caught) {
    status.summary = `Could not schedule: ${caught instanceof Error ? caught.message : 'unknown error'}`
  }
  status.syncedAt = new Date()
  return status
}

// ---------------------------------------------------------------------------
// The daily morning summary alert. It only says the summary is ready; tapping it
// opens Myla and asks for a fresh summary, so it never shows out-of-date numbers.
// ---------------------------------------------------------------------------

function validZone(zone: string): boolean {
  try {
    new Intl.DateTimeFormat('en-US', { timeZone: zone })
    return true
  } catch {
    return false
  }
}

function zoneOffsetMinutes(ms: number, zone: string): number {
  const parts = new Intl.DateTimeFormat('en-US', {
    timeZone: zone,
    hourCycle: 'h23',
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
  }).formatToParts(new Date(ms))
  const get = (type: string) => Number(parts.find((p) => p.type === type)?.value)
  const asUtc = Date.UTC(get('year'), get('month') - 1, get('day'), get('hour'), get('minute'), get('second'))
  return Math.round((asUtc - Math.floor(ms / 1000) * 1000) / 60000)
}

function zonedTimeToUtc(y: number, m: number, d: number, hh: number, mm: number, zone: string): number {
  const guess = Date.UTC(y, m - 1, d, hh, mm)
  let utc = guess - zoneOffsetMinutes(guess, zone) * 60000
  utc = guess - zoneOffsetMinutes(utc, zone) * 60000
  return utc
}

function zoneYmd(ms: number, zone: string): { y: number; m: number; d: number } {
  const parts = new Intl.DateTimeFormat('en-US', {
    timeZone: zone,
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
  }).formatToParts(new Date(ms))
  const get = (type: string) => Number(parts.find((p) => p.type === type)?.value)
  return { y: get('year'), m: get('month'), d: get('day') }
}

function twelveHour(hh: number, mm: number): string {
  return `${hh % 12 === 0 ? 12 : hh % 12}:${String(mm).padStart(2, '0')} ${hh < 12 ? 'AM' : 'PM'}`
}

// Makes the phone's morning summary alerts match Settings (time, timezone, switch).
// Returns a plain sentence describing exactly what is scheduled.
export async function syncMorningSummary(): Promise<string> {
  const { data, error } = await supabase
    .from('settings')
    .select('timezone, display_name, morning_summary_time, switches')
    .maybeSingle()
  if (error) throw new Error(`Could not read Settings: ${error.message}`)

  const pending = (await LocalNotifications.getPending()).notifications
  const old = pending.filter((n) => n.id >= SUMMARY_BASE_ID && n.id < SUMMARY_BASE_ID + SUMMARY_DAYS)
  if (old.length > 0) await LocalNotifications.cancel({ notifications: old.map((n) => ({ id: n.id })) })

  const time = typeof data?.morning_summary_time === 'string' ? data.morning_summary_time : ''
  const switches = (data?.switches ?? {}) as Record<string, unknown>
  if (!time) return 'Off: set a morning summary time in Settings.'
  if (switches.morning_summary === false) return 'Off: the Morning summary switch in Settings is off.'

  const zone =
    typeof data?.timezone === 'string' && validZone(data.timezone)
      ? data.timezone
      : Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC'
  const [hh, mm] = time.split(':').map(Number)
  const name = typeof data?.display_name === 'string' ? data.display_name.trim() : ''

  const now = Date.now()
  const today = zoneYmd(now, zone)
  const notifications = []
  for (let i = 0; i < SUMMARY_DAYS + 1 && notifications.length < SUMMARY_DAYS; i++) {
    const at = zonedTimeToUtc(today.y, today.m, today.d + i, hh, mm, zone)
    if (at > now + 15000) {
      notifications.push({
        id: SUMMARY_BASE_ID + notifications.length,
        title: name ? `Good morning, ${name}` : 'Good morning',
        body: 'Your morning summary is ready. Tap to see your day.',
        channelId: CHANNEL_ID,
        extra: { type: 'summary' },
        schedule: { at: new Date(at), allowWhileIdle: true },
      })
    }
  }
  await LocalNotifications.schedule({ notifications })

  const after = (await LocalNotifications.getPending()).notifications.filter(
    (n) => n.id >= SUMMARY_BASE_ID && n.id < SUMMARY_BASE_ID + SUMMARY_DAYS,
  )
  if (after.length === 0) throw new Error('The phone did not accept the alerts.')
  return `Every day at ${twelveHour(hh, mm)} (${zone}), scheduled for the next ${after.length} days.`
}

export async function scheduleSummaryTest(): Promise<void> {
  await ensureChannel()
  await LocalNotifications.schedule({
    notifications: [
      {
        id: SUMMARY_TEST_ID,
        title: 'Good morning',
        body: 'Your morning summary is ready. Tap to see your day.',
        channelId: CHANNEL_ID,
        extra: { type: 'summary' },
        schedule: { at: new Date(Date.now() + 60000), allowWhileIdle: true },
      },
    ],
  })
}

export async function scheduleTest(): Promise<void> {
  await ensureChannel()
  await LocalNotifications.schedule({
    notifications: [
      {
        id: TEST_ID,
        title: 'Myla test',
        body: 'If you can see this, alerts work on this phone.',
        channelId: CHANNEL_ID,
        schedule: { at: new Date(Date.now() + 60000), allowWhileIdle: true },
      },
    ],
  })
}

// Notices when a reminder arrives or is tapped while the app is open or reopened.
export async function listenForDelivery(onChange: () => void, onSummaryTap: () => void): Promise<() => void> {
  const handle = async (extra: unknown) => {
    if ((extra as { type?: unknown } | undefined)?.type === 'summary') return
    const id = (extra as { reminderId?: unknown } | undefined)?.reminderId
    if (typeof id === 'string' && (await markDelivered(id, localStorage.getItem(DEVICE_KEY)))) onChange()
  }
  const received = await LocalNotifications.addListener('localNotificationReceived', (n) => {
    void handle(n.extra)
  })
  const tapped = await LocalNotifications.addListener('localNotificationActionPerformed', (event) => {
    if ((event.notification.extra as { type?: unknown } | undefined)?.type === 'summary') {
      onSummaryTap()
      return
    }
    void handle(event.notification.extra)
  })
  return () => {
    void received.remove()
    void tapped.remove()
  }
}

// ---------------------------------------------------------------------------
// Voice input inside the Android app. The app's built-in browser engine has no
// speech recognition, so this uses the phone's own recognizer through a plugin.
// ---------------------------------------------------------------------------

// Words the phone's recognizer should prefer when it offers several guesses
// (for example "Myla" over "my love", and the name you asked Myla to call you).
let vocabulary: string[] = ['myla']

export function setSpeechVocabulary(words: string[]) {
  vocabulary = ['myla', ...words.map((w) => w.trim().toLowerCase()).filter((w) => w.length > 2)]
}

function pickBest(matches: string[]): string {
  const known = matches.find((m) => vocabulary.some((w) => m.toLowerCase().includes(w)))
  return known ?? matches[0] ?? ''
}

export async function nativeSpeechReady(): Promise<{ ok: boolean; reason?: string }> {
  try {
    const status = await SpeechRecognition.available()
    if (!status.available) {
      return { ok: false, reason: 'Speech recognition is not available on this phone.' }
    }
    let permission = await SpeechRecognition.checkPermissions()
    if (permission.speechRecognition !== 'granted') {
      permission = await SpeechRecognition.requestPermissions()
    }
    if (permission.speechRecognition !== 'granted') {
      return { ok: false, reason: 'The microphone is not allowed. Allow it for Myla in the phone settings (Apps, Myla, Permissions).' }
    }
    return { ok: true }
  } catch (caught) {
    return { ok: false, reason: caught instanceof Error ? caught.message : 'Could not start speech recognition.' }
  }
}

// Listens for one stretch of speech (the phone ends it at a short pause).
// onPartial gets the live text, onEnded gets the last text heard.
const pause = (ms: number) => new Promise<void>((resolve) => setTimeout(resolve, ms))
let lastSegmentEnd = 0

export async function startNativeSegment(
  handlers: {
    onPartial: (text: string) => void
    onEnded: (lastText: string) => void
    onError: (message: string) => void
  },
  language: string,
): Promise<void> {
  let last = ''
  let finished = false
  const handles: { remove: () => Promise<void> }[] = []
  const cleanup = () => {
    for (const handle of handles) void handle.remove()
  }
  handles.push(
    await SpeechRecognition.addListener('partialResults', (event) => {
      const text = pickBest(event.matches ?? [])
      if (text) {
        last = text
        handlers.onPartial(text)
      }
    }),
  )
  handles.push(
    await SpeechRecognition.addListener('listeningState', (event) => {
      if (event.status === 'stopped' && !finished) {
        finished = true
        lastSegmentEnd = Date.now()
        cleanup()
        handlers.onEnded(last)
      }
    }),
  )
  // Give the last stretch a moment to let go of the microphone, and if the phone still says it
  // is running, stop it and try again quietly instead of showing an error (and beeping).
  const sinceEnd = Date.now() - lastSegmentEnd
  if (sinceEnd < 450) await pause(450 - sinceEnd)
  const tryStart = async (): Promise<string | null> => {
    try {
      await SpeechRecognition.start({ language, maxResults: 5, partialResults: true, popup: false })
      return null
    } catch (caught) {
      return caught instanceof Error ? caught.message : 'Could not start listening.'
    }
  }
  let problem = await tryStart()
  for (let attempt = 0; problem && /already|running|busy/i.test(problem) && attempt < 3; attempt++) {
    try {
      await SpeechRecognition.stop()
    } catch {
      // nothing was running
    }
    await pause(400)
    problem = await tryStart()
  }
  if (problem && !finished) {
    finished = true
    cleanup()
    handlers.onError(problem)
  }
}

export async function stopNativeListening(): Promise<void> {
  try {
    await SpeechRecognition.stop()
  } catch {
    // already stopped
  }
}

// ---------------------------------------------------------------------------
// Spoken replies inside the Android app, using the phone's own text-to-speech.
// (The app's built-in browser engine cannot speak.)
// ---------------------------------------------------------------------------

export type NativeVoice = { index: number; name: string; lang: string }

export async function nativeVoices(): Promise<NativeVoice[]> {
  try {
    const result = await TextToSpeech.getSupportedVoices()
    return result.voices.map((v, index) => ({ index, name: v.name, lang: v.lang }))
  } catch {
    return []
  }
}

// Resolves when Myla has finished speaking (or the speech was stopped).
export async function nativeSpeak(text: string, lang: string, voiceIndex?: number): Promise<void> {
  await TextToSpeech.speak({
    text,
    lang,
    rate: 1.0,
    pitch: 1.0,
    volume: 1.0,
    ...(voiceIndex !== undefined ? { voice: voiceIndex } : {}),
  })
}

export async function nativeStopSpeaking(): Promise<void> {
  try {
    await TextToSpeech.stop()
  } catch {
    // nothing was speaking
  }
}

// ---------------------------------------------------------------------------
// Phone actions: open an app, ask a music app to play something, lock the screen.
// These use Myla's own Android plugin (MylaDevicePlugin.java). Every answer says
// what really happened.
// ---------------------------------------------------------------------------

export type DeviceApp = { name: string; packageName: string }

interface MylaDevicePlugin {
  listApps(options: { blocked: string[] }): Promise<{ apps: DeviceApp[] }>
  openApp(options: { name: string; blocked: string[] }): Promise<{
    opened: boolean
    blocked?: boolean
    label?: string
    packageName?: string
    reason?: string
  }>
  playMusic(options: { query: string; packageName?: string; appName?: string; mode?: string; blocked: string[] }): Promise<{
    started: boolean
    searched?: boolean
    opened_app_only?: boolean
    label?: string
    reason?: string
  }>
  lockScreen(): Promise<{ locked: boolean; reason?: string; needs?: string }>
  adminStatus(): Promise<{ active: boolean }>
  requestAdmin(): Promise<{ requested: boolean; reason?: string }>
  openAdminSettings(): Promise<{ opened: boolean }>
  screenshotStatus(): Promise<{ enabled: boolean }>
  isOverlay(): Promise<{ overlay: boolean }>
  screenContext(): Promise<{ available: boolean; app: string; text: string }>
  callStatus(): Promise<{ calls: boolean; contacts: boolean; sim: boolean }>
  requestCallPermissions(options: { sim: boolean }): Promise<{ calls: boolean; contacts: boolean; sim: boolean }>
  findContacts(options: { name: string }): Promise<{ matches: { name: string; number: string }[]; denied?: boolean }>
  placeCall(options: { number: string; sim?: number; speaker?: boolean }): Promise<{ started: boolean; reason?: string; note?: string }>
  openWhatsAppChat(options: { number: string; text: string }): Promise<{ opened: boolean; reason?: string }>
  openAssistantSettings(): Promise<{ opened: boolean }>
  openSettingsPage(options: { page: string }): Promise<{ opened: boolean; reason?: string }>
  ringPhone(options: { action: string }): Promise<{ done: boolean; wasRinging?: boolean; reason?: string }>
  setAlarm(options: { hour: number; minute: number; label: string; days: string[] }): Promise<{ started: boolean; reason?: string }>
  setTimer(options: { seconds: number; label: string }): Promise<{ started: boolean; reason?: string }>
  setVolume(options: { stream: string; level: number; change: string }): Promise<{ done: boolean; percent?: number; reason?: string }>
  flashlight(options: { on: boolean }): Promise<{ done: boolean; reason?: string }>
  openAirplaneSettings(): Promise<{ opened: boolean }>
  notificationStatus(): Promise<{ allowed: boolean }>
  openNotificationAccess(): Promise<{ opened: boolean }>
  readNotifications(options: { app: string }): Promise<{
    allowed: boolean
    items: { app: string; title: string; text: string; count: number; when: number }[]
  }>
  whatsappCall(options: { name: string; video: boolean }): Promise<{ opened: boolean; reason?: string }>
  openCameraVideo(): Promise<{ opened: boolean; reason?: string }>
  startScreenRecording(): Promise<{ started: boolean; reason?: string }>
  stopScreenRecording(): Promise<{ stopped: boolean; reason?: string }>
  batteryStatus(): Promise<{ exempt: boolean }>
  requestBatteryExemption(): Promise<{ opened: boolean }>
  openMyla(): Promise<void>
  finishOverlay(): Promise<void>
  backgroundStatus(): Promise<{ overlay: boolean }>
  openOverlaySettings(): Promise<{ opened: boolean }>
  openAppPermissions(): Promise<{ opened: boolean }>
  openAccessibilitySettings(): Promise<{ opened: boolean }>
  takeScreenshots(options: { apps: string[]; delayMs: number; blocked: string[] }): Promise<{
    scheduled: boolean
    count?: number
    skipped?: string
    reason?: string
    needs?: string
  }>
  addListener(
    eventName: 'screenshotDone',
    listener: (event: { label: string; ok: boolean; reason?: string; needs?: string }) => void,
  ): Promise<PluginListenerHandle>
}

const MylaDevice = registerPlugin<MylaDevicePlugin>('MylaDevice')

// Apps you never want Myla to open, as a comma-separated list kept on this phone.
// (Banking and financial apps are always blocked, by Myla's own built-in list, as well.)
export function getBlockedApps(): string[] {
  try {
    return (localStorage.getItem('myla.blockedApps') ?? '')
      .split(',')
      .map((w) => w.trim().toLowerCase())
      .filter((w) => w.length >= 2)
  } catch {
    return []
  }
}

// False in a browser, and in an older build of the app that lacks the plugin.
export async function deviceAvailable(): Promise<boolean> {
  if (!isNative) return false
  try {
    await MylaDevice.adminStatus()
    return true
  } catch {
    return false
  }
}

export async function deviceApps(): Promise<DeviceApp[]> {
  try {
    return (await MylaDevice.listApps({ blocked: getBlockedApps() })).apps
  } catch {
    return []
  }
}

export async function deviceAdminActive(): Promise<boolean> {
  try {
    return (await MylaDevice.adminStatus()).active
  } catch {
    return false
  }
}

// Opens Android's screen for allowing Myla to lock the screen. Says honestly if it could not.
export async function deviceRequestAdmin(): Promise<{ opened: boolean; detail: string }> {
  try {
    const result = await MylaDevice.requestAdmin()
    if (result.requested) {
      return { opened: true, detail: 'Allow Myla on the screen that opened, then come back here.' }
    }
    const fallback = await MylaDevice.openAdminSettings()
    return fallback.opened
      ? {
          opened: true,
          detail:
            'The direct screen would not open, so I opened your phone settings. Find Device admin apps (search for it), choose Myla and activate it.',
        }
      : { opened: false, detail: result.reason ?? 'Android would not open the screen.' }
  } catch (caught) {
    return { opened: false, detail: caught instanceof Error ? caught.message : 'Android would not open the screen.' }
  }
}

// The text on the screen when Myla was called with the power button (if Android passed it on).
export async function deviceScreenContext(): Promise<{ available: boolean; app: string; text: string }> {
  try {
    return await MylaDevice.screenContext()
  } catch {
    return { available: false, app: '', text: '' }
  }
}

export async function deviceOpenAssistantSettings(): Promise<boolean> {
  try {
    return (await MylaDevice.openAssistantSettings()).opened
  } catch {
    return false
  }
}

// "0801 234 5678" becomes "+2348012345678" (the country code is only used for numbers that start with 0).
export function toInternational(raw: string, countryCode: string): string {
  const trimmed = raw.trim()
  const digits = trimmed.replace(/[^0-9]/g, '')
  if (trimmed.startsWith('+')) return `+${digits}`
  if (digits.startsWith('00')) return `+${digits.slice(2)}`
  if (digits.startsWith('0')) return `+${countryCode}${digits.slice(1)}`
  return digits.length >= 11 ? `+${digits}` : `+${countryCode}${digits}`
}

// Finds who to call or message: a number as given, or a contact by name.
export async function resolveContact(
  who: string,
  countryCode: string,
  needCalls: boolean,
  needSim = false,
): Promise<{ name: string; number: string } | { error: string }> {
  const raw = who.trim()
  if (/^[+\d][\d\s().-]{5,}$/.test(raw)) return { name: raw, number: toInternational(raw, countryCode) }
  try {
    let status = await MylaDevice.callStatus()
    if (!status.contacts || (needCalls && !status.calls) || (needSim && !status.sim)) {
      status = await MylaDevice.requestCallPermissions({ sim: needSim })
    }
    if (!status.contacts) return { error: 'Myla is not allowed to read your contacts. Allow it when Android asks, or give me the number.' }
    if (needCalls && !status.calls) return { error: 'Myla is not allowed to make calls. Allow it when Android asks.' }
    const found = await MylaDevice.findContacts({ name: raw })
    if (found.matches.length === 0) return { error: `I could not find a contact called "${raw}".` }
    const names = Array.from(new Set(found.matches.map((m) => m.name.toLowerCase())))
    const exact = found.matches.find((m) => m.name.toLowerCase() === raw.toLowerCase())
    if (names.length > 1 && !exact) {
      return { error: `I found more than one: ${found.matches.map((m) => m.name).join(', ')}. Say the full name.` }
    }
    const pick = exact ?? found.matches[0]
    return { name: pick.name, number: toInternational(pick.number, countryCode) }
  } catch (caught) {
    return { error: caught instanceof Error ? caught.message : 'Could not look up the contact.' }
  }
}

export async function devicePlaceCall(
  number: string,
  sim = 0,
  speaker = false,
): Promise<{ started: boolean; reason?: string; note?: string }> {
  try {
    return await MylaDevice.placeCall({ number, sim, speaker })
  } catch (caught) {
    return { started: false, reason: caught instanceof Error ? caught.message : 'Could not start the call.' }
  }
}

export async function deviceOpenWhatsApp(number: string, text: string): Promise<{ opened: boolean; reason?: string }> {
  try {
    return await MylaDevice.openWhatsAppChat({ number, text })
  } catch (caught) {
    return { opened: false, reason: caught instanceof Error ? caught.message : 'Could not open WhatsApp.' }
  }
}

export async function deviceWhatsAppCall(name: string, video: boolean): Promise<{ opened: boolean; reason?: string }> {
  try {
    return await MylaDevice.whatsappCall({ name, video })
  } catch (caught) {
    return { opened: false, reason: caught instanceof Error ? caught.message : 'Could not start the WhatsApp call.' }
  }
}

// What each settings page is called when Myla asks you to confirm opening it.
export const SETTINGS_LABELS: Record<string, string> = {
  wifi: 'Wi-Fi',
  bluetooth: 'Bluetooth',
  display: 'Display',
  sound: 'Sound',
  battery: 'Battery',
  storage: 'Storage',
  apps: 'Apps',
  notifications: 'Notifications',
  location: 'Location',
  developer: 'Developer options',
  accessibility: 'Accessibility',
  date: 'Date and time',
  language: 'Language',
  security: 'Security',
  about: 'About phone',
  default_apps: 'Default apps',
  vpn: 'VPN',
  airplane: 'Airplane mode',
  nfc: 'NFC',
  network: 'Network',
  settings: 'Phone',
}

export async function deviceStopRinging(): Promise<void> {
  try {
    await MylaDevice.ringPhone({ action: 'stop' })
  } catch {
    // not ringing
  }
}

// Message notifications on this phone (only if notification access was allowed). The content stays here.
export async function deviceNotificationsAllowed(): Promise<boolean> {
  try {
    return (await MylaDevice.notificationStatus()).allowed
  } catch {
    return false
  }
}

export async function deviceReadNotifications(
  app: string,
): Promise<{ app: string; title: string; text: string; count: number; when: number }[]> {
  try {
    return (await MylaDevice.readNotifications({ app })).items
  } catch {
    return []
  }
}

// What a missing switch is called, so the app can ask for exactly that one.
export type Need = 'screenshots' | 'admin' | 'overlay' | 'screen' | 'notifications'

// Takes the user to the right Android screen for one missing switch.
export async function fixNeed(need: Need): Promise<void> {
  if (need === 'screenshots') await deviceOpenAccessibility()
  else if (need === 'admin') await deviceRequestAdmin()
  else if (need === 'overlay') await deviceOpenOverlaySettings()
  else if (need === 'notifications') await MylaDevice.openNotificationAccess()
  else await deviceOpenAssistantSettings()
}

// Whether Android is allowed to stop Myla in the background (it also switches services off).
export async function deviceBatteryExempt(): Promise<boolean> {
  try {
    return (await MylaDevice.batteryStatus()).exempt
  } catch {
    return false
  }
}

export async function deviceRequestBattery(): Promise<boolean> {
  try {
    return (await MylaDevice.requestBatteryExemption()).opened
  } catch {
    return false
  }
}

// From the see-through panel: continue in the full Myla app.
export async function deviceOpenMyla(): Promise<void> {
  try {
    await MylaDevice.openMyla()
  } catch {
    // not available
  }
}

// True when this is the see-through panel opened by the power-button gesture.
export async function deviceIsOverlay(): Promise<boolean> {
  if (!isNative) return false
  try {
    return (await MylaDevice.isOverlay()).overlay
  } catch {
    return false
  }
}

export async function deviceFinishOverlay(): Promise<void> {
  try {
    await MylaDevice.finishOverlay()
  } catch {
    // not in the panel
  }
}

// Whether Myla may open an app while another app is in front ("display over other apps").
export async function deviceBackgroundAllowed(): Promise<boolean> {
  try {
    return (await MylaDevice.backgroundStatus()).overlay
  } catch {
    return false
  }
}

export async function deviceOpenOverlaySettings(): Promise<boolean> {
  try {
    return (await MylaDevice.openOverlaySettings()).opened
  } catch {
    return false
  }
}

export async function deviceOpenAppPermissions(): Promise<boolean> {
  try {
    return (await MylaDevice.openAppPermissions()).opened
  } catch {
    return false
  }
}

// Whether Myla may ask Android for screenshots (the accessibility switch is on).
export async function deviceScreenshotsAllowed(): Promise<boolean> {
  try {
    return (await MylaDevice.screenshotStatus()).enabled
  } catch {
    return false
  }
}

export async function deviceOpenAccessibility(): Promise<boolean> {
  try {
    return (await MylaDevice.openAccessibilitySettings()).opened
  } catch {
    return false
  }
}

// Each screenshot is reported when it happens, even if Myla was in the background at the time.
export async function onScreenshotDone(
  callback: (event: { label: string; ok: boolean; reason?: string; needs?: string }) => void,
): Promise<() => void> {
  if (!isNative) return () => {}
  try {
    const handle = await MylaDevice.addListener('screenshotDone', callback)
    return () => void handle.remove()
  } catch {
    return () => {}
  }
}

// Carries out one request from Myla and reports the real outcome.
export async function runDeviceAction(
  action: string,
  args: Record<string, unknown>,
  musicPackage: string,
): Promise<{ ok: boolean; detail: string; need?: Need }> {
  const blocked = getBlockedApps()
  try {
    if (action === 'open_app') {
      const result = await MylaDevice.openApp({ name: String(args.name ?? ''), blocked })
      return result.opened
        ? { ok: true, detail: `Opened ${result.label ?? 'the app'}.` }
        : { ok: false, detail: result.reason ?? 'Could not open that app.' }
    }
    if (action === 'play_music') {
      const query = String(args.query ?? '').trim()
      const appName = String(args.app ?? '').trim()
      const result = await MylaDevice.playMusic({
        query,
        appName: appName || undefined,
        packageName: musicPackage || undefined,
        mode: String(args.mode ?? 'play'),
        blocked,
      })
      if (result.started && result.searched) {
        return { ok: true, detail: `Searching "${query}" in ${result.label ?? 'your music app'}. Tap the song to play it.` }
      }
      if (result.started) {
        return {
          ok: true,
          detail: `Asked ${result.label ?? 'your music app'} to play "${query}". If nothing plays, that app may not accept play requests.`,
        }
      }
      if (result.opened_app_only) {
        return { ok: false, detail: `Opened ${result.label ?? 'the music app'}, but it would not start "${query}" by itself. Search for it there.` }
      }
      return { ok: false, detail: result.reason ?? 'Could not start the music.' }
    }
    if (action === 'take_screenshot') {
      const apps = Array.isArray(args.apps) ? (args.apps as unknown[]).map((a) => String(a)) : []
      const delayMs = Math.round(Number(args.delay_seconds ?? 3) * 1000)
      const caption = String(args.caption ?? '').trim()
      const result = await MylaDevice.takeScreenshots({ apps, delayMs, blocked })
      if (!result.scheduled) {
        return {
          ok: false,
          detail: result.reason ?? 'Could not start the screenshot.',
          need: result.needs === 'screenshots' ? 'screenshots' : undefined,
        }
      }
      const count = result.count ?? 1
      return {
        ok: true,
        detail:
          `${count > 1 ? `${count} screenshots are` : 'A screenshot is'} scheduled${caption ? ` (note: ${caption})` : ''}. ` +
          'Android saves them to your gallery, and I will tell you if one fails.' +
          (result.skipped ? ` Skipped: ${result.skipped}.` : ''),
      }
    }
    if (action === 'open_settings') {
      const page = String(args.page ?? '')
      const result = await MylaDevice.openSettingsPage({ page })
      return result.opened
        ? { ok: true, detail: `Opened the ${SETTINGS_LABELS[page] ?? page} settings.` }
        : { ok: false, detail: result.reason ?? 'Could not open that page.' }
    }
    if (action === 'ring_phone') {
      const stopping = args.action === 'stop'
      const result = await MylaDevice.ringPhone({ action: stopping ? 'stop' : 'start' })
      if (!result.done) return { ok: false, detail: result.reason ?? 'Could not ring the phone.' }
      return stopping
        ? { ok: true, detail: 'The phone stopped ringing.' }
        : { ok: true, detail: 'The phone is ringing. Tap Stop in Myla, or ask me to stop. It stops by itself after a minute.' }
    }
    if (action === 'set_alarm') {
      const at = new Date(String(args.at ?? ''))
      if (Number.isNaN(at.getTime())) return { ok: false, detail: 'The alarm time was not valid.' }
      const days = Array.isArray(args.repeat) ? (args.repeat as unknown[]).map((d) => String(d)) : []
      const result = await MylaDevice.setAlarm({
        hour: at.getHours(),
        minute: at.getMinutes(),
        label: String(args.label ?? ''),
        days,
      })
      return result.started
        ? { ok: true, detail: `Asked the Clock app to set the alarm${days.length > 0 ? ' (repeating)' : ''}. Open the Clock app to check it.` }
        : { ok: false, detail: result.reason ?? 'Could not set the alarm.' }
    }
    if (action === 'set_timer') {
      const result = await MylaDevice.setTimer({ seconds: Number(args.seconds ?? 60), label: String(args.label ?? '') })
      return result.started
        ? { ok: true, detail: 'Asked the Clock app to start the timer.' }
        : { ok: false, detail: result.reason ?? 'Could not start the timer.' }
    }
    if (action === 'set_volume') {
      const result = await MylaDevice.setVolume({
        stream: String(args.stream ?? 'media'),
        level: Number(args.level ?? -1),
        change: String(args.change ?? ''),
      })
      return result.done
        ? { ok: true, detail: `The ${String(args.stream ?? 'media')} volume is now ${result.percent ?? '?'} percent.` }
        : { ok: false, detail: result.reason ?? 'Could not change the volume.' }
    }
    if (action === 'flashlight') {
      const result = await MylaDevice.flashlight({ on: args.on !== false })
      return result.done
        ? { ok: true, detail: `The flashlight is ${args.on === false ? 'off' : 'on'}.` }
        : { ok: false, detail: result.reason ?? 'Could not switch the flashlight.' }
    }
    if (action === 'airplane_settings') {
      const result = await MylaDevice.openAirplaneSettings()
      return result.opened
        ? { ok: true, detail: 'Opened the airplane mode settings. Android needs you to tap the switch.' }
        : { ok: false, detail: 'Could not open the airplane mode settings.' }
    }
    if (action === 'camera_video') {
      const result = await MylaDevice.openCameraVideo()
      return result.opened
        ? { ok: true, detail: 'The camera is open in video mode. Tap the record button to start.' }
        : { ok: false, detail: result.reason ?? 'Could not open the camera.' }
    }
    if (action === 'screen_record') {
      if (args.action === 'stop') {
        const stopped = await MylaDevice.stopScreenRecording()
        return stopped.stopped
          ? { ok: true, detail: 'Stopping the screen recording. It is saved in Movies/Myla.' }
          : { ok: false, detail: stopped.reason ?? 'Could not stop the recording.' }
      }
      const started = await MylaDevice.startScreenRecording()
      return started.started
        ? { ok: true, detail: 'Recording the screen (video only). Use the Stop button in the notification, or ask me to stop.' }
        : { ok: false, detail: started.reason ?? 'Could not start recording.' }
    }
    if (action === 'lock_phone') {
      const result = await MylaDevice.lockScreen()
      return result.locked
        ? { ok: true, detail: 'Locked the screen.' }
        : { ok: false, detail: result.reason ?? 'Could not lock the screen.', need: result.needs === 'admin' ? 'admin' : undefined }
    }
  } catch (caught) {
    return { ok: false, detail: caught instanceof Error ? caught.message : 'The phone could not do that.' }
  }
  return { ok: false, detail: `The phone does not know the action "${action}".` }
}
