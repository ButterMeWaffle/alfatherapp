<p align="center">
  <img src="docs/readme/banner.png" alt="AllFather: your Hermes agent on Android" width="100%">
</p>

<p align="center">
  <a href="https://github.com/JusticeFist/alfatherapp/releases/latest"><img alt="Latest release" src="https://img.shields.io/github/v/release/JusticeFist/alfatherapp?style=flat-square&color=111111&labelColor=2a2a2a"></a>
  <img alt="Android 10+" src="https://img.shields.io/badge/Android-10%2B-111111?style=flat-square&labelColor=2a2a2a&logo=android&logoColor=white">
  <img alt="Wear OS" src="https://img.shields.io/badge/Wear%20OS-companion-111111?style=flat-square&labelColor=2a2a2a&logo=wearos&logoColor=white">
  <img alt="Kotlin and Jetpack Compose" src="https://img.shields.io/badge/Kotlin-Jetpack%20Compose-111111?style=flat-square&labelColor=2a2a2a&logo=kotlin&logoColor=white">
  <a href="LICENSE"><img alt="MIT license" src="https://img.shields.io/badge/license-MIT-111111?style=flat-square&labelColor=2a2a2a"></a>
</p>

<p align="center">
  A native Android client for <a href="https://github.com/NousResearch/hermes-agent">Hermes Agent</a>, with a Wear OS companion.<br>
  It signs in to <b>your own</b> Hermes dashboard and puts your agent on your phone.
</p>

<p align="center">
  <a href="https://github.com/JusticeFist/alfatherapp/releases/latest"><b>Download the APK</b></a> ·
  <a href="#what-you-need">What you need</a> ·
  <a href="#build">Build</a> ·
  <a href="#español">Español</a>
</p>

<p align="center">
  <img src="docs/readme/screens.png" alt="Chat, approvals, chats list, tasks, Pulse and artifacts screens" width="100%">
</p>

## Features

| | |
|---|---|
| **Chat** | Streaming replies with Markdown, code, LaTeX, Mermaid, images and files. Model and reasoning picker; queue, steer or interrupt a running turn; reactions, read aloud, quote, fork. |
| **Approvals** | Approve or deny your agent's commands right in the chat, or from the notification. |
| **Chats, Projects, Artifacts** | Pins, archive, sources and search; every file, page and link your agent made, in one place. |
| **Tasks** | The Kanban board and scheduled (cron) jobs, with each run's result. |
| **Bots** | Profiles and group rooms; helper profiles your agent can consult ("Ask your helpers"). |
| **Pulse** | Your agent's proactive cards: what it noticed on its own, rated by you. |
| **Voice** | Dictation, read aloud, Gemini Live calls and a wake phrase. |
| **Assistant** | Hold the power button. Phone control through an accessibility service asks before sending, paying or deleting, and never touches passwords, banking or password-manager apps. |
| **Notifications** | FCM, end-to-end encrypted: replies, approvals, calls and live progress. Needs your own build with a Firebase project: the release APK has no push ([how](#push-notifications-optional)). |
| **Sharing** | Opt-in and end-to-end encrypted: calendar, phone state, location, Health Connect. |
| **Wear OS** | Ask by voice and hear the answer; tile and complication. |
| **Android Auto** | Browse chats, send messages, read replies and start a Gemini Live voice dialogue. |
| **Everywhere** | Share target, launcher shortcuts, home-screen widget, Quick Settings tile. English and Spanish UI; partial German translation with English fallback. |

## Install
Download `AllFather.apk` (and `AllFatherWatch.apk` for the watch) from the
[latest release](https://github.com/JusticeFist/alfatherapp/releases/latest) and open it on your phone. Android asks
once to allow installs from your browser or file manager. The phone and watch APKs share one signing key, so take
both from the same release.

Coming from 1.0 or 1.1? Since 1.1.1 releases are signed with a dedicated release key, and Android won't update an
app across keys: uninstall the old version first (phone and watch), then install the new one and sign in again.

The release APK has no push notifications: they need your own build with your own Firebase project
([Push notifications](#push-notifications-optional)). Everything else works without them.

## What you need
- A Hermes host running the web dashboard (`hermes dashboard`, port 9119 by default) that your phone can reach
  (LAN, Tailscale, or a tunnel; Cloudflare Access service tokens are supported).
- The host plugin `conduit_push` (notifications, calls, Pulse, sharing, artifacts…):
  ```bash
  hermes plugins install kaishi00/hermes-conduit-notifier --enable
  ```
  then restart the dashboard. The app can update it later from Settings.
- Android 10 (API 29) or newer. Wear OS watch optional.

## Assistant and Gemini entry points
On supported devices, App Actions can open a new chat, request a Gemini Live conversation, or prepare a task in the
default profile. External voice requests require in-app confirmation before the microphone starts. The Send task
shortcut opens the same composer. Requests wait for sign-in and unlock; task text is an editable draft and is sent
only after you confirm Send. Availability depends on the Assistant or Gemini provider, locale, and Play registration.

The public `allfather://assistant/` links accept `new-chat`, `conversation`, or `task?text=...&recipient=Hermes`.
Task text is limited to 8,000 characters; invalid parameters are rejected. Links cannot select a dashboard or
authenticate the caller.

## Build
JDK 17 or newer and the Android SDK (`ANDROID_HOME`, or `sdk.dir` in `local.properties`).
Alternatively, reopen the repository in its Dev Container with VS Code or GitHub Codespaces; it provides JDK 21 and
Android SDK 37.
```bash
./gradlew testDebugUnitTest :app:assembleRelease :wear:assembleRelease
```
APKs land in `app/build/outputs/apk/release/` and `wear/build/outputs/apk/release/`. Release builds are signed
with your debug key, or with your own key if a `keystore.properties` at the repo root sets `storeFile`,
`storePassword`, `keyAlias` and `keyPassword` (it's gitignored). Install the phone and watch APKs from the same
machine (they must share the signing key).
```bash
adb install -r app/build/outputs/apk/release/app-release.apk
```
Then open the app, enter your dashboard address, username and password (or tap "Ask Hermes" for a prompt that
makes Hermes set it up and send you a sign-in link).

## Developing and contributing

See [CONTRIBUTING.md](CONTRIBUTING.md) for build notes and library gotchas.

### Android Auto simulator controller

The repository's Copilot **Android Auto** canvas controls the Desktop Head Unit (DHU) from a side panel.
It checks the USB connection, starts and stops the simulator, and sends live debugging commands.

![Android Auto controller canvas showing connection status, display settings and live debugging controls](docs/readme/android-auto-controller.png)

*Screenshot of the controller; the device identifier is hidden.*

Install the DHU through Android Studio's SDK Manager, enable USB debugging and Android Auto developer mode,
and start the head unit server on the phone. Connect exactly one authorized phone, then ask Copilot to open
the Android Auto canvas. The controller requires `adb` on `PATH`; the DHU opens in a separate window.
Stopping affects only the simulator started by the canvas and leaves its ADB port forward in place.

Before starting, choose a 480p, 720p, 1080p or cropped wide-screen preset, display density and touch/rotary
input. Optional windows show the instrument cluster or media playback. Display changes require a restart;
density affects the simulated display and window size, not an independent zoom.

While running, the controller offers navigation, day/night, focus and microphone commands.
**Driving restrictions** requests driving (ON) or parking (OFF) in the DHU only. The label records the last
request, **not a confirmed vehicle state**. The generated configuration enables driving-status, speed,
gear and parking-brake sensors: OFF requests zero speed, park gear and an engaged parking brake; ON requests
drive gear and 10 m/s. The phone and car host determine the actual effect; this does not bypass real driving
restrictions.

## Push notifications (optional)
Without this the app works, just without notifications.
1. Create a Firebase project, add an Android app with package `app.allfather`, download `google-services.json`
   into `app/`, and rebuild.
2. In Firebase: Project settings > Service accounts > Generate new private key.
3. Run the relay on your Hermes host (Docker, Node 22): see [`relay/`](relay/README.md).
4. In the app: Settings > Notifications (the relay URL defaults to `http://<dashboard host>:8787`).

## Android Auto

![Android Auto overview with action buttons and blurred session titles](docs/readme/android-auto.png)

*Desktop Head Unit screenshot; session titles are blurred for privacy.*

Open AllFather in Android Auto to browse conversations, send a new message, read or reply by voice, and
view active chat subagents and voice-dialogue jobs. Each visible question and answer is shown separately from
other exchanges, newest first, and the host reads only the selected answer. Older exchanges are available through
**Older messages**; the car host limits the number of entries per page. Open conversations update when replies
arrive; when browsing older messages, **New answer** returns to the latest page. System notices, reasoning-only
blocks, tool calls/results, hidden rows and internal worker chats are excluded. **Full answer** opens the selected
answer in a parked-only template; Android Auto enforces the driving restriction. Answers over 32,768 UTF-16 code
units are shown as an excerpt with a prompt to open the full answer on the phone. The stored chat is unchanged.
Message input uses the host's input UI and an explicit send confirmation.

On Car App API 8 and newer, home actions use outlined button icons above the conversations section. Their fills
and glyphs follow the app's selected appearance theme. Supported action buttons use the same surface color, and
theme changes update the car UI without reconnecting. Page/list backgrounds, standard controls and day/night
styling remain host-controlled; the host may override requested colors for contrast. Section-heading typography
and spacing are controlled by the car host. The conversations heading uses thin line and diamond characters as a
visual separator, not an extra list row. API 7 uses header actions and a separate actions section.

The background action counts and lists running/waiting sessions, active subagents and dialogue jobs already known
to the app. A dialogue job represented by an active session is counted only once. Conversation actions appear in
the header, while the car host retains its read-aloud and reply controls. The home header shows when a car dialogue
is starting or active and offers an end-dialogue action.

**Start dialogue** uses the phone app's existing Gemini Live configuration and Hermes job bridge, with the car
microphone and assistant audio rather than phone-call/SCO routing. Media pauses during the dialogue; navigation
or other transient audio focus interrupts microphone capture and dialogue playback, which resume when focus
returns. During car speech playback, microphone audio is not forwarded; it resumes after playback and a short
echo tail. Speaking over an answer does not interrupt it. Normal microphone closure ends the dialogue and returns
to the overview without a retry screen. Dismissing the host's microphone UI immediately stops queued and buffered
car speech, even during a reply. Phone and watch audio behavior is unchanged.

The phone must be signed in and AllFather unlocked; its app screen does not need to stay open. The car session
publishes state changes independently of the phone's Compose UI. Microphone permission is requested through
Android Auto. Existing phone/watch calls are not taken over, and disconnecting the car ends its dialogue.
External Assistant voice requests require confirmation before starting the microphone, including when forwarded
to a connected car. Audio chunks over 1 MiB or a queued audio buffer over 4 MiB stop the dialogue with an error.

The templated UI requires Car App API 7 or newer. Google currently permits templated messaging apps only in
internal or closed Play testing tracks. Car notifications are not included. Test audio focus and routing with an
Android Auto head unit or the
[Desktop Head Unit](https://developer.android.com/training/cars/testing/dhu).

## Host skills (recommended)
Copy the folders in [`host/skills/`](host/skills) into `~/.hermes/skills/` on your Hermes host:
- `allfather-app`: tells your agent how the app shows its replies and what the phone shares.
- `android-phone-control`: how to drive the phone with the app's `actions` block.
- `helper-team`: how to set up and consult helper profiles.

## Host tuning (optional)
[`host/TUNING.md`](host/TUNING.md): a patch that fixes context compression with Anthropic OAuth (the Pulse chat
otherwise re-sends its whole history every turn), cheaper auxiliary models, and memory limits so a small host
doesn't freeze.

## Docs
- [`docs/protocol.md`](docs/protocol.md): the dashboard protocol the app speaks (REST + JSON-RPC WebSocket).
- [`docs/design-allfather.md`](docs/design-allfather.md): the design system.
- [`CONTRIBUTING.md`](CONTRIBUTING.md): build notes and library gotchas.

## Credits
- AllFather started as an Android port of [Conduit](https://github.com/kaishi00/hermes-conduit), kaishi00's iOS client for
  Hermes Agent (MIT), and uses its host plugin and relay protocol.
- Fonts: [Geist](https://vercel.com/font) (SIL OFL). Icons: [Lucide](https://lucide.dev) (ISC).
- Bundled: [KaTeX](https://katex.org) and [Mermaid](https://mermaid.js.org) (MIT).
- Phone-control ideas from [buddy-android](https://github.com/ghorbelhamdi/buddy-android) (Apache-2.0).
- Licenses ship inside the app under `assets/licenses/` and `assets/web/`.

## License
[MIT](LICENSE).

---

## Español

AllFather es un cliente nativo de Android (y Wear OS) para [Hermes Agent](https://github.com/NousResearch/hermes-agent):
se conecta a tu propio dashboard de Hermes y trae a tu agente al teléfono, con chat, voz, notificaciones, tareas,
bots y un asistente en el botón de encendido. La interfaz está en inglés y español (sigue el idioma del teléfono).

**Instalar:** descarga `AllFather.apk` (y `AllFatherWatch.apk` para el reloj) de la
[última versión](https://github.com/JusticeFist/alfatherapp/releases/latest) y ábrelo en el teléfono.
Si vienes de la 1.0 o la 1.1, desinstala primero la versión vieja (teléfono y reloj): desde la 1.1.1 las
versiones se firman con otra clave y Android no actualiza entre claves distintas. El APK publicado no trae
notificaciones push: hacen falta tu propia compilación y tu proyecto de Firebase (abajo).

**Necesitas** un host de Hermes con el dashboard (`hermes dashboard`, puerto 9119) accesible desde el teléfono, y
el plugin del host:
```bash
hermes plugins install kaishi00/hermes-conduit-notifier --enable
```

**Compilar** (JDK 17+ y Android SDK):
```bash
./gradlew testDebugUnitTest :app:assembleRelease :wear:assembleRelease
```

**Notificaciones (opcional):** crea un proyecto de Firebase con el paquete `app.allfather`, pon
`google-services.json` en `app/`, recompila y levanta el relay de [`relay/`](relay/README.md) en tu host.

**Skills del host:** copia las carpetas de [`host/skills/`](host/skills) a `~/.hermes/skills/`.

**Créditos:** AllFather nació como port a Android de [Conduit](https://github.com/kaishi00/hermes-conduit), el cliente
de iOS de kaishi00 para Hermes Agent (MIT), y usa su plugin del host y el protocolo de su relay.

**Ajustes del host (opcional):** [`host/TUNING.md`](host/TUNING.md) trae un parche que arregla la compresión de
contexto con OAuth de Anthropic (sin él, el chat de Pulse reenvía todo su historial en cada turno), modelos
auxiliares más baratos y límites de memoria para que un host pequeño no se congele.
