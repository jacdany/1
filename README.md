# 🎥 CamCast — Phone → Phone Live

Stream one phone's **front/back camera + microphone + screen** live to another phone.
No app store, no paid server — a single self-hosted HTML page + an optional Android APK.

> ⚠️ **Use only on phones you own, with everyone's knowledge.**
> Covertly watching someone else's camera/mic/screen is a crime in most countries.
> This project deliberately has **no stealth features**: Android/iOS always show
> camera & mic indicators, the APK shows a persistent notification during screen
> sharing, and the web page shows an "ON AIR" badge.

---

## 🌐 Live web page (free & permanent hosting)

**Primary link (short Vercel URL — renders as a real webpage — tested):**

```
https://camcast.vercel.app
```

> Hosted on Vercel (project `camcast`, served from this repo's `web/` folder).
> `https://camcast-web.vercel.app` is the same deployment under the old project
> name. Branch *preview* URLs sit behind team SSO; the production URL above is
> public.

**Mirror (SHA-pinned fallback):**

```
https://htmlpreview.github.io/?https://raw.githubusercontent.com/jacdany/1/291aaa333edf39b863a3a0998e92cb3424fd0a70/web/index.html
```

> Why not jsDelivr? jsDelivr deliberately serves `.html` files as `text/plain`
> (their security policy), so browsers show source code instead of the page.
> `htmlpreview.github.io` renders the same file as a normal page.

**Direct APK download (no login needed):**

```
https://github.com/jacdany/1/releases/download/v1.0/CamCast-v1.0.apk
```

The dashboard’s **📱 Download the Android APK** button opens a download page
(version, install steps) whose button serves this same link.
Every CI build re-updates the `v1.0` release asset, so the link always serves the
latest APK.

- Single file: [`web/index.html`](web/index.html) — everything (UI, WebRTC, MQTT
  client) is inlined; no build step needed to host it.
- **Vercel** deploys this repo (project `camcast`, root `web/`). Production
  (`camcast.vercel.app`) is public; branch previews require team SSO login.
  Pushes only create previews — after changing `web/index.html`, promote a
  production deployment so the short link picks up the new build.

### Hosting it yourself (any of these, all free)

| Service | How |
|---|---|
| **GitHub Pages** | Settings → Pages → deploy from branch, folder `/web` |
| **Vercel / Netlify / Cloudflare Pages** | Drag & drop the `web/` folder |
| **Any web server** | Copy `index.html` into any web root (needs HTTPS for camera access) |

### How to use the web page

1. **Sharing phone (the APK *or* this page):** tap **Front & Back Cam · Mic ·
   Screen Share** → **START** → allow camera + mic.
2. **Watching phone:** open `https://camcast.vercel.app` and sign in at the
   login screen (username `admin`). **No room codes anywhere.** The APK
   download button sits right below the login form.
3. The **dashboard** then offers three options, all fetched live from the APK
   phone: **Camera Viewer** (live video), **Mic Access** (live microphone with
   a level meter) and **File Explorer** (browse the phone's photos, videos and
   recordings — in-page preview + save for media files up to 15 MB; the phone
   asks for media access the first time, and it must be casting). The
   dashboard's **📸 Take Screenshot** makes the APK phone capture its own
   camera view — the PNG appears on the page (with a save link) and is also
   written to the phone's `Pictures/CamCast` gallery. The
   **top-right pill** shows the phone's live **date, time and device id**
   (real IMEI on Android 8-9; Android 10+ blocks IMEI for regular apps, so it
   falls back to the stable Android device id) refreshed every 5 seconds.
4. Controls while sharing: 🔄 flip camera · 🎤 mute mic · 🖥 share screen ·
   ⏺ record · ⏹ stop.
5. Controls while watching: 🔊 sound · 📸 screenshot (PNG of the live video) ·
   ⏺ record (.webm) · ⛶ fullscreen · ⏻ leave.

The **APK is cast-only** (its viewer and file-explorer buttons were removed);
the webpage both broadcasts and watches.

Works in Chrome/Edge on Android, Windows, macOS, Linux. (iPhone browsers cannot
capture the screen; camera + mic work.)

---

## 📱 Android APK

Native Kotlin app in [`android/`](android/) — same protocol as the web page, so
**any mix works** (APK ↔ web, APK ↔ APK, web ↔ web).

Features (cast-only): front/back camera flip, microphone mute, screen capture
(MediaProjection + foreground-service notification), ⏺ call audio recording
(WAV → `Music/CamCast`), one open room (no codes), wake-lock while broadcasting, interop
with the web viewer, and a first-open guided permission setup (camera,
microphone, notifications).

### Install

**Fastest:** open the direct link above (or the button on the web page) on your
phone → download `CamCast-v1.0.apk` → open it → allow *"Install unknown apps"*.

The APK is also built automatically by GitHub Actions on every push:

1. Open **Actions → Build APK** on this repo:
   `https://github.com/jacdany/1/actions/workflows/build-apk.yml`
2. Download the **CamCast-debug-apk** artifact from the latest green run.

### Permissions used (all user-confirmed at runtime)

- `CAMERA`, `RECORD_AUDIO` — asked when you tap START
- `READ_MEDIA_*` / `READ_EXTERNAL_STORAGE` — asked only the first time the
  web **File Explorer** lists files from the phone
- Screen capture — Android's own consent dialog, plus a persistent
  foreground-service notification while sharing (required by Android 14+)
- Nothing runs in the background and there is no auto-start

---

## ⚙️ How it works

```
Phone A (caster)  ──┐
                    │  WebRTC (P2P, DTLS-SRTP encrypted media)
Phone B (viewer)  ──┘
        ▲
        │  signaling only: one open room + SDP offers/answers
   MQTT over WSS (public brokers: EMQX / Mosquitto / HiveMQ,
   tried in order; only tiny JSON messages travel through them)
```

- Media is **peer-to-peer** — video never touches a server.
- **No room codes:** every device joins one open room, so while you are
  casting **anyone who opens the page can watch** — tap ⏹ STOP when you are done.
- The login screen stores only a **salted PBKDF2-SHA256 hash** (600,000
  iterations) of the credentials — the page's source code contains no
  recoverable username or password, only the hash to verify against. It is
  still a client-side gate (guesses run in the visitor's browser), not a
  server-side authentication system.
- Non-trickle ICE: the full SDP (with all candidates) travels in one message.
- The APK reports its permission state to the page (`{t:"perms"}` every 3 s), so
  the webpage shows a live "📱 APK phone" permission panel (camera / mic /
  notifications / screen share).

### Self-host the signaling (more private / more reliable)

Run your own broker in 10 seconds:

```bash
docker run -d --name mosquitto -p 8084:8084 \
  -v $PWD/mosquitto.conf:/mosquitto/config/mosquitto.conf eclipse-mosquitto
# mosquitto.conf needs: listener 8084 / protocol websockets / allow_anonymous true
```

Then add your broker to the top of the `BROKERS` list in
[`web/src/app.js`](web/src/app.js) (rebuild: `node tools/build-web.mjs`) and to
`brokers` in
[`android/.../MqttSignal.kt`](android/app/src/main/java/com/camcast/app/MqttSignal.kt).

---

## 🗂 Repo layout

```
web/index.html              ← the whole web app (single file, self-contained)
web/src/                    ← sources used by tools/build-web.mjs
tools/build-web.mjs         ← rebuilds web/index.html (mqtt.js + app inlined)
android/                    ← Android Studio project (Kotlin, minSdk 24)
.github/workflows/build-apk.yml  ← CI: builds the debug APK on every push
```

### Rebuild the web file

```bash
npm install
node tools/build-web.mjs    # writes web/index.html
```

---

## 📜 Legal

For personal use on your own devices only. The authors assume no liability for
misuse. Check your local laws before deploying — many jurisdictions require
explicit consent from everyone being recorded.
