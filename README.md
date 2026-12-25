# Droplet

An Android launcher with liquid glass icons. Its look and layout come from theme folders.

![Home screen, notification centre, icon menu and settings](docs/preview.png)

The picture was rendered on a computer with sample apps and messages. It is not a phone screenshot.

- **Glass icons** that merge like drops, drawn with OpenGL ES 3.0
- **Notification centre** with switches, music, brightness, volume and replies
- **All apps**, folders, widgets and glass menus
- **Themes as files:** change colours, layout, wallpaper and even the glass effect without rebuilding the app

It is an early version made for one phone, a vivo Y72 5G with Android 13. It needs Android 9 or newer.

## Build

Open this folder in Android Studio and press Run. An installed APK that was signed with a different key has to be
uninstalled first.

## Wi-Fi and Bluetooth switches

Android lets only apps made for Android 9 or older switch Wi-Fi, so `targetSdk` in `app/build.gradle.kts` is 28.
Google Play accepts only much newer numbers. With a newer one the app still works, but those two switches no longer
switch: Droplet then offers the phone's own page.

## Themes

`kit` holds the tool and the files for making themes. Its [README](kit/README.md) explains the format. The app has its own
copies of `kit/themes` and `kit/engine` in `app/src/main/assets`, so change both when you want a new default.

## Where things are

Everything is in `app/src/main`.

| File | Job |
| --- | --- |
| `assets/themes` | The themes that come with the app |
| `assets/engine` | The glass effect and icon drawings used by every theme without its own |
| `HomeActivity.kt` | The home screen: menus, folders, switching themes |
| `HomeTouch.kt` | Tells taps, holds, pulls and moved icons apart. No Android code |
| `Pull.kt`, `EdgeArt.kt` | Pages that follow the finger, and their liquid edge |
| `Theme.kt` | Reads theme files and words the mistakes in them |
| `ThemeStore.kt` | Keeps themes sent from a computer |
| `LiveEdit.kt` | Receives themes over USB. Only adb is answered |
| `Apps.kt` | Finds installed apps and matches them to roles such as phone or camera |
| `Places.kt` | Remembers folders and moved icons |
| `Page.kt`, `PageView.kt` | Scrolling pages with their own touch handling |
| `Blocks.kt`, `GlassArt.kt` | Everything drawn on those pages |
| `Panel.kt` | The notification centre and folders |
| `GlassMenu.kt`, `MenuCard.kt`, `Frost.kt` | Glass menus and questions, and the blurred screen behind them |
| `Whisper.kt` | Short messages with Undo |
| `StatusLine.kt`, `PhoneSignal.kt` | Droplet's own status bar |
| `SwitchHelper.kt` | Passes Wi-Fi and Bluetooth requests to the helper that a computer started |
| `Drawer.kt` | All apps, with search |
| `WidgetPage.kt` | Widgets from other apps |
| `NoteService.kt`, `MusicWatch.kt`, `Controls.kt` | Notifications, playback, switches and sliders |
| `HomeText.kt` | Clock, date, battery and icon names |
| `Scene.kt` | Droplet layout and motion. No Android code |
| `GlassRenderer.kt` | Runs the shaders and redraws only what changed |
| `IconSheet.kt`, `SvgPath.kt` | Draw the icons |
| `SpeedCheck.kt`, `SpeedTest.kt` | The speed test in the menu |
