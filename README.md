<p align="center">
  <img src="play/assets/feature-graphic-1024x500.png" alt="Matinee: a calm home screen for your TV" width="820">
</p>

<p align="center">
  A calm, ad-free home screen for Google TV and Android TV, built around your own apps.
</p>

<p align="center">
  <a href="https://play.google.com/store/apps/details?id=com.yigitcan.matinee">Google Play</a> ·
  <a href="https://github.com/Jarvis322/matinee/releases/latest">Download APK</a> ·
  <a href="https://yigitech.dev/apps/matinee">Website</a> ·
  <a href="https://yigitech.dev/apps/matinee/privacy">Privacy</a>
</p>

---

Stock TV home screens fill most of the screen with promoted shows and ads. Matinee shows only the apps you installed, in the order you choose, and picks up where you left off.

![Matinee home screen](play/assets/ui/grid.jpg)

## Pick up where you left off

**Continue watching** shows what each app last played, with cover art and how much is left, so one press takes you back. It works with apps that share what they play, such as YouTube, Netflix, Disney+ and Spotify. Covers come from the app itself or, by title, from TMDB.

![Continue watching](play/assets/ui/continue-watching.jpg)

## Two layouts

**Grid** (the default): a favorites shelf above every other app. While the shelf has focus, the last played show fills the top of the screen. Turn the shelf off for a plain app grid.

**Row**: the focused app's name sits large on the left, the screen takes on its colour, and its last played show appears on the right.

| Grid | Row |
|---|---|
| ![Grid layout](play/assets/ui/all-apps-inputs.jpg) | ![Row layout](play/assets/ui/row.jpg) |

Switch between them in **Settings → Home screen → Layout**.

## Make it yours

- **Wallpapers.** Eight built-in wallpapers with an optional slowly moving light, seven photos, or a picture of your own. The shelf and menus show the wallpaper through frosted glass.
- **Every app, your way.** Hold OK on an app to move it, rename it, change its picture, put it in a folder, lock it with a PIN or hide it. Pictures are chosen as files, so Matinee needs no storage permission.
- **Screensaver.** A large clock over your wallpaper that moves to a new corner every minute.

| Wallpaper | App menu | Screensaver |
|---|---|---|
| ![Wallpaper](play/assets/ui/wallpaper.jpg) | ![App menu](play/assets/ui/app-menu.jpg) | ![Screensaver](play/assets/ui/screensaver.jpg) |

## Everything on your TV in one place

- **Inputs and Live TV.** Each HDMI input shows the connected device's name and whether it is on (HDMI-CEC); rename it and pick an icon. TVs with a tuner get a Live TV shortcut.
- **At a glance.** Clock, weather for a city you pick, your network and a quick speed test in the top bar.
- **One bell.** Play Store updates and new-device alerts in one place.
- **Profile menu.** AirPlay and Chromecast status, memory use with a button to close apps waiting in the background, and settings.
- **App switcher.** Press Home twice for your recent apps and close the ones you don't need.
- **Remote keys.** Give remote buttons an action: open an app or input, the app switcher, turn the screen off, free up memory.
- **Parental PIN.** Lock apps, and optionally settings and home screen changes, behind a 4-digit PIN.
- **Seven languages.** English, Türkçe, Español, Français, Deutsch, 日本語 and 简体中文, switchable inside the app.
- **No account, no ads, no analytics.**

| Profile menu | Setup |
|---|---|
| ![Profile menu](play/assets/ui/profile-menu.jpg) | ![Setup](play/assets/ui/setup.jpg) |

## Install

Install Matinee from [Google Play](https://play.google.com/store/apps/details?id=com.yigitcan.matinee), or search for Matinee in the Play Store on your TV.

To sideload instead, download the APK from the [latest release](https://github.com/Jarvis322/matinee/releases/latest); it checks GitHub for updates and installs them when you ask. On Android 13 and later, Android blocks accessibility permissions for apps installed from a file, so the Home button option needs Automatic ADB (below) or the Google Play version.

Requires Google TV or Android TV 8 or later.

## After installing

Open Matinee, then go to **Settings → Home screen → Setup** (the profile button at the top right, then **Settings**). It shows what Matinee needs from the TV, which of it is missing, and turns each one on:

1. **Default home screen.** Choose Matinee in the TV's dialog. Google TV and some other TVs don't let you change the default home app, so turn on the Home button as well.
2. **Home button opens Matinee.** An optional accessibility service that opens Matinee when you press Home and whenever the TV brings back its own home screen. It sees only remote key presses and when the built-in home screen opens, and never reads the screen.
3. **Notification access.** Powers Continue watching, the AirPlay and Chromecast status and Play Store update alerts. Matinee reads only what is playing and Play Store update notifications.
4. **Automatic ADB** (optional). Matinee connects to the TV's own debugging port once, after you allow it on the TV, and grants itself what Android otherwise only allows from a computer. From then on it turns the items above on by itself, also on TVs whose settings lack those screens, and turns the Home button back on if the TV switches it off. Nothing leaves the TV.
5. **Screensaver.** Make Matinee the screensaver; select it again to go back to the TV's own.

Pick your weather city, profile name, wallpaper and layout under **Home screen**, and the language under **About → Language**.

## Build

Kotlin and Jetpack Compose, with a little native code for the AirPlay receiver. You need JDK 17 or later and the Android SDK with compile SDK 35, NDK 29 and CMake 3.31.6.

```bash
./gradlew assembleGithubDebug
adb install app/build/outputs/apk/github/debug/app-github-debug.apk
```

The `github` flavor updates itself from GitHub releases; the `play` flavor is the Google Play build. Cover art from TMDB needs a read token in `~/.matinee-signing/api.properties` as `tmdbReadToken`; without it, Continue watching uses the apps' own pictures.

## License

[MIT](LICENSE) © Yiğit Can Polat · [yigitech.dev](https://yigitech.dev) · [x.com/yigitech](https://x.com/yigitech)
