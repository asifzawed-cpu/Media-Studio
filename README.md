# Aetheria 3D TV Gallery

An Android app (package `com.aetheria.tv`) that shows your photos and videos as a 3D gallery on a phone or Android TV.

The app is a single web page (`app/src/main/assets/index.html`) shown inside an Android WebView. A small native layer (`MainActivity.java`) gives the page access to storage, brightness, rotation and sharing. Videos the web page can't play (MKV, AVI, and similar) open in a built-in player (`PlayerActivity.java`, based on Media3/ExoPlayer).

## Features

**Folder squares (first screen)**
- Opens on a grid of folder squares, sized to the screen. Each shows the name, file count and size.
- Search folders by name; sort by name or file count.
- ☰ menu and ℹ help on this screen.
- Tapping a square opens that folder's tray. Back from the tray returns here.

**Folder tray**
- Grid of photos and videos, in square, hexagon, or star tiles.
- Grid or Detailed layout (Detailed shows name, date & time, size, type).
- Sort by Name, Size, Date & time, or File type.
- Search by file name or by person (after a face scan).
- Press and hold a tile for 5 seconds to select several files. Then copy, move, create a folder, delete, or view in the stage.
- ℹ on the selection bar shows file properties.
- Videos preview silently in a 4-second loop. Double-tap a video to play it with sound.

**Face grouping**
- "Scan faces" groups people on the device, without uploading anything.
- Name a group and search by that name.

**Stage (single-item and 3D views)**
- Video Flow, 3D Carousel, 3D Spatial, Front-Focus Arc, Orbit Ring, Pyramid, Rounded Card.
- Frame shapes: circle, triangle, hexagon, diamond. Corner curve, thickness, glow, and backdrop blur.
- Motion styles: Fly In, Roll, Rise Up, 3D Flip, Zoom Warp, Fade, or Random.

**Video player (in-app, for MP4 and other formats the WebView plays)**
- Tap to play or pause. Swipe left or right to skip 30 seconds (a longer swipe skips 1 minute).
- Swipe up or down on the left half for brightness, on the right half for volume.
- Draggable seek bar, with time remaining on the left and total time on the right.
- Fill / Fit / Stretch, ⛶ full screen, ⟷ landscape lock, 🔄 auto-rotate.
- 🔒 screen lock (tap to unlock), 📺 opens the phone's cast settings.
- Resumes where you left off.

**Built-in player (for MKV, AVI, WMV, FLV, TS, VOB, MPG and RMVB)**
- Swipe seek, brightness and volume gestures, and 🔒 lock, as above.
- Fill / Fit / Stretch and rotate buttons next to the total time.
- ⧉ minimizes the video to a floating window over other apps. Pressing Home while a video plays does the same. Tap the small window to return to full screen.
- Portrait view fits the whole picture; landscape fills the screen.
- Resumes where you left off, including after minimizing, closing, or when the battery is low.

**Games (☰ → Games)**
- Tic-Tac-Toe (against the computer or a second player), 2048, Memory Match.

**Menu (☰)**
- Folder dropdown (inside the menu), Tray View, Visual & 3D mode, Screen zoom & fit, Motion, Backdrop blur, Frame & corner style, Folders & Friend Room sync, Rescan storage, and full-drive / USB access.

## Requirements

- Android 7.0 or newer (minimum SDK 24).
- Storage permission (Android asks for it on first launch).

## Building the APK

The APK is built by GitHub Actions (`.github/workflows/build-apk.yml`) on every push to `main`.

1. Open the repository's **Actions** tab, then **Build Android APK**.
2. Open the latest successful run and download **Aetheria-TV-Gallery-APK** from **Artifacts**. Unzip it to get `app-debug.apk`.

To build on your own computer, install Android Studio, open the folder, and run `gradle assembleDebug`.

## Installing and updating

- **First install:** copy the APK to the phone, open it, and allow installs from that source.
- **Updates:** a new APK installs over the old one only if both are signed with the same key. Builds signed with the default debug key can't update each other, so you may need to uninstall first.
- **Keeping updates working:** set up the signing key in GitHub secrets (see below). After that, every new APK installs over the last one.

### Signing key (GitHub secrets)

The key is never stored in the code.

1. On your computer, create a key:
   ```
   keytool -genkeypair -keystore aetheria.jks -alias aetheria -keyalg RSA -keysize 2048 -validity 10000
   ```
   Keep `aetheria.jks` and its password somewhere safe. If you lose them, you can't sign updates.
2. Encode it:
   ```
   base64 -w0 aetheria.jks > aetheria.b64
   ```
3. In the repository on GitHub, go to **Settings → Secrets and variables → Actions → New repository secret**, and add:
   - `ANDROID_KEYSTORE_BASE64`: the contents of `aetheria.b64`
   - `ANDROID_KEYSTORE_PASSWORD`: the password you chose
   - `ANDROID_KEY_ALIAS`: `aetheria`
4. Run the build again. If the secrets are missing, the build still works, but it uses the default debug key.

## Project layout

```
app/src/main/assets/index.html          The whole user interface (one page)
app/src/main/java/com/aetheria/tv/MainActivity.java   Storage, brightness, rotation, sharing bridge
app/src/main/java/com/aetheria/tv/PlayerActivity.java  Built-in player for MKV and similar
app/src/main/AndroidManifest.xml        Permissions and activities
app/build.gradle                        Build settings and dependencies
.github/workflows/build-apk.yml         Automatic APK build
```

## Known limits

- The in-app MP4 player can't minimize to a floating window. Only the built-in player can.
- Android doesn't let an app put its own buttons inside the floating window; tap it to return to full screen.
- Very large videos may not preview in the folder tray if Android can't read a frame from them.
- Face grouping runs on the phone and can take a while on large folders.
- Some features (such as Cast and screen rotation) depend on the phone and Android version, and need testing on your own device.
