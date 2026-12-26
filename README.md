# Beacon

**Chat, send an SOS and make voice calls between nearby Android phones, without internet.**

Beacon connects phones directly over Bluetooth and local Wi-Fi. It needs no SIM, account or server, so it keeps working when the mobile network is down, overloaded or out of reach.

[**Download the latest APK**](https://github.com/rahul-bhatt43/beacon/releases) · Android 8.0 or later

<p align="center">
  <img src="docs/chat.png" width="23%" alt="Private chat with text and a voice note">
  <img src="docs/call.png" width="23%" alt="Voice call in progress">
  <img src="docs/sos.png" width="23%" alt="SOS screen with a large SOS button">
  <img src="docs/safety-code.png" width="23%" alt="Safety code for checking who you are talking to">
</p>

> [!WARNING]
> Beacon is an early test version and has not had a security audit. An SOS reaches nearby Beacon users only. **It does not contact emergency services**, so don't rely on it as your only way to get help.

## Features

| | Works over | Private? |
|---|---|---|
| **Everyone nearby**: a group chat with everyone in reach | Bluetooth, Wi-Fi | No, anyone in reach can read it |
| **Private chat** with one person | Bluetooth, Wi-Fi | Encrypted |
| **Voice notes** up to 30 seconds | Bluetooth, Wi-Fi | Encrypted |
| **Voice calls** | The same Wi-Fi or hotspot | Encrypted |
| **SOS** with your location, repeated until you stop it | Bluetooth, Wi-Fi | No, so that anyone can help |

Messages can also travel further than one phone's range. Each phone passes them on, up to 7 hops, and keeps them for up to 24 hours to hand to phones it meets later.

## Install

1. Download the APK from [Releases](https://github.com/rahul-bhatt43/beacon/releases) on each phone and open it.
2. If Android asks, allow your browser or file manager to install apps.
3. Open Beacon, choose a name and allow the permissions it asks for.
4. Keep Bluetooth on. Nearby phones appear in the **Nearby** tab.

Use the same version on every phone. If messages stop arriving while a phone is locked, turn off battery restrictions for Beacon in Android's settings.

### Make a call without internet

1. Turn on the hotspot on one phone. Mobile data can be off.
2. Join it from the other phone, and stay connected if Android warns that there is no internet.
3. Open your private chat, wait for **On the same Wi-Fi**, then tap the phone icon.

## Privacy and security

- There is no server, account, analytics or advertising.
- Android's internet permission is needed even to reach a phone on the same Wi-Fi. Beacon only connects to addresses on its own local network.
- Every message is signed, so it can't be changed on the way without being noticed.
- Private messages and voice notes use HPKE (X25519, ChaCha20-Poly1305). Calls use new X25519 keys each time, with AES-256-GCM.
- People choose their own names. To be sure who you are talking to, tap the shield in a private chat and compare safety codes in person.
- Phones that pass on a private message can't read it, but they can see who is writing to whom.

## Status

Text chat has been tried on real phones. Voice notes, calls and SOS have so far been tested on emulators only. Real-world range, battery use and call quality have not been measured.

Ideas for later: calls without setting up a hotspot (Wi-Fi Aware or Wi-Fi Direct), offline maps, sharing the app from phone to phone, and an iOS version.

## Build it yourself

You need JDK 17, Gradle 8.11.1 and the Android SDK (platform 35). Set `ANDROID_HOME` to your SDK, then run:

```sh
gradle testDebugUnitTest assembleRelease
```

The APK is written to `app/build/outputs/apk/release/app-release.apk`. It is signed with your own debug key, so it can't be installed over a downloaded copy without uninstalling that first, which deletes its chats.

`build.ps1` does the same with a toolchain folder on the author's PC. Change `$tools` in it to use your own.

### Where things are

Paths are inside `app/src/main/java/app/beacon/mesh/`.

| Path | What it does |
|---|---|
| `net/` | Packets, encryption, routing, and Bluetooth and Wi-Fi links |
| `voice/` | Voice notes and calls |
| `data/` | Stored messages and identity keys |
| `ui/` | Jetpack Compose screens |
| `Mesh.kt` | Ties it all together |

Bug reports are welcome in [Issues](https://github.com/rahul-bhatt43/beacon/issues). Please include your phone model and Android version.
