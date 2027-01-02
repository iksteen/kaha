# Kaha

An Android music player for a [Kahawai](https://kahawai.net) hub.

- **Continue listening**: albums you left partway, each at its exact track and
  position, whatever you played since.
- **Rediscover**: albums you used to play and have not for months, then ones you
  have never played. The hub picks a new set each day; the dice picks
  others, starting with ones you have never played.
- **Quality you choose**, separately for Wi-Fi, mobile data and downloads: the
  original file, or Opus from 320 down to 96 kbit/s, converted by the hub as you
  listen. Now Playing shows what the hub really sent.
- **Gapless** either way, with album or track ReplayGain.
- **Offline**: download albums or whole artists. What was streamed is kept too,
  up to a limit you set. Listening is reported when the hub is back in reach.
- **Android Auto**, with voice search.
- **An address for home**: the hub's local address on your own Wi-Fi, its public
  one everywhere else, under one sign-in. See below.

History and album positions live on the hub, so they survive a reinstall and
follow you to another phone. The library index lives on the phone, so browsing
and searching need no connection.

## Two addresses

*Settings > Hub address* takes the address that works anywhere, and optionally
another for one Wi-Fi network. *Test* tries both from where you are. Either can
be saved without: many routers do not let you use the public one from inside.

Android names a Wi-Fi network only to an app that has precise location, while
location is switched on. So Kaha asks for that when you set up the second
address, and never otherwise. With location allowed only while the app is in use,
joining your Wi-Fi with Kaha off screen leaves the public address in use until
you open the app; allowed all the time, Kaha switches by itself. The same screen
offers both, and the way to take either back. Kaha asks Android for the name of
the network, and never for where you are.

## Build

JDK 17 and the Android SDK (platform 37). Kaha runs on Android 8.1 and later.

    ./gradlew assembleDebug            # app/build/outputs/apk/debug/
    ./gradlew testDebugUnitTest        # rules, sign-in, token refresh
    ./gradlew lintDebug                # warnings are errors

On an emulator:

    ./gradlew assembleDebug assembleDebugAndroidTest assembleRelease
    ANDROID_SERIAL=emulator-5554 tools/device-test.sh

That includes `GaplessTest`, which plays three cuts of one sweep and compares
what comes out sample by sample, and starts the minified release build. GitHub
runs all of this for every push and pull request, on Android 8.1 and 16: see
[`build.yml`](.github/workflows/build.yml).

## Release

The version is in `gradle.properties`. Change it, commit that to `master`, and tag
the commit with `v` and the same version:

    git tag v1.2.3-rc.1 && git push origin master v1.2.3-rc.1    # a candidate, shown as a pre-release
    git tag v1.2.3 && git push origin master v1.2.3              # the release

[`release.yml`](.github/workflows/release.yml) first checks that the tag matches
the version and is on `master`. Then it tests and builds, and once approved it
signs and publishes.

`tools/release.sh` builds and signs one here. That needs the private key in
`.signing/kaha-private.pem`, which git ignores; its public half is
`keys/release-certificate.pem`. Android only updates an installed app with a
build signed by the same key, so keep a backup. For builds of your own, remove
the certificate and run `tools/release.sh new-key`.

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
