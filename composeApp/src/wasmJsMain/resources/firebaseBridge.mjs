// Web bridge between the Kotlin app and the Firebase JS SDK.
//
// Exposes `window.mellowBridge` with two async functions that take and return JSON strings:
//   generate(requestJson) -> { ok, text, source, sourceReported, modelVersion } | { ok: false, kind, message }
//   status()              -> { configured, appCheck, uid, onDevice, config, error }
//
// Inference goes through Firebase AI Logic's hybrid API, so the SDK itself decides between
// Chrome's built-in Gemini Nano and cloud Gemini according to the mode Kotlin's HybridRouter chose.

// The on-screen keyboard on iOS 27 (see iosKeyboardFix.js). It only needs to be in place before
// the first tap on a text field, so loading it from here is early enough.
{
  const s = document.createElement("script");
  s.src = "iosKeyboardFix.js";
  document.head.appendChild(s);
}

// Keyboard diagnostics, off unless the address has ?debug=1 (see kbdebug.js). Loaded here so
// it is in place before the first tap; nothing else in the app depends on it.
{
  const q = new URLSearchParams(self.location.search);
  if (q.has("debug")) {
    const s = document.createElement("script");
    s.src = "kbdebug.js";
    document.head.appendChild(s);
  }
}

const FIREBASE_VERSION = "13.4.0";
const cdn = (name) => `https://www.gstatic.com/firebasejs/${FIREBASE_VERSION}/firebase-${name}.js`;

const CONFIG_DEFAULTS = {
  fast_model: "gemini-3.5-flash-lite",
  deep_model: "gemini-4-hydrogen",
  cloud_thinking: "MEDIUM",
  ios_input_token_budget: 2500,
  android_input_token_budget: 2500,
  web_input_token_budget: 6000,
};

const state = {
  ready: null,
  sdk: null,
  ai: null,
  models: new Map(),
  auth: null,
  authSdk: null,
  config: { ...CONFIG_DEFAULTS },
  appCheck: false,
  uid: null,
  error: null,
};

function isLocalHost() {
  const host = self.location.hostname;
  return host === "localhost" || host === "127.0.0.1" || host === "[::1]";
}

function init() {
  if (state.ready) return state.ready;
  state.ready = (async () => {
    let firebaseConfig, appCheckSiteKey;
    try {
      ({ firebaseConfig, appCheckSiteKey } = await import("./firebase-config.js"));
    } catch (e) {
      throw new Error("firebase-config.js is missing. Copy firebase-config.js.example and fill it in.");
    }

    const [{ initializeApp }, sdk] = await Promise.all([import(cdn("app")), import(cdn("ai"))]);
    const app = initializeApp(firebaseConfig);

    // App Check must be initialised before any other Firebase service is used.
    if (appCheckSiteKey && !appCheckSiteKey.startsWith("REPLACE_")) {
      try {
        const { initializeAppCheck, ReCaptchaEnterpriseProvider } = await import(cdn("app-check"));
        // localhost is an allowed domain on the reCAPTCHA key, so local runs use the real provider.
        // Open the page with ?appCheckDebug=1 to use a debug token instead (printed to the console;
        // register it in the Firebase console), e.g. for a browser where reCAPTCHA is blocked.
        if (isLocalHost() && new URLSearchParams(self.location.search).has("appCheckDebug")) {
          self.FIREBASE_APPCHECK_DEBUG_TOKEN = true;
        }
        initializeAppCheck(app, {
          provider: new ReCaptchaEnterpriseProvider(appCheckSiteKey),
          isTokenAutoRefreshEnabled: true,
        });
        state.appCheck = true;
      } catch (e) {
        console.warn("[mellow] App Check failed to initialise", e);
      }
    } else {
      console.warn("[mellow] App Check is not configured: appCheckSiteKey is still a placeholder.");
    }

    state.sdk = sdk;
    state.ai = sdk.getAI(app, { backend: new sdk.GoogleAIBackend() });

    // Remote Config and Auth are best effort: the app works on defaults and as a guest without them.
    try {
      const { getRemoteConfig, fetchAndActivate, getValue } = await import(cdn("remote-config"));
      const remoteConfig = getRemoteConfig(app);
      remoteConfig.defaultConfig = CONFIG_DEFAULTS;
      remoteConfig.settings.minimumFetchIntervalMillis = 60 * 60 * 1000;
      await fetchAndActivate(remoteConfig);
      for (const key of Object.keys(CONFIG_DEFAULTS)) {
        const value = getValue(remoteConfig, key);
        state.config[key] = typeof CONFIG_DEFAULTS[key] === "number" ? value.asNumber() : value.asString();
      }
    } catch (e) {
      console.warn("[mellow] Remote Config unavailable, using defaults", e);
    }

    try {
      state.authSdk = await import(cdn("auth"));
      const { getAuth, signInAnonymously } = state.authSdk;
      state.auth = getAuth(app);
      // Wait for a persisted session (a Google account from an earlier visit) before falling back to a guest.
      await state.auth.authStateReady();
      if (!state.auth.currentUser) await signInAnonymously(state.auth);
      state.uid = state.auth.currentUser.uid;
    } catch (e) {
      console.warn("[mellow] Anonymous sign-in unavailable", e);
    }
  })().catch((e) => {
    state.error = String(e?.message ?? e);
    state.ready = null; // allow a retry after the config is fixed
    throw e;
  });
  return state.ready;
}

async function onDeviceAvailability() {
  try {
    if (typeof self.LanguageModel === "undefined") return "unsupported";
    return await self.LanguageModel.availability();
  } catch (e) {
    return "unknown";
  }
}

function modelFor(mode, cloudModel, responseJsonSchema, thinking, plainText) {
  // The schema is part of the key: it lists the target aliases of the current prompt. A plain-text
  // request (Milo's router and chat answers) has no schema and no JSON mime type.
  const key = `${mode}|${cloudModel}|${thinking ?? ""}|${plainText ? "plain" : (responseJsonSchema ?? "")}`;
  let model = state.models.get(key);
  if (!model) {
    const { InferenceMode, getGenerativeModel } = state.sdk;
    const sdkMode = {
      ONLY_ON_DEVICE: InferenceMode.ONLY_ON_DEVICE,
      PREFER_ON_DEVICE: InferenceMode.PREFER_ON_DEVICE,
      ONLY_IN_CLOUD: InferenceMode.ONLY_IN_CLOUD,
    }[mode];
    if (!sdkMode) throw new Error(`Unknown inference mode ${mode}`);

    const generationConfig = plainText ? {} : { responseMimeType: "application/json" };
    // How hard the cloud model thinks (MINIMAL, LOW, MEDIUM, HIGH); absent means its default.
    if (thinking) generationConfig.thinkingConfig = { thinkingLevel: thinking };
    const params = {
      mode: sdkMode,
      inCloudParams: { model: cloudModel, generationConfig },
    };
    if (responseJsonSchema && !plainText) {
      try {
        params.onDeviceParams = { promptOptions: { responseConstraint: JSON.parse(responseJsonSchema) } };
      } catch (e) {
        console.warn("[mellow] Ignoring an unparsable response schema", e);
      }
    }
    model = getGenerativeModel(state.ai, params);
    if (state.models.size >= 16) state.models.clear();
    state.models.set(key, model);
  }
  return model;
}

function classifyError(error, mode) {
  const message = String(error?.message ?? error);
  const text = `${error?.code ?? ""} ${message}`.toLowerCase();
  // An overloaded model counts as rate limited, so Plan Builder retries once on the fast model.
  const busy = ["429", "resource_exhausted", "quota", "503", "high demand", "overloaded"];
  if (busy.some((word) => text.includes(word))) return "RATE_LIMITED";
  if (mode === "ONLY_ON_DEVICE") return "ON_DEVICE_UNAVAILABLE";
  if (self.navigator && self.navigator.onLine === false) return "OFFLINE";
  return "OTHER";
}

// A small on-device model can occasionally run away inside constrained output and never finish.
// Give up after this long so the app is never left on "Working…". Cloud-only calls get longer:
// the deep model has been seen to take close to a minute on a plan.
const GENERATE_TIMEOUT_MS = 60_000;
const CLOUD_TIMEOUT_MS = 180_000;

function withTimeout(promise, ms) {
  let timer;
  const timeout = new Promise((_, reject) => {
    timer = setTimeout(() => reject(new Error(`The model did not answer within ${ms / 1000} seconds.`)), ms);
  });
  return Promise.race([promise, timeout]).finally(() => clearTimeout(timer));
}

async function generate(requestJson) {
  let request;
  const started = performance.now();
  try {
    request = JSON.parse(requestJson);
    await init();
    console.info(`[mellow] generate start: mode=${request.mode}, prompt=${request.prompt.length} chars`);
    const model = modelFor(request.mode, request.cloudModel, request.responseJsonSchema, request.thinking, request.plainText === true);
    const result = await withTimeout(
      model.generateContent(request.prompt),
      request.mode === "ONLY_IN_CLOUD" ? CLOUD_TIMEOUT_MS : GENERATE_TIMEOUT_MS,
    );
    console.info(`[mellow] generate done in ${Math.round(performance.now() - started)} ms`);
    const response = result.response;

    // Prefer what the SDK reports. Only when it reports nothing do we infer from the mode.
    const { InferenceSource } = state.sdk;
    const reported = response.inferenceSource;
    let source;
    if (reported === InferenceSource.IN_CLOUD) source = "IN_CLOUD";
    else if (reported === InferenceSource.ON_DEVICE) source = "ON_DEVICE";
    else if (request.mode === "ONLY_IN_CLOUD") source = "IN_CLOUD";
    else if (request.mode === "ONLY_ON_DEVICE") source = "ON_DEVICE";
    else source = (await onDeviceAvailability()) === "available" ? "ON_DEVICE" : "IN_CLOUD";

    return JSON.stringify({
      ok: true,
      text: response.text(),
      source,
      sourceReported: reported !== undefined,
      modelVersion: response.modelVersion ?? null,
    });
  } catch (error) {
    console.error(`[mellow] generate failed after ${Math.round(performance.now() - started)} ms`, error);
    return JSON.stringify({
      ok: false,
      kind: classifyError(error, request?.mode),
      message: String(error?.message ?? error),
    });
  }
}

async function status() {
  let configured = true;
  try {
    await init();
  } catch (e) {
    configured = false;
  }
  return JSON.stringify({
    configured,
    appCheck: state.appCheck,
    uid: state.uid,
    guest: state.auth?.currentUser?.isAnonymous ?? null,
    onDevice: await onDeviceAvailability(),
    online: self.navigator ? self.navigator.onLine !== false : true,
    config: state.config,
    error: state.error,
  });
}

// A fresh Firebase ID token for the signed-in guest, or null. The SDK refreshes it when needed.
async function idToken() {
  try {
    await init();
    return state.auth?.currentUser ? await state.auth.currentUser.getIdToken() : null;
  } catch (e) {
    return null;
  }
}

// JSON POST for the sync client. Never throws: status 0 means the server was not reached.
async function httpPost(url, bearer, body) {
  try {
    const response = await fetch(url, {
      method: "POST",
      headers: { "Content-Type": "application/json", Authorization: `Bearer ${bearer}` },
      body,
    });
    return JSON.stringify({ status: response.status, body: await response.text() });
  } catch (e) {
    return JSON.stringify({ status: 0, body: String(e?.message ?? e) });
  }
}

function describeAccount() {
  const user = state.auth?.currentUser;
  if (!user) return null;
  state.uid = user.uid;
  const google = user.providerData.find((p) => p.providerId === "google.com");
  return { uid: user.uid, isGuest: user.isAnonymous, label: user.email ?? google?.email ?? user.displayName ?? null };
}

async function account() {
  try {
    await init();
  } catch (e) {
    return JSON.stringify({ account: null, error: String(e?.message ?? e) });
  }
  return JSON.stringify({ account: describeAccount(), error: null });
}

// Opens Google's popup. A guest is linked first so the user id (and everything already synced
// under it) is kept; if that Google account already has a Mellow user, sign in to that one.
async function signInWithGoogle() {
  try {
    await init();
    if (!state.auth) throw new Error("Firebase Auth is not available.");
    const { GoogleAuthProvider, signInWithPopup, linkWithPopup, signInWithCredential } = state.authSdk;
    const provider = new GoogleAuthProvider();
    provider.setCustomParameters({ prompt: "select_account" });
    const user = state.auth.currentUser;
    if (user?.isAnonymous) {
      try {
        await linkWithPopup(user, provider);
      } catch (e) {
        const credential = e?.code === "auth/credential-already-in-use" ? GoogleAuthProvider.credentialFromError(e) : null;
        if (!credential) throw e;
        await signInWithCredential(state.auth, credential);
      }
    } else {
      await signInWithPopup(state.auth, provider);
    }
    return JSON.stringify({ account: describeAccount(), error: null });
  } catch (e) {
    const code = e?.code ?? "";
    const message =
      code === "auth/popup-closed-by-user" || code === "auth/cancelled-popup-request" ? "Sign-in was cancelled."
      : code === "auth/popup-blocked" ? "The browser blocked the sign-in popup. Allow popups for this site and try again."
      : code === "auth/operation-not-allowed" ? "Google sign-in is not enabled for this Firebase project."
      : String(e?.message ?? e);
    return JSON.stringify({ account: describeAccount(), error: message });
  }
}

async function signOut() {
  try {
    await init();
    await state.authSdk.signOut(state.auth);
    await state.authSdk.signInAnonymously(state.auth);
    return JSON.stringify({ account: describeAccount(), error: null });
  } catch (e) {
    return JSON.stringify({ account: describeAccount(), error: String(e?.message ?? e) });
  }
}

// ---- Photos on notes ----
// Bytes cross to Kotlin as base64 text, like everything else here crosses as text.

function toBase64(bytes) {
  let binary = "";
  for (let i = 0; i < bytes.length; i += 0x8000) binary += String.fromCharCode.apply(null, bytes.subarray(i, i + 0x8000));
  return btoa(binary);
}

function fromBase64(text) {
  const binary = atob(text);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
  return bytes;
}

// Opens the browser's file chooser for one image. Resolves to { jpeg } (base64), { cancelled: true }
// or { error }. The photo is redrawn at most `maxEdge` on its long edge and re-encoded as JPEG,
// which leaves its EXIF data (and any location) behind.
function pickPhoto(maxEdge, maxBytes) {
  return new Promise((resolve) => {
    const input = document.createElement("input");
    input.type = "file";
    input.accept = "image/*";
    input.style.display = "none";
    let settled = false;
    const finish = (result) => {
      if (settled) return;
      settled = true;
      input.remove();
      resolve(JSON.stringify(result));
    };
    input.addEventListener("cancel", () => finish({ cancelled: true }));
    input.addEventListener("change", async () => {
      const file = input.files && input.files[0];
      if (!file) return finish({ cancelled: true });
      try {
        const bitmap = await createImageBitmap(file, { imageOrientation: "from-image" });
        const scale = Math.min(1, maxEdge / Math.max(bitmap.width, bitmap.height));
        const canvas = document.createElement("canvas");
        canvas.width = Math.max(1, Math.round(bitmap.width * scale));
        canvas.height = Math.max(1, Math.round(bitmap.height * scale));
        const context = canvas.getContext("2d");
        // JPEG has no transparency; without this a transparent PNG would turn black.
        context.fillStyle = "#ffffff";
        context.fillRect(0, 0, canvas.width, canvas.height);
        context.drawImage(bitmap, 0, 0, canvas.width, canvas.height);
        bitmap.close?.();
        for (const quality of [0.82, 0.7, 0.55, 0.4]) {
          const blob = await new Promise((done) => canvas.toBlob(done, "image/jpeg", quality));
          if (blob && blob.size <= maxBytes) {
            return finish({ jpeg: toBase64(new Uint8Array(await blob.arrayBuffer())) });
          }
        }
        finish({ error: "That photo could not be made small enough." });
      } catch (e) {
        finish({ error: "That photo could not be read." });
      }
    });
    document.body.appendChild(input);
    input.click();
  });
}

// Photos kept in this browser by id (IndexedDB), as base64: the ones waiting to upload and a
// cache of the ones shown.
let mediaDb = null;
function openMediaDb() {
  if (!mediaDb) {
    mediaDb = new Promise((resolve, reject) => {
      const request = indexedDB.open("mellow-media", 1);
      request.onupgradeneeded = () => request.result.createObjectStore("photos");
      request.onsuccess = () => resolve(request.result);
      request.onerror = () => reject(request.error);
    }).catch((e) => {
      mediaDb = null;
      throw e;
    });
  }
  return mediaDb;
}

async function mediaStore(mode, work) {
  const db = await openMediaDb();
  return new Promise((resolve, reject) => {
    const transaction = db.transaction("photos", mode);
    const request = work(transaction.objectStore("photos"));
    transaction.oncomplete = () => resolve(request.result ?? null);
    transaction.onerror = () => reject(transaction.error);
    transaction.onabort = () => reject(transaction.error);
  });
}

// None of these throw: a browser without storage simply keeps no photos.
async function mediaRead(id) {
  try {
    return (await mediaStore("readonly", (store) => store.get(id))) ?? null;
  } catch (e) {
    return null;
  }
}

async function mediaWrite(id, base64) {
  try {
    await mediaStore("readwrite", (store) => store.put(base64, id));
  } catch (e) {
    console.warn("[mellow] Could not keep a photo in this browser", e);
  }
  return "";
}

async function mediaDelete(id) {
  try {
    await mediaStore("readwrite", (store) => store.delete(id));
  } catch (e) {}
  return "";
}

async function mediaClear() {
  try {
    await mediaStore("readwrite", (store) => store.clear());
  } catch (e) {}
  return "";
}

// One request to the sync server with a bearer token and an optional JPEG body (base64). Never
// throws: status 0 means the server was not reached. Only a fetched photo comes back as a body.
async function httpBytes(method, url, bearer, bodyBase64) {
  try {
    const headers = { Authorization: `Bearer ${bearer}` };
    const options = { method, headers };
    if (bodyBase64) {
      headers["Content-Type"] = "image/jpeg";
      options.body = fromBase64(bodyBase64);
    }
    const response = await fetch(url, options);
    const photo = method === "GET" && response.ok ? toBase64(new Uint8Array(await response.arrayBuffer())) : null;
    return JSON.stringify({ status: response.status, body: photo });
  } catch (e) {
    return JSON.stringify({ status: 0, body: null });
  }
}

window.mellowBridge = {
  generate, status, idToken, httpPost, account, signInWithGoogle, signOut,
  pickPhoto, mediaRead, mediaWrite, mediaDelete, mediaClear, httpBytes,
};
