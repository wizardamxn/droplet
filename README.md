# Droplet

An Android launcher with liquid glass icons. Its look and layout come from theme folders.

![The notification centre being pulled down, the notification centre, and the lock page in two themes](docs/preview.png)

The picture was rendered on a computer with sample apps and messages. It is not a phone screenshot.

- **Live glass:** icons that merge like drops and bend the wallpaper while it moves. The glass lights up under your finger,
  its edges shine on another side when you tilt the phone, and the water in the dock sways
- **Home pages** that slide and bend like liquid, with room for apps, folders and widgets
- **Anywhere you like:** drop icons and widgets at any spot, in the theme's rows or between them
- **Notification centre** with up to 22 buttons, music, brightness, volume and replies. On Android 13 and newer it, the
  folders and the menus are made of the same live glass, and the sliders hold a liquid that sways
- **A lock page** with a clock made of glass, your notifications, music, torch and camera. It is off until you turn it on
- **All apps** in a list made of the same live glass. Hold one and drag it onto any page
- **Its own status bar** with network type, battery level, notification icons and what is switched on
- **Your own wallpaper:** pick a photo, then move, zoom, blur and darken it while the glass bends it live
- **Themes as files:** change colours, layout, wallpaper and even the glass effect without rebuilding the app

It is an early version made for one phone, a vivo Y72 5G with Android 13. It needs Android 9 or newer.

## Build

Open this folder in Android Studio and press Run. An installed APK that was signed with a different key has to be
uninstalled first.

## Switches

Android lets only apps made for Android 9 or older switch Wi-Fi, so `targetSdk` in `app/build.gradle.kts` is 28.
Google Play accepts only much newer numbers. With a newer one the app still works, but those two switches no longer
switch: Droplet then offers the phone's own page.

No app may switch mobile data, airplane mode, the hotspot, dark mode or NFC. For these, a computer starts a small helper on the phone
over USB. It lasts until the phone restarts. [How to set it up](kit/README.md#switches)

## Lock page

No app can replace Android's lock screen, and Droplet does not try to. Its page lies over the real one, and a swipe up asks
Android to check your PIN or fingerprint. Only Android can say yes.

It opens when the screen goes dark, which needs the permission "Display over other apps". Some phones, such as those from
vivo and Realme, have two more switches in the app's permissions: "Display on lock screen" and "Background pop-ups". What a
message says stays hidden until you allow it, unless the phone already shows it on its own lock screen. If the page fails to
start three times in a row, it turns itself off.

The page is made right after the screen goes dark, so that it is there when you come back. It keeps the phone awake for that
for about half a second. The speed test's report tells how long it took.

Settings can also put your wallpaper on the phone's own lock screen, on phones that let apps do that.

## Themes

`kit` holds the tool and the files for making themes. Its [README](kit/README.md) explains the format. The app has its own
copies of `kit/themes` and `kit/engine` in `app/src/main/assets`, so change both when you want a new default.

## How the glass works

1. `glass.glsl` works out the shape: how much each point bends the view, how close the edge is, and the colour on top. This
   is the slow part, so the result is saved, and only the parts that change are drawn again.
2. `light.glsl` runs for the whole screen in every frame. It bends the wallpaper with those numbers and adds the light, so
   both can move all the time at little cost.

Everything above the home screen is drawn by Android itself, so that words and glass never drift apart. There `pane.agsl`
does both steps for each card and droplet. Android can run such a program since version 13. Older phones get flat glass there.

Where a page has no glass at all, only the wallpaper is drawn. When nothing moves, nothing is drawn.

The list of all apps works the same way. Each row is saved once, and a row that scrolls out of view gives its place to the
next one, so a list of any length needs the room of about one and a half screens.

## Where things are

Everything is in `app/src/main`.

| File | Job |
| --- | --- |
| `assets/themes` | The themes that come with the app |
| `assets/engine` | The glass, its light, and the icon drawings used by every theme without its own |
| `HomeActivity.kt` | The home screen: menus, folders, pages, switching themes |
| `HomeTouch.kt` | Tells taps, holds, pulls, page swipes and moved icons apart. No Android code |
| `Pager.kt` | Which home page is on screen, and how it follows the finger. No Android code |
| `Board.kt` | The free and taken places of a home page, and the room between them. No Android code |
| `Carry.kt`, `Ghost.kt`, `Root.kt` | Dragging icons over pages, and out of the list and folders |
| `WidgetLayer.kt` | Widgets on the home pages: moving and resizing them |
| `Pull.kt`, `EdgeArt.kt` | Pages that follow the finger, and their liquid edge |
| `Theme.kt` | Reads theme files and words the mistakes in them |
| `ThemeStore.kt` | Keeps themes sent from a computer |
| `Wallpapers.kt`, `WallpaperEditor.kt` | Your own wallpaper, and the card for trying it |
| `LiveEdit.kt` | Receives themes over USB. Only adb is answered |
| `Apps.kt` | Finds installed apps and matches them to roles such as phone or camera |
| `Places.kt` | Remembers folders, widgets and moved icons |
| `Page.kt`, `PageView.kt` | Scrolling pages with their own touch handling |
| `Blocks.kt`, `GlassArt.kt` | Everything drawn on those pages |
| `Deck.kt` | The tiles at the top of the notification centre: switches, music, and levels that fill like a glass |
| `LiveGlass.kt` | The glass of those pages, on Android 13 and newer |
| `LockActivity.kt`, `LockPage.kt`, `LockBlocks.kt` | The page over the lock screen |
| `LockWatch.kt`, `LockLook.kt` | Open that page when the screen goes dark, and keep everything it needs ready |
| `LockState.kt`, `LockTimes.kt` | Decide when that page has to go, and measure if it is quick enough. No Android code |
| `Relief.kt` | Turns the numbers of its clock into a shape for the glass |
| `Panel.kt` | The notification centre and folders |
| `GlassMenu.kt`, `MenuCard.kt`, `Frost.kt` | Glass menus and questions, and the blurred screen behind them |
| `Whisper.kt` | Short messages with Undo |
| `StatusLine.kt`, `PhoneSignal.kt`, `PhoneLink.kt`, `NetworkKind.kt` | Droplet's own status bar |
| `SwitchHelper.kt` | Passes requests to the helper that a computer started |
| `HotspotTool.kt` | Started by that helper, not by the app: turns the hotspot on or off |
| `Drawer.kt`, `Shelf.kt` | All apps, with search, and their rows of droplets |
| `Widgets.kt`, `WidgetPage.kt` | Adding widgets, and the page for them |
| `OwnWidgets.kt` | Droplet's own widgets, music and battery, and YouTube Music's widget in the look of the theme |
| `SongLog.kt` | The songs that were played lately, for the music widget. Kept on the phone |
| `NoteService.kt`, `MusicWatch.kt`, `Controls.kt` | Notifications, playback, switches and sliders |
| `HomeText.kt` | Clock, date, battery, icon names and the dots for the pages |
| `Scene.kt` | Motion of the droplets and the water. No Android code |
| `Light.kt` | Motion of the light, and how the glass follows the phone. No Android code |
| `TiltWatch.kt`, `TouchLight.kt` | Read the tilt sensor, and light the panels and menus under your finger |
| `GlassRenderer.kt` | Runs the shaders: saves the shape of the glass, then bends and lights it in every frame |
| `IconSheet.kt`, `SvgPath.kt` | Draw the icons |
| `SafeWidget.kt`, `Suspects.kt` | Keep a broken widget from stopping the home screen |
| `Crashes.kt` | The error report, which stays on the phone until you copy it |
| `Rhythm.kt` | Measures how often the screen really refreshes. No Android code |
| `SpeedCheck.kt`, `SpeedTest.kt`, `RowTimes.kt` | The speed test in the menu |
