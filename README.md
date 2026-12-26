# Droplet

An Android launcher with liquid glass icons. Its look and layout come from theme folders.

![First home page, a page being swiped, second page, and the switches in the notification centre](docs/preview.png)

The picture was rendered on a computer with sample apps and messages. It is not a phone screenshot.

- **Glass icons** that merge like drops, drawn with OpenGL ES 3.0
- **Home pages** that slide and bend like liquid, with room for apps, folders and widgets
- **Notification centre** with up to 22 buttons, music, brightness, volume and replies
- **All apps** in a list. Hold one and drag it onto any page
- **Its own status bar** with network type, battery level, notification icons and what is switched on
- **Themes as files:** change colours, layout, wallpaper and even the glass effect without rebuilding the app

It is an early version made for one phone, a vivo Y72 5G with Android 13. It needs Android 9 or newer.

## Build

Open this folder in Android Studio and press Run. An installed APK that was signed with a different key has to be
uninstalled first.

## Switches

Android lets only apps made for Android 9 or older switch Wi-Fi, so `targetSdk` in `app/build.gradle.kts` is 28.
Google Play accepts only much newer numbers. With a newer one the app still works, but those two switches no longer
switch: Droplet then offers the phone's own page.

No app may switch mobile data, airplane mode, dark mode or NFC. For these, a computer starts a small helper on the phone
over USB. It lasts until the phone restarts. [How to set it up](kit/README.md#switches)

## Themes

`kit` holds the tool and the files for making themes. Its [README](kit/README.md) explains the format. The app has its own
copies of `kit/themes` and `kit/engine` in `app/src/main/assets`, so change both when you want a new default.

## Where things are

Everything is in `app/src/main`.

| File | Job |
| --- | --- |
| `assets/themes` | The themes that come with the app |
| `assets/engine` | The glass effect and icon drawings used by every theme without its own |
| `HomeActivity.kt` | The home screen: menus, folders, pages, switching themes |
| `HomeTouch.kt` | Tells taps, holds, pulls, page swipes and moved icons apart. No Android code |
| `Pager.kt` | Which home page is on screen, and how it follows the finger. No Android code |
| `Board.kt` | The free and taken places of a home page. No Android code |
| `Carry.kt`, `Ghost.kt`, `Root.kt` | Dragging icons over pages, and out of the list and folders |
| `WidgetLayer.kt` | Widgets on the home pages: moving and resizing them |
| `Pull.kt`, `EdgeArt.kt` | Pages that follow the finger, and their liquid edge |
| `Theme.kt` | Reads theme files and words the mistakes in them |
| `ThemeStore.kt` | Keeps themes sent from a computer |
| `LiveEdit.kt` | Receives themes over USB. Only adb is answered |
| `Apps.kt` | Finds installed apps and matches them to roles such as phone or camera |
| `Places.kt` | Remembers folders, widgets and moved icons |
| `Page.kt`, `PageView.kt` | Scrolling pages with their own touch handling |
| `Blocks.kt`, `GlassArt.kt` | Everything drawn on those pages |
| `Panel.kt` | The notification centre and folders |
| `GlassMenu.kt`, `MenuCard.kt`, `Frost.kt` | Glass menus and questions, and the blurred screen behind them |
| `Whisper.kt` | Short messages with Undo |
| `StatusLine.kt`, `PhoneSignal.kt`, `PhoneLink.kt` | Droplet's own status bar |
| `SwitchHelper.kt` | Passes requests to the helper that a computer started |
| `Drawer.kt` | All apps, with search |
| `Widgets.kt`, `WidgetPage.kt` | Adding widgets from other apps, and the page for them |
| `NoteService.kt`, `MusicWatch.kt`, `Controls.kt` | Notifications, playback, switches and sliders |
| `HomeText.kt` | Clock, date, battery, icon names and the dots for the pages |
| `Scene.kt` | Droplet layout and motion. No Android code |
| `GlassRenderer.kt` | Runs the shaders, redraws only what changed, and slides the pages |
| `IconSheet.kt`, `SvgPath.kt` | Draw the icons |
| `SafeWidget.kt`, `Suspects.kt` | Keep a broken widget from stopping the home screen |
| `Crashes.kt` | The error report, which stays on the phone until you copy it |
| `Rhythm.kt` | Measures how often the screen really refreshes. No Android code |
| `SpeedCheck.kt`, `SpeedTest.kt` | The speed test in the menu |
