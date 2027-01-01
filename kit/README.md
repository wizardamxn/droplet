# Droplet themes

Edit these files on your computer and watch the phone change when you save.

## Set up once

1. **Node.js 18 or newer** must be installed. Check with `node --version`.
2. **Get adb.** Download "SDK Platform-Tools" from
   https://developer.android.com/tools/releases/platform-tools and unzip it here, so that the folder
   `platform-tools` sits next to `droplet.mjs`. Skip this if you have Android Studio.
3. **Turn on USB debugging on the phone.** Open Settings and find the build number (search for "build number").
   Tap it 7 times. Developer options appears in Settings. Open it and turn on **USB debugging**.
4. Connect the phone by USB and open the Droplet home screen. Tap **Allow** when the phone asks about USB debugging.

## Edit

```
node droplet.mjs monsoon
```

Save any file in `themes`, and the phone shows that theme. If a file has a mistake, the phone keeps the last
good version, and both the phone and this window say what is wrong.

Make your own theme from a copy. A running `node droplet.mjs` picks it up by itself:

```
node droplet.mjs new mytheme
node droplet.mjs new mytheme from daylight
```

The phone keeps your edits without the computer. To go back, hold an empty spot on the home screen and choose
Change theme, then Undo my edits.

## Switches

Some switches need this computer once, and some need it again after every restart of the phone. One setup does it all.

| Switch | Needs the setup |
| --- | --- |
| Location, battery saver | Once |
| Mobile data, airplane mode, hotspot, dark mode, NFC | After every restart |
| Wi-Fi, Bluetooth | After every restart, and only if your phone stops apps from switching them |
| All others | Never |

Without it, these buttons open the phone's own page.

- **Windows:** connect the phone by USB and double-click `Set up switches.cmd` in this folder. It needs no Node.js, and
  it tells you what to do on the phone. If adb is missing, it offers to download it from Google.
- **Mac, Linux or a terminal:** open a terminal in this folder and run `node droplet.mjs switches`.

The setup gives Droplet the permission `WRITE_SECURE_SETTINGS`, which stays, and starts a small helper on the phone,
`phone/switch-helper.sh`. The helper only knows how to turn these seven things on and off: Wi-Fi, Bluetooth, mobile data,
airplane mode, hotspot, dark mode and NFC. It ends when the phone restarts.

`node droplet.mjs switches off` undoes everything. `node droplet.mjs switches report` shows what the phone says.

## Files in a theme

| File | What it holds |
| --- | --- |
| `theme.json` | Glass, droplet shape, colours, font and icon drawings |
| `home.json` | What goes where on the home screen |
| `panel.json` (optional) | What the notification centre shows |
| `wallpaper.glsl`, or `wallpaper.webp`, `.png` or `.jpg` | The wallpaper. The `.glsl` file wins if both are there |
| A `.ttf` or `.otf` file | The font named in `theme.json` |
| `light.glsl` (optional) | How the glass bends the wallpaper and catches the light. Start from a copy of `engine/light.glsl` |
| `pane.agsl` (optional) | What pages, cards, menus and the lock page are made of. Start from a copy of `engine/pane.agsl`. Needs Android 13; older phones keep the flat drawing |
| `glass.glsl` (optional) | The shape, colour and shadow of the glass. Start from a copy of `engine/glass.glsl` |

If you chose another wallpaper on the phone, it stays when the theme changes. To see the theme's own, hold an empty spot on the
home screen and choose Wallpaper.

A `glass.glsl` from before Droplet 0.8 no longer fits. The phone tells you, and shows the usual glass instead.

## theme.json

| Setting | Meaning |
| --- | --- |
| `glass.merge` | How far apart droplets can be and still join, 1 to 60 |
| `glass.bend` | How much the edges bend the wallpaper, 0 to 120 |
| `glass.blur` | How frosted the glass is, 0 to 8. Below 2, you see the bending clearly |
| `glass.rainbow` | Colour fringe at the edges, 0 to 1 |
| `glass.tint` | Strength of the droplet colour, 0 to 1 |
| `glass.edge` | Width of the curved edge, 2 to 60 |
| `droplet.radius` | Droplet size, 12 to 70 |
| `droplet.outlines` | Uneven outlines, used in turn. Leave it out for circles |
| `text.color`, `text.shadow` | Colours of the texts and of the shadow behind icon names |
| `panel` | Tint over the blurred wallpaper on the notification, app, folder and widget pages. In `#8C08262E`, the `8C` in front is how solid it is |
| `badge` | Colour of the numbers on icons |
| `grey` | `true` takes the colours out of widgets and of app icons on pages |
| `darkStatusIcons` | `true` for dark battery and signal icons on a light wallpaper |
| `colors` | Your named colours, used in `home.json` |
| `glyphs` | Your own icon drawings as SVG path text on a 24 x 24 grid, drawn as lines. A drawing with the same name replaces the one in `engine/glyphs.json` |

A new drawing looks like this:

```
"glyphs": { "music": "M9 17.5V6l10-2v11.5" }
```

## panel.json

| Setting | Meaning |
| --- | --- |
| `title` | The words above the notifications |
| `items` | What to show, in order: controls, brightness, volume, music, notifications |
| `controls` | Which buttons come first, in order. All others follow behind "more" |
| `columns` | Buttons in one row, 3 to 6. Leave it out for 5. The first eight buttons have a place in the tiles at the top, the others open below in these rows |
| `onColor` | Colour of switches that are on, and of the sliders. Leave it out for white |
| `corners` | Corner sizes for the cards, used in turn. Each has 8 numbers from 0 to 60: across and down for top left, top right, bottom right and bottom left |

The names for `controls` are wifi, data, bluetooth, airplane, torch, sound, dnd, rotate, dark, saver, location, hotspot,
auto (automatic brightness), sync, awake, nfc, alarm, timer, camera, calculator, cast and settings. Someone who picks their
own buttons in Droplet settings sees those first instead.

## home.json

`width` and `height` are the size of your design. Everything is scaled from it to the phone. Things in `items`:

| Type | Settings |
| --- | --- |
| `clock` | `x`, `y`, `size`, `weight`, `spacing`, `align` (left, center, right), `color`, `format`, and `dots`: `true` writes it with the lamps of the Dots theme |
| `date` | The same. `format` is like `EEEE, d MMMM` |
| `battery` | The same, without `format` |
| `text` | The same, with your own words in `text` |
| `icons` | `x`, `y` (middle of the first row), `width`, `columns`, `rowHeight`, `labels`, `apps`, `dock` |
| `pool` | `y`, `bump` (height of the bump), `bumpX`, `bumpWidth` |
| `search` | `x`, `y`, `size` |

Each entry in `apps`:

```
{ "app": "gallery", "color": "rose", "label": "Gallery" }
{ "app": "com.whatsapp" }
```

`app` is a role or an app's package name. The roles are phone, messages, contacts, camera, gallery, clock, calendar,
weather, music, maps, notes, files, mail, browser, calculator and settings. A role uses the drawing with the same name.
A package name shows the app's own icon. You can also set `icon` to any drawing in `glyphs`.
List the package names of your installed apps with `adb shell pm list packages -3`.

**The dock** stays in place while the pages move, together with the pool and the search mark. It is the lowest block of
icons if that has no labels. To choose another block, give it `"dock": true`. With `"dock": false`, everything moves.

**The other home pages** hold as many rows as fit above the dock, in the same columns as the biggest block of icons. To
change that, add this next to `items`. Every setting in it is optional:

```
"pages": { "x": 18, "y": 119, "width": 354, "columns": 4, "rows": 5, "rowHeight": 113, "labels": true }
```

A page can have up to 28 icons, including the dock. If you moved icons or made folders on the phone, those stay when you change a theme.
To see the theme's own arrangement, hold an empty spot on the home screen, choose Droplet settings and then Put all icons back.

You can add a `"note"` with any text to any group in `{ }`. The phone ignores it.
