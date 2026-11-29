# VolumeMouse

VolumeMouse turns an Android phone's physical volume buttons into mouse clicks on a paired computer. The phone and PC each make an outbound secure WebSocket connection to a small relay; neither device needs an inbound port, static IP, or router changes.

```text
Android phone -- WSS --> Relay <-- WSS -- PC client
```

The relay does not control a computer itself: it authenticates each device with a shared random 256-bit secret and forwards only validated click messages from the phone to the PC with the same secret.

## Project layout

- `android/` — Kotlin, Jetpack Compose, Android 8.0+ app and accessibility/foreground services.
- `relay/` — Node.js WebSocket relay, tests, Dockerfile, and Nginx example.
- `pc/` — Python desktop client and Python dependencies.
- `render.yaml` — Render Blueprint for a Docker-based relay deployment.

## 1. Deploy the relay

### Render (Docker, easiest)

1. Push this project to a private or public Git repository.
2. In Render, create a new **Blueprint** from that repository and select the root `render.yaml`.
3. Deploy the `volumouse-relay` web service. Render terminates TLS and supplies HTTPS WebSocket upgrades to the container.
4. Wait for the service to become healthy. Verify `https://YOUR-SERVICE.onrender.com/health` returns `{"status":"ok"}`.
5. Use `wss://YOUR-SERVICE.onrender.com` as the relay URL in both clients.

Free instances may sleep when idle. The first connection after sleep can take tens of seconds or fail once while the clients reconnect. A paid always-on instance reduces that delay.

### Railway or another Docker host

Build from the repository root so the Docker context includes the relay:

```sh
docker build -f relay/Dockerfile -t volumouse-relay .
```

Deploy the image as a web service, set `NODE_ENV=production`, expose the platform-provided `PORT`, and enable the provider's TLS/WebSocket proxy. Set the health check path to `/health`. The service must not be directly reachable over plain HTTP in production.

### VPS with Nginx and Let's Encrypt

1. Install Node.js 20+, Nginx, and Certbot. Point a DNS name (for example `relay.example.com`) at the VPS.
2. Deploy the project under `/opt/volumouse`, create an unprivileged `volumouse` system account, then install Node dependencies. For example:

   ```sh
   sudo useradd --system --no-create-home --shell /usr/sbin/nologin volumouse
   cd /opt/volumouse/relay
   sudo npm install --omit=dev
   ```

3. Save a temporary HTTP-only Nginx server block as `/etc/nginx/sites-available/volumouse`, enable it, and reload Nginx. Use `relay.example.com` as its `server_name`, for example:

   ```nginx
   server {
       listen 80;
       server_name relay.example.com;
       location / { return 200 "ready"; }
   }
   ```

   Enable and reload it, then obtain the certificate:

   ```sh
   sudo ln -s /etc/nginx/sites-available/volumouse /etc/nginx/sites-enabled/volumouse
   sudo nginx -t
   sudo systemctl reload nginx
   sudo certbot --nginx -d relay.example.com
   ```

4. Replace that same Nginx file with `relay/nginx-volumouse.conf`, update the hostname, then validate and reload Nginx (do not add a duplicate virtual host):

   ```sh
   sudo nginx -t
   sudo systemctl reload nginx
   ```

5. Install `relay/volumouse-relay.service` as `/etc/systemd/system/volumouse-relay.service`, then start it:

   ```sh
   sudo systemctl daemon-reload
   sudo systemctl enable --now volumouse-relay
   ```

   The unit binds Node to `127.0.0.1`; the example Nginx configuration supplies `X-Forwarded-Proto: https`. Do not expose the unencrypted Node listener to the internet.
6. Verify `https://relay.example.com/health`, then use `wss://relay.example.com` in the clients.

Keep the relay updated and use a host with a trusted TLS certificate. The relay holds active pairing secrets in memory only and does not persist or log them.

## 2. Build and configure the Android app

1. Install Android Studio with JDK 17 and Android SDK Platform 36. The project uses Android Gradle Plugin 8.10.1 (Gradle 8.11.1).
2. Open the `android/` directory in Android Studio, allow Gradle sync, then choose **Build > Build Bundle(s) / APK(s) > Build APK(s)**. For a command-line build, install Gradle 8.11.1 and run `gradle -p android assembleDebug`. The APK is under `android/app/build/outputs/apk/debug/`.
3. Install the APK on an Android 8.0+ phone. You can use Android Studio's device installer or:

   ```sh
   adb install -r android/app/build/outputs/apk/debug/app-debug.apk
   ```

4. Run the PC client first (next section). On the phone, enter the deployed `wss://` relay URL and paste the 43-character pairing secret printed by the PC. The terminal QR contains the same relay URL and secret for future scanner support; the current Android app pairs by pasting the secret.
5. Tap **Connect** and grant notification permission when prompted. Open **Accessibility Settings**, enable **VolumeMouse button capture**, and accept Android's system confirmation.
6. Tap **Battery optimization settings** and allow unrestricted/background use if Android or the phone manufacturer is stopping the service.
7. Leave **Capture volume buttons** off until you want to use the feature. When enabled, volume keys are consumed only while the relay connection is up. Disconnect or turn capture off to restore normal volume behavior.
8. Use **Button remapping** to select left, right, middle, or disabled for each key. Short presses send clicks immediately; a held press (500 ms or longer) sends a double-click of that mapped button. Two quick short presses send two clicks, which the computer treats as a double-click when they fall within its configured double-click interval.

The accessibility service requires the screen to be awake on some Android versions/devices. Android, lock-screen policy, and OEM power management can prevent accessibility key events while the screen is off; test this on the target phone rather than relying on screen-off operation.

## 3. Run and pair the PC client

Requires Python 3.9+ and a desktop session with mouse control enabled.

Windows PowerShell:

```powershell
cd pc
py -m venv .venv
.\.venv\Scripts\Activate.ps1
python -m pip install -r requirements.txt
python .\volumouse.py --relay wss://YOUR-SERVICE.onrender.com
```

The first run creates `~/.volumouse/config.json`, generates a cryptographically random 256-bit pairing secret, prints it, and renders a terminal QR code. Copy the secret into the Android app. Later runs reuse the same secret without printing it again. To invalidate the old pair and generate another, stop the client and run:

```powershell
python .\volumouse.py --relay wss://YOUR-SERVICE.onrender.com --regenerate-pairing
```

The client uses PyAutoGUI's failsafe: if the pointer is at the upper-left corner when a mouse action is attempted, the client exits. Press **Ctrl+C** to exit immediately. Run it as your normal logged-in user, not as administrator.

The pairing file is stored in your home directory and is restricted to the current user on Unix-like systems. On Windows, protect your Windows account and home directory; do not copy this file to an untrusted machine.

For approval on the PC whenever a phone connects, use `--confirm-pairing`; the phone is not allowed to control the mouse until you answer yes locally. Use a private, trusted terminal because the printed secret grants access to the paired desktop.

### Start the client at login

- **Windows:** In Task Scheduler, create a task triggered at your logon, set the action to the full path of `.venv\Scripts\python.exe`, and pass the full path to `volumouse.py` and `--relay wss://...` as arguments. Set the task's working directory to the `pc` folder and choose **Run only when user is logged on** (GUI mouse automation needs the interactive desktop). Alternatively, put a shortcut to a `.bat` launcher in `shell:startup`.
- **macOS:** Grant the terminal/Python app Accessibility permission in **System Settings > Privacy & Security > Accessibility**. Use a LaunchAgent only for a logged-in GUI session; do not run it as a headless daemon.
- **Linux:** Run it in the active graphical session. PyAutoGUI typically works with X11. Wayland compositors may deny global mouse control; use an X11 session or a compositor-supported input API. Do not grant broader input permissions than required.

## Test from mobile data

1. Confirm the PC says it is connected to the relay.
2. Connect the phone while it is on Wi-Fi; the app should show **Connected · PC online**.
3. Turn on volume capture and press a volume button. Confirm the pointer clicks at its current position.
4. Turn off Wi-Fi on the phone and use mobile data. The app should reconnect if needed and show the PC online; click again.
5. For latency, watch the app's displayed round-trip time to the relay. The application heartbeat updates roughly every 15 seconds. Actual click delay also depends on mobile radio, relay region, OS scheduling, and the PC; under 150 ms is a target, not a guarantee.

## Troubleshooting

- **Connection drops / phone changes networks:** Keep the foreground notification visible, allow background data, disable battery optimization for VolumeMouse, and check that the relay's TLS certificate is valid. Both clients reconnect with exponential backoff; the phone also sends application heartbeats and OkHttp WebSocket pings.
- **PC shown offline:** Check that the PC client is running with the same relay URL and secret, and that no second PC is already connected with that secret. Regenerate pairing on the PC and update the phone if the secret was exposed.
- **Battery optimization kills the connection:** Allow unrestricted battery use for the app. Some manufacturers have separate autostart/background execution settings; enable those too. Android may still stop a service under extreme memory pressure.
- **Buttons change phone volume:** Enable the VolumeMouse accessibility service and turn on capture. Check the app says **Connected**; capture intentionally restores phone volume whenever disconnected.
- **Nothing happens on PC:** Make sure the cursor is not parked at PyAutoGUI's upper-left failsafe corner. Check the terminal for permission or desktop-session errors and confirm the PC pairing approval if `--confirm-pairing` is enabled.
- **Windows antivirus/firewall alert:** PyAutoGUI simulates a local mouse action, which security products sometimes flag. Install dependencies from PyPI, inspect the source, and allow only the Python executable you installed if you trust this project; do not disable system protection globally.
- **macOS permission prompt:** Grant Accessibility access to the actual Python/Terminal application that launches the client, then restart it.
- **Linux/Wayland:** Global input injection can be unsupported by the compositor. Try X11; consult the desktop environment's trusted remote-input support rather than weakening system security.
- **Free relay cold start:** Free hosting may suspend idle services, delaying the first connection. Wait for the health check to pass; clients retry automatically. An always-on service avoids most cold starts.

## Security and safety

- Remote mouse clicks can submit, delete, purchase, or otherwise act on anything open on the PC. Pair only devices you control; do not share the secret or use the tool on an unattended/shared computer.
- Pairing uses a random 256-bit bearer secret, not a guessable six-digit code. Keep it private and rotate it with `--regenerate-pairing` if compromised.
- Both clients require `wss://`; the relay rejects non-TLS WebSocket upgrades in production. TLS encrypts traffic in transit but does not protect a secret copied from the terminal, compromised endpoints, or a malicious relay host.
- The relay accepts a phone and a PC per secret, limits each connection to 20 messages/second, validates click message schemas, and forwards phone click commands only to its matching PC. It does not expose a remote shell or accept PC-to-phone commands.
- **Phone kill switch:** turn off **Capture volume buttons**, tap **Disconnect**, or disable the accessibility service in Android settings. The persistent notification also has a Disconnect action.
- **PC kill switch:** press Ctrl+C immediately, or move the pointer to the upper-left corner so the next attempted action triggers PyAutoGUI's failsafe. Stop the scheduled task to prevent relaunching.
- Optional `--confirm-pairing` requires a local yes/no response on the PC before newly connected phone commands are honored.
- The app requests Android Accessibility access solely to filter volume keys. Google Play limits AccessibilityService API use and may reject apps using it for remote-control behavior. This project is intended for personal sideloaded use; review current Play policy before any distribution.

## Protocol and limits

Each connection first sends `{"type":"auth","role":"phone|pc","token":"<43-char secret>"}`. The relay replies with `authenticated`; it accepts clicks only from the phone and heartbeats from either supported transport. It never fans a message out to other pairing rooms. The Android app's explicit click message is `{"action":"left_click","ts":1234567890}`; double-click messages include the mapped button. The relay's `/health` endpoint is for hosting checks. The room table is in-memory, so run one relay instance; horizontal scaling requires shared room state or connection affinity not included here.

No inbound connection to either endpoint is needed. Internet access to the relay is required. Network outages, provider restarts, disabled accessibility, screen-off restrictions, and desktop permission prompts can prevent immediate clicks.
