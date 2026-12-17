<p align="center"><img src="icon.png" width="96" alt="Priv icon"></p>

# Priv

**Record your front and back cameras at the same time.** Made by OTCT Design.

Priv is a free Android app. It saves two videos at once, one from each camera, and keeps them on your phone. It has no internet access, so nothing ever leaves your phone.

## What it does

- Records the front and back cameras together (back video has sound).
- Keeps recording when you lock the screen or leave the app.
- Private vault: videos and photos stay inside Priv, out of your Gallery.
- Fingerprint lock for the vault and settings.
- Hides from your recent apps and blocks screenshots.
- Photo button: one picture from each camera.
- Pinch to zoom, flashlight button, auto-stop timer, space-left counter.
- Settings for sound, size (720p up to 4K), frame rate and quality.
- Quick start button in your pull-down menu.

## Download

Download the latest APK from the **Releases** page (right side of this page).

Needs Android 10 or newer and a phone with front and back cameras.

## Install on your Android phone

1. On your phone, open the Releases page and tap the `.apk` file to download it.
2. If the file ends in `.bin`, rename it so it ends in `.apk`.
3. Open your Downloads and tap the file.
4. If asked, tap **Settings** and turn on **Allow from this source**, then go back.
5. Tap **Install**. If Google Play Protect warns you, tap **More details**, then **Install anyway**.
6. Open **Priv**.

To update later, install the new APK the same way. Your videos and settings stay.

## Install with SideQuest (from a computer)

Use this if the steps above don't work on your phone.

1. Install **SideQuest** (the free desktop app) on your Windows, Mac or Linux computer.
2. On your phone, open **Settings > About phone** and tap **Build number** 7 times. This turns on Developer options.
3. Open **Settings > System > Developer options** and turn on **USB debugging**.
4. Plug your phone into the computer with a USB cable. On the phone, tap **Allow**.
5. In SideQuest, wait for the green dot (top left), then drag the `.apk` file onto the SideQuest window.
6. When it says done, open **Priv** on your phone.
7. You can turn USB debugging off again afterwards.

> Google plans to make phones check who made an app before installing it (starting in some countries now, worldwide in 2027). If your phone blocks the install, the SideQuest way still works.

## Permissions and why

| Permission | Why |
|---|---|
| Camera | To record video and take photos. |
| Microphone | Sound on the back video (you can turn it off). |
| Notifications | Shows that Priv is recording, with a Stop button. |
| Fingerprint | Locks the vault and settings. Priv never asks for your phone's PIN. |
| Keep awake / run in background | Keeps recording with the screen locked. |

**No internet permission.** Android will show its normal camera and mic dot while you record.

## iPhone?

There's no iPhone version, and an easy one isn't possible right now:

- iPhones only install apps from the App Store, or from TestFlight, which needs a paid Apple developer account ($99 a year).
- Free workarounds like AltStore need a computer and stop working every 7 days unless you refresh them.
- Priv is an Android app. An iPhone version would be a full rewrite, and iPhones don't let apps keep recording with the screen locked.

## Uninstalling

Uninstalling Priv **deletes everything in the vault**. Move anything you want to keep out first.

## For developers

Plain Java, no libraries. Build with `build.sh` (tools listed at the top of the script). Changes are in `CHANGELOG.txt`.
