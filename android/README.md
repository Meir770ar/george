# George for Android

The phone side of George: its eyes, hands, ears and mouth. The Mac does the thinking. What
the two say to each other is in [PHONE.md](../PHONE.md).

Android 12 or later. The phone and the Mac talk over the same Wi-Fi. To use George away from
home as well, put Tailscale on both. Either way George encrypts what they say himself.

## Install

1. Get `dist/george.apk` onto the phone and open it. Allow the app you opened it from to
   install unknown apps when Android asks.
2. If Samsung's **Auto Blocker** stops it: Settings > Security and privacy > Auto Blocker,
   switch it off, install, and switch it back on.

## Pair

George's first steps lead through it: in George on the computer, Settings > Phone > Pair a phone,
then Scan the code. The phone's own camera app can open the code as well, and the address and
the 16 characters can be typed in. Either way George shows which computer it is and asks: check
that the numbers are the ones on its screen.

If it can't get through he says what's likely. One that's easy to miss is a filter or a firewall
on the computer that has to allow George, port 7430, in both directions.

After that the phone finds the Mac by itself: at the address that worked last, at the others
the Mac has told it, and by looking for it on the local network. Wherever it finds one, only
the Mac that has this phone's key gets any further.

## Permissions

Asked for one at a time, each can be skipped, and what's missing stays in sight on the main screen
and in the settings there.

1. **Accessibility** (see the screen, tap, the bar over other apps). An app that isn't from a
   store is held back at first: after the first try at the switch, Settings > Apps > George > ⋮ >
   **Allow restricted settings**. George shows the way, and comes back by himself once it's on.
2. **Microphone**.
3. **Notifications**, for the quiet one that shows the connection and has a Stop button.
4. **Battery**: let it always run in the background.

The camera is asked for only when Scan the code is pressed.

Android's Advanced Protection mode, if it's on, may not allow any of this.

## Use

George over other apps is one small bar under the middle of the status bar. Hold it and talk; let
go to send, or slide far away first to cancel. Tap it to choose whether requests are for the phone
or the computer, to have him listen with nothing held, and to start a new chat. It grows to show
that he's listening, what he's doing, what he says (two lines at a time, along with his voice) and
what he asks, and shrinks back. Its X stops the work and the voice at once, with or without the
computer, and ends the conversation. A dot in it says the state: green waiting for his name, red
listening (or, at rest, that he can't: the microphone isn't allowed), violet at work, grey not connected.

**"Hey George"**, off until it's turned on (it's offered in the first steps): the microphone stays
open while the screen is on and unlocked and the computer is connected. What's said is cut into
sentences on the phone and written down on the computer, with a model of its own; what isn't for
George is forgotten. He goes back to waiting after 20 quiet seconds. Other apps that need the
microphone, and calls, get it. With it on, the bar can be hidden at rest, in the settings.

**New versions**: the computer tells of them. The app says so once in a notification, and in a line on
its main screen and in the settings. Update opens George's page on GitHub in the browser; the app
downloads and installs nothing itself.

**Chats** are kept on the computer. The app's main screen is the open one, and the others are in the
panel at the side. What's said over other apps goes to the one that's open, or was used last.
Nothing of them is written to this phone's storage.

**Asked for at the computer**, to be done here: the phone asks first, once or always for that
computer. "Always" is in the settings, and is forgotten when the computer is disconnected.

## What the phone decides by itself

All of it is in `core/`, has no Android in it, and is tested:

- `Gate`: commands only within 10 minutes of a request for the phone made here, or of a yes
  pressed here. Stop and touch. A yes is good for 10 seconds and one press.
- `Risk`: which buttons send, pay, buy, transfer, publish, delete or uninstall, by their
  names in Hebrew and English. `Look`: finding and naming what's under a point.
- `Guests`: requests begun at the computer, which wait for a yes pressed here.
- `Talk`, `Cutter`: talking with nothing held. A spoken yes agrees to nothing strict.
- `Updates`: which newer version to tell of, and that its address is George's own page.
- `Chats`: what the computer told of them, and which one a request belongs to.
- `Private`: banks, wallets, password managers; password fields. New ones go in the list there.
- `Commands`: puts these together for every command.
- `Handshake`, `HostPolicy`, `Invitation`: who the phone talks to. `Seal`: what they say,
  encrypted, with nothing replayed, reordered or changed.

Names are all there is to go by. A button with no name, or in an app that draws its own screen
(games, some cross-platform apps), can't be recognized by the phone.

## Build

    export JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home
    ./gradlew testDebugUnitTest lintRelease assembleRelease
    cp app/build/outputs/apk/release/app-release.apk dist/george.apk

`local.properties` has to say where the Android SDK is (`sdk.dir=...`). The release is signed
with the key in `~/.george/android`, which isn't part of the project. Keep a copy of that
folder somewhere safe: without it, an update can't be installed over this version.

## Try it without the Mac

`tools/fake_mac.py` plays the Mac's part; run it with `--help`. It listens on this Mac only,
unless it's given `--lan`. While the real George is running, give it another `--port`. The tests run the app's own
connection code against it. The `debug` and `trial` builds can also reach it at 127.0.0.1
(after `adb reverse tcp:7430 tcp:7430`); the release only talks to private addresses
(10/8, 172.16/12, 192.168/16) and Tailscale's (100.64/10). `trial` is the release, shrunk the
same way, with only that difference. An emulator has this Mac at 10.0.2.2, which the release
can reach too: `--link-host 10.0.2.2`.

## When moving to targetSdk 37

Android 17 blocks the local network for apps that target it: declare and ask for
`ACCESS_LOCAL_NETWORK` then, for connecting over Wi-Fi and for finding the Mac. While the app
targets 36, `INTERNET` is enough, and Android asks that it not be declared.
