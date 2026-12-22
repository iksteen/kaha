# Kaha

An Android music player for a [Kahawai](https://kahawai.net) hub.

- **Continue listening**: albums you left partway, each at its exact track and
  position, whatever you played since.
- **Rediscover**: albums you used to play and have not for months, then ones you
  have never played. The hub picks a new set each day; the dice picks another.
- **Quality you choose**, separately for Wi-Fi, mobile data and downloads: the
  original file, or Opus from 320 down to 96 kbit/s, converted by the hub as you
  listen. Now Playing shows what the hub really sent.
- **Gapless** either way, with album or track ReplayGain.
- **Offline**: download albums or whole artists. What was streamed is kept too,
  up to a limit you set. Listening is reported when the hub is back in reach.
- **Android Auto**, with voice search.

History and album positions live on the hub, so they survive a reinstall and
follow you to another phone. The library index lives on the phone, so browsing
and searching need no connection.

## Build

JDK 17 and the Android SDK (platform 37).

    ./gradlew assembleDebug            # app/build/outputs/apk/debug/
    ./gradlew testDebugUnitTest        # rules, sign-in, token refresh
    ./gradlew lintDebug

On an emulator or a device you can spare (Gradle uninstalls the debug app
afterwards):

    ANDROID_SERIAL=emulator-5554 ./gradlew connectedDebugAndroidTest

That includes `GaplessTest`, which plays three cuts of one sweep and compares
what comes out sample by sample. Run it before changing the Media3 version.

Release builds come out unsigned; signing needs a key of your own.

## Android Auto

A build that did not come from a store shows up in the car only after enabling
*Unknown sources*: in Android Auto's settings, tap the version ten times for
developer mode, then open *Developer settings* from the menu.

## Layout

- `data/`: the hub's API, sign-in, the Room index, sync and listening reports.
- `play/`: the player service, where audio comes from, gain, downloads, and the
  browse tree a car sees.
- `ui/`: Compose screens.

## License

Copyright 2026 Ingmar Steen. Kaha is licensed under the [Apache License 2.0](./LICENSE).

The Outfit typeface is under the [SIL Open Font License](./licenses/Outfit-OFL.txt).
