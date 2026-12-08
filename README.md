# Applebush Portfolio (Ghostfolio for Android)

A native Android client for the self-hosted Ghostfolio on `.51` (`http://192.168.5.51:3333`).
Shows the portfolio on the phone, as a home-screen widget, and in a full-screen display mode for a tablet.

- **Today:** total value, today's change, and today's top movers ranked by dollar impact (the same layout as the Turing desk screen).
- **Performance:** 1D / WTD / MTD / YTD / 1Y / 5Y / Max chart with net performance for the range.
- **Holdings:** every holding by value or by today's move, with allocation %. Mutual funds show "prices at close" until they price.
- **Dividends:** dividends received this year, over the last 12 months, 5 years or all time, with a bar per month or year (tap a bar for its amount). Shows the 12-month income run rate, the monthly average and the yield on today's value, which holdings paid and how much, and every payment with its account. Tap a holding to open it.
- **Dividend estimates (optional):** add a free Alpha Vantage API key in Settings and the Dividends tab estimates the next 12 months from each holding's per-share dividend history and the shares you hold today: expected income, a month-by-month projection, dividends declared but not yet paid, and each holding's frequency, yield and 5-year dividend growth. Each holding is looked up about once a week and at most 20 a day (the free key allows 25). Only ticker symbols go to Alpha Vantage; the key and the cached results are encrypted on the phone.
- **Buy/Sell:** individual stocks whose Lynch PEG (forward P/E ÷ (earnings growth % + dividend yield %)) is under 1.0 (Buy) or over 2.0 (Sell), the same rule and thresholds as the Ghostfolio Home Assistant integration. Fairly valued holdings are left out; funds and ETFs aren't rated. Data comes from Yahoo Finance's unofficial API once a day (only ticker symbols are sent), along with Yahoo's analyst consensus and target price. When Yahoo changes its API, the tab keeps the last good results and says so. Each stock's detail page has the full analysis too: verdict, a PEG scale, every input, Yahoo's analyst consensus and target, and the share prices at which it would turn Buy or Sell. Every holding's page, funds and ETFs included, also shows its 52-week range from Yahoo: high, low, how far today's price is from each, and where it sits in the range.
- **Per-account dividends and returns:** the Accounts tab shows each account's dividends over the last 12 months; an account's screen adds gain since the start, time-weighted return, simple gain on cost, and dividends (12 months and all time).
- **Time-weighted return:** the Performance tab shows Ghostfolio's time-weighted return (return on average investment) next to the gain, plus simple gain on cost for Max, with a note on which to trust once withdrawals start.
- **Prices-delayed warnings:** while the market is open the app asks Ghostfolio whether each price source is healthy (the same check the HA integration makes), and also flags a session where nothing has moved 45 minutes after the open. Today, Holdings, the widget and display mode then say prices are delayed instead of showing a misleading flat day.
- **Accounts:** each account's value and share of the total (Chris's and Debbie's accounts).
- **Widget:** total, today's change and as many movers as the widget size allows. Tap to open the app; the ↻ icon refreshes now.
- **Display mode:** always-on, full-screen, polls every 2 minutes while the market is open (10 min pre/after hours, 30 min otherwise) and right away at the 9:30 open. The total turns amber if data is stale. Dims 8 pm–6 am. Long-press to open the app.

Android 7.0+ (minSdk 24). Kotlin, Jetpack Compose, Material 3, Glance (widget), WorkManager, OkHttp, kotlinx.serialization.

It uses the same Ghostfolio API calls as the HA-Ghostfolio-Card and `applebush_portfolio.py`:
`POST /api/v1/auth/anonymous`, `GET /api/v2/portfolio/performance?range=…`, `GET /api/v1/portfolio/holdings?range=1d`, `GET /api/v1/account`. The Dividends tab adds `GET /api/v1/portfolio/dividends?groupBy=month|year&range=…` (the numbers behind Ghostfolio's own Dividends chart) and `GET /api/v1/order` (the activity list, filtered to Dividend activities).

---

## Security notes (read once)

**The Ghostfolio security token is a full-account credential.** Ghostfolio has no read-only or per-device token. Anyone with it can sign in as you and edit or delete activities. The same token is in the HA-Ghostfolio-Card config and in `%USERPROFILE%\.applebush\ghostfolio.json` for the desk screen. If a phone is lost, the only way to cut the token off is **Ghostfolio → My Ghostfolio → Settings → Security token → regenerate**. After that, put the new token into all three places.

That is why **Tailscale is the recommended path** (Option A below). If a phone is lost, remove it from the tailnet in the Tailscale admin console. The phone can no longer reach `.51` at all, and nothing needs rotating.

How the app protects what it stores:

- The token, the Cloudflare secret (if used) and the cached portfolio numbers are encrypted with AES-256-GCM under a non-exportable Android Keystore key. `allowBackup=false` and the data-extraction rules keep the app's data out of Google backups and phone-to-phone transfer.
- **Block screenshots** (on by default) sets FLAG_SECURE, which keeps balances out of screenshots and the recent-apps thumbnail. Turn it off in Settings when you want to screenshot something for troubleshooting.
- **Plain `http://` is refused unless the address is private**: 10.x, 172.16–31.x, 192.168.x, 100.64–127.x (Tailscale) or a `*.ts.net` name. Any public hostname must be `https://`. The app never follows redirects and only sends the Cloudflare headers to the exact host you entered.
- **Hide dollar amounts on the widget** shows percentages only on the home screen. Use it if people can see your phone.

---

## 1. Put the code on GitHub

1. Go to https://github.com/new. Set **Repository name** to `ghostfolio-mobile` and select **Private**. Leave "Add a README" **unchecked**, then click **Create repository**.
2. Right-click `ghostfolio-mobile.zip` → **Extract All…** and set the destination to `H:\Tools\Android`. Extracting creates `H:\Tools\Android\ghostfolio-mobile`, which contains `app`, `gradle`, `build.gradle.kts` and `README.md`.
3. Open PowerShell and run:

```powershell
cd "H:\Tools\Android\ghostfolio-mobile"
git init -b main
git add .
git commit -m "Applebush Portfolio 0.1.0"
git remote add origin https://github.com/christopherdenny/ghostfolio-mobile.git
git push -u origin main
```

The push starts a build. You'll add the signing key next and then build again.

## 2. Create the signing key (one time)

Without a release key, every build is signed with a throwaway key, so a new build won't install over the old one. Set this up once.

In PowerShell (any JDK's `keytool` works, including the one bundled with Android Studio at `C:\Program Files\Android\Android Studio\jbr\bin\keytool.exe`):

```powershell
cd "H:\Tools\Android"
keytool -genkeypair -v -keystore portfolio-release.jks -alias portfolio -keyalg RSA -keysize 4096 -validity 10000
[Convert]::ToBase64String([IO.File]::ReadAllBytes("portfolio-release.jks")) | Set-Clipboard
```

The keystore is created one folder **above** the repo, so it can never be committed. `.gitignore` also blocks `*.jks`.

On GitHub, open the `ghostfolio-mobile` repo and go to **Settings → Secrets and variables → Actions → New repository secret**. Add these four secrets:

| Secret | Value |
|---|---|
| `GF_KEYSTORE_B64` | paste (the base64 text now on your clipboard) |
| `GF_KEYSTORE_PASSWORD` | the keystore password you typed |
| `GF_KEY_ALIAS` | `portfolio` |
| `GF_KEY_PASSWORD` | the key password (the same as the keystore password if you pressed Enter at that prompt) |

Save `portfolio-release.jks` and both passwords in Vaultwarden as an attachment on a new item named "Portfolio app signing key". If the key is lost, later builds can't upgrade the installed app. You'd have to uninstall it and set it up again.

## 3. Build

On GitHub, open the repo and go to **Actions → Build APK → Run workflow → Run workflow**. When the run turns green (about 5–8 minutes the first time), open it and download **applebush-portfolio-apk** from the **Artifacts** section at the bottom. Unzip it to get `app-release.apk`.

If the run fails, open the failed step, copy the first error lines (they start with `e:` or `> Task … FAILED`), and paste them to Claude. The code hasn't been compiled yet, so a first-build fix is possible.

## 4. Choose how the phone reaches Ghostfolio

### Option A: Tailscale (recommended)

1. SSH to `.51` in Termius and check whether it's already on the tailnet:
   ```bash
   tailscale status
   ```
   If it says `command not found`, install Tailscale:
   ```bash
   curl -fsSL https://tailscale.com/install.sh | sh
   ```
2. Tag the server so the policy can be scoped to it. First open https://login.tailscale.com/admin/acls. In `"tagOwners"`, next to the `tag:plex` and `tag:frigate` entries, add:
   ```json
   "tag:ghostfolio": ["autogroup:admin"],
   ```
   In `"grants"` (create the array if your policy only has `"acls"`), add a rule that lets only your user reach port 3333:
   ```json
   {"src": ["YOUR-TAILSCALE-LOGIN-EMAIL"], "dst": ["tag:ghostfolio"], "ip": ["tcp:3333"]},
   ```
   Click **Save**. If your policy still contains the default allow-everything rule (`"src": ["*"], "dst": ["*:*"]`), the grant restricts nothing. Every tailnet device, including Debbie's, can still reach port 3333 until that rule is replaced with specific ones.
3. Back on `.51`:
   ```bash
   sudo tailscale up --advertise-tags=tag:ghostfolio
   tailscale ip -4
   ```
   Note the `100.x.y.z` address it prints.
4. Make sure Tailscale is connected on the phone. In the app, set **Ghostfolio address** to `http://100.x.y.z:3333`.

If `.51` runs `ufw`, also allow the tailnet: `sudo ufw allow in on tailscale0 to any port 3333 proto tcp`. Check whether it's active with `sudo ufw status`.

The tailnet hop is WireGuard-encrypted, which is why plain `http://` is allowed for `100.x` addresses.

### Option B: LAN only

Use `http://192.168.5.51:3333`. The app and widget work on home Wi-Fi only. Away from home, the widget shows the last numbers and "Last poll failed".

### Option C: Cloudflare tunnel with Access

Use this only if Ghostfolio is already published through one of the cloudflared containers on `.51`. It's the same pattern as Seerr Mobile:

1. Cloudflare Zero Trust → **Access controls → Service credentials → Service Tokens → Create Service Token**. Name it `portfolio-android-<phone>` and set **Duration** to 1 year. Copy the Client ID and Client Secret into Vaultwarden.
2. Open the Access application in front of the Ghostfolio hostname (create a self-hosted one if there isn't one) → **Policies → Add a policy**. Set **Action: Service Auth** and **Include: Service Token →** the token from step 1.
3. In the app, set the address to `https://<your ghostfolio hostname>` and fill in both Cloudflare fields.

This adds a second credential to the phone. Remember that the Ghostfolio token still can't be scoped.

## 5. Install and set up

1. Copy `app-release.apk` to the phone and open it. Allow "Install unknown apps" for your file manager when Android asks.
2. Open **Portfolio**, enter the address from step 4 and your Ghostfolio **security token** (the same token the HA card uses; it's in Vaultwarden), then tap **Test and save**. Nothing is saved unless Ghostfolio answers correctly.
3. **Add the widget:** long-press an empty spot on the home screen → **Widgets** → **Portfolio** → drag it out. At 3×2 it shows the total and change. Resize it taller to add movers.

The widget refreshes every 15 minutes during market hours, every 30 minutes pre/after hours, and every two hours otherwise (Android doesn't allow faster background refresh). Tap ↻ to refresh immediately.

## Display mode on a tablet

Tap **Display** in the app's top bar, or **Settings → Open display mode**.

For a dedicated tablet, also turn on **Settings → Use as tablet home screen**. Press the Home button and choose **Portfolio** → **Always**. The tablet then boots straight into display mode. Long-press the screen to reach the app. To undo, turn the switch off and the old launcher comes back.

**The 2015 Fire 7 ("ford"):** stock Fire OS 5 is Android 5.1, and this app needs Android 7.0+, so it **won't install on stock Fire OS**. Unofficial LineageOS 14.1 (Android 7.1.2) exists for ford and would meet the minimum. Any spare Android 7+ phone or tablet on a stand also works.

## Troubleshooting

| Message | Meaning |
|---|---|
| "Plain http is only allowed to LAN or Tailscale addresses" | You entered `http://` with a public hostname. Use `https://`, or the LAN/Tailscale IP. |
| "Ghostfolio rejected the security token" | The token was regenerated or mistyped. Paste the current one from Vaultwarden. |
| "Cloudflare Access blocked the request" | The service token wasn't accepted. The Service Auth policy is missing, or the token expired or was revoked. |
| "Got a web page instead of API data" | Something other than Ghostfolio answered, such as a Cloudflare error page or the wrong port. |
| "Ghostfolio isn't answering (502/503/504)" | The container is down or restarting. On `.51`: `cd /home/chrisdenny/Ghostfolio/docker && docker compose ps`. |
| Total shows amber | The market is open but the last good poll is older than ~5 minutes in display mode (or ~30 minutes on the widget). |
| A mover shows `?` as its symbol | A Ghostfolio update moved the symbol field. Send Claude the app version and the Ghostfolio version. |

Market holidays are listed in `app/src/main/java/org/applebush/portfolio/data/Market.kt` (2026 and 2027). Add 2028 next December, the same as in `applebush_portfolio.py`.
