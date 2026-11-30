// Voice input and in-tab reminders for the web build. Loaded on first use by WebPlatformServices.kt
// with a dynamic import(), so index.html does not need to know about it.

// ---------------------------------------------------------------- voice

const NOT_ALLOWED = "The microphone is off for this site. Allow it in the browser's site settings.";
const NO_SERVICE = 'Speech recognition is turned off in this browser.';
const NETWORK = 'Voice needs a connection in this browser.';

function recognitionClass() {
  return window.SpeechRecognition || window.webkitSpeechRecognition || null;
}

export function voiceAvailable() {
  return typeof recognitionClass() === 'function';
}

/** The recording in progress, or null. Only one runs at a time. */
let active = null;

/**
 * Starts listening. onPartial(text) gets the transcript so far; onDone(text, error) fires exactly
 * once. The browser ends the recording by itself after a pause, like the iOS app does.
 */
export function startVoice(onPartial, onDone) {
  const Recognition = recognitionClass();
  if (!Recognition) {
    onDone(null, 'Voice input is not available in this browser.');
    return;
  }
  // A second start ends the first: it hands back what it heard and its microphone is released.
  if (active) {
    const previous = active;
    finish(previous, previous.text || null, null);
  }

  const session = { rec: null, text: '', done: false, stopRequested: false, fallback: null, onDone };
  active = session;

  const rec = new Recognition();
  session.rec = rec;
  rec.lang = navigator.language || 'en-US';
  rec.interimResults = true;
  rec.continuous = false;
  rec.maxAlternatives = 1;

  rec.onresult = (event) => {
    if (session.done) return;
    let text = '';
    for (let i = 0; i < event.results.length; i++) {
      text += event.results[i][0]?.transcript ?? '';
    }
    session.text = text.trim();
    try { onPartial(session.text); } catch (e) { console.warn('[mellow] voice partial', e); }
  };
  rec.onerror = (event) => {
    const code = event.error;
    if (code === 'not-allowed') return finish(session, null, NOT_ALLOWED);
    if (code === 'service-not-allowed') return finish(session, null, NO_SERVICE);
    if (session.text) return finish(session, session.text, null);
    if (code === 'no-speech' || code === 'aborted') return finish(session, null, null);
    if (code === 'network') return finish(session, null, NETWORK);
    if (code === 'audio-capture') return finish(session, null, 'No microphone was found.');
    if (code === 'language-not-supported') return finish(session, null, 'Voice does not support this language in this browser.');
    finish(session, null, `Voice input stopped (${code || 'unknown error'}).`);
  };
  rec.onend = () => finish(session, session.text || null, null);

  begin(session, Recognition).catch((e) => finish(session, null, `Voice could not start: ${e?.message || e}`));
}

async function begin(session, Recognition) {
  const rec = session.rec;
  // Recent Chrome can recognise speech on the device. Use it when the language model is already
  // installed; otherwise (or in any other browser) fall back silently. Outside on-device mode the
  // browser sends the audio to its own speech service (Google's in Chrome, Apple's in Safari).
  if ('processLocally' in rec && typeof Recognition.available === 'function') {
    try {
      const status = await Promise.race([
        Recognition.available({ langs: [rec.lang], processLocally: true }),
        new Promise((resolve) => setTimeout(() => resolve('timeout'), 1500)),
      ]);
      if (status === 'available') rec.processLocally = true;
    } catch (e) {
      // Not supported for this language or browser: use the default service.
    }
  }
  if (session.done) return;
  if (session.stopRequested) return finish(session, null, null);
  rec.start();
}

/** Stops the microphone; the final result then arrives through onDone. */
export function stopVoice() {
  const session = active;
  if (!session || session.done) return;
  session.stopRequested = true;
  try { session.rec?.stop(); } catch (e) { /* not started yet; begin() sees stopRequested */ }
  // If the browser never reports the end, hand back what was heard so far.
  clearTimeout(session.fallback);
  session.fallback = setTimeout(() => finish(session, session.text || null, null), 1500);
}

function finish(session, text, error) {
  if (session.done) return;
  session.done = true;
  clearTimeout(session.fallback);
  if (active === session) active = null;
  const rec = session.rec;
  if (rec) {
    rec.onresult = rec.onerror = rec.onend = null;
    try { rec.abort(); } catch (e) { /* already ended */ }
  }
  try { session.onDone(text, error); } catch (e) { console.warn('[mellow] voice done', e); }
}

// ---------------------------------------------------------------- reminders

// There is no service worker or web push in this app, so reminders are timers in this tab: they
// only fire while Mellow is open. The app re-plans them every time it is opened or left.

/** setTimeout overflows above 2^31-1 ms (~24.8 days); longer waits are re-armed in steps. */
const MAX_WAIT = 20 * 24 * 60 * 60 * 1000;

/** Pending timer ids by reminder id. */
const timers = new Map();
/** Bumped on every schedule call, so a timer from an older plan never fires or re-arms. */
let plan = 0;
/** Counts schedule calls, so one that waited on the permission prompt cannot undo a newer one. */
let calls = 0;

export function remindersAvailable() {
  // Phone browsers (Chrome on Android) only show notifications from a service worker, which this
  // app does not have: `new Notification` throws there. Say no rather than "scheduled" and nothing.
  const phone = /Android|iPhone|iPad|iPod|Mobile/i.test(navigator.userAgent);
  return 'Notification' in window && !phone;
}

function cancelAll() {
  const count = timers.size;
  for (const id of timers.values()) clearTimeout(id);
  timers.clear();
  plan++;
  return count;
}

async function permission() {
  if (Notification.permission !== 'default') return Notification.permission;
  // Older Safari only supports the callback form.
  return await new Promise((resolve) => {
    const result = Notification.requestPermission(resolve);
    if (result && typeof result.then === 'function') result.then(resolve, () => resolve('denied'));
  });
}

function show(reminder) {
  try {
    const note = new Notification(reminder.title, { body: reminder.body, tag: `mellow.${reminder.id}` });
    note.onclick = () => {
      window.focus();
      note.close();
    };
  } catch (e) {
    // Android Chrome only shows notifications through a service worker.
    console.warn('[mellow] notification', e);
  }
}

function arm(reminder, at, myPlan) {
  if (myPlan !== plan) return;
  const wait = at - Date.now();
  const id = wait > MAX_WAIT
    ? setTimeout(() => arm(reminder, at, myPlan), MAX_WAIT)
    : setTimeout(() => {
        timers.delete(reminder.id);
        if (myPlan === plan) show(reminder);
      }, Math.max(0, wait));
  timers.set(reminder.id, id);
}

/**
 * Replaces every pending reminder. json is a list of
 * {"id","title","body","year","month","day","hour","minute"} in local time. Returns a one-line summary.
 */
export async function scheduleReminders(json) {
  let reminders;
  try {
    reminders = JSON.parse(json);
  } catch (e) {
    return 'Could not read the reminder plan.';
  }
  const call = ++calls;
  const cleared = cancelAll();
  if (!('Notification' in window)) return 'Notifications are not supported in this browser.';
  if (reminders.length === 0) return cleared ? `Cancelled ${cleared} pending.` : 'Nothing to schedule.';

  let granted;
  try {
    granted = (await permission()) === 'granted';
  } catch (e) {
    granted = false;
  }
  if (!granted) return "Notifications are blocked for this site. Allow them in the browser's site settings.";

  // Another call may have started while the permission prompt was open; the newest one wins.
  if (call !== calls) return 'Replaced by a newer reminder plan.';
  cancelAll();
  const myPlan = plan;
  const now = Date.now();
  let scheduled = 0;
  for (const r of reminders) {
    const at = new Date(r.year, r.month - 1, r.day, r.hour, r.minute).getTime();
    if (!Number.isFinite(at) || at <= now) continue;
    arm(r, at, myPlan);
    scheduled++;
  }
  return `Scheduled ${scheduled}. They show while Mellow is open in a tab.`;
}
