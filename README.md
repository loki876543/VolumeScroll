<h1>
  <img src="fastlane/metadata/android/en-US/images/icon.png" alt="VolumeScroll icon" width="36" height="36" style="vertical-align: middle; border-radius: 8px; margin-right: 10px;" />
  <span style="vertical-align: middle;">VolumeScroll</span>
</h1>

**A small Android app that lets you scroll anywhere using your volume buttons.**

<a href="https://f-droid.org/packages/com.yeapguy.volumescroll">
    <img src="https://f-droid.org/badge/get-it-on.png"
    alt="Get it on F-Droid"
    height="80">
</a>

## Why?

Try this way of scrolling and you might not want to go back!

Possible advantages of page-by-page scrolling:
- Less distracting
- Easier to hold your phone tightly in one hand
- Some research suggests paging may help with attention and information recall

Especially great for reading articles, essays, books and other long-form text content.
Akin to "flipping pages" on physical media.

## Features

- ability to select apps in which volume-scrolling will be enabled
- customizable scroll amount
- invert direction option
- dual-volume-button shortcut toggle
- long-press volume up/down to skip tracks while the folder player is playing (short press still adjusts volume)
- Quick Settings tile
- aesthetic minimalist Material You UI

## Screenshots

<p align="center">
  <a href="fastlane\metadata\android\en-US\images\phoneScreenshots\1.png">
    <img src="fastlane\metadata\android\en-US\images\phoneScreenshots\1.png" width="220"/>
  </a>
  <a href="fastlane\metadata\android\en-US\images\phoneScreenshots\2.png">
    <img src="fastlane\metadata\android\en-US\images\phoneScreenshots\2.png" width="220"/>
  </a>
</p>

## Why Accessibility?

Android does not provide a normal app API for global scrolling in other apps.
Using an Accessibility Service is the only way to do this.

The same service also lets the volume keys control the built-in folder player: a short press adjusts media volume and a long press skips tracks while music is playing. The app doesn't need network permission and you can inspect the code yourself.

### Screen-off track skipping

Android routes volume keys around the accessibility pipeline while the screen is off and the keyguard is showing. On Android 10+ the player uses the system volume-key long-press listener for that case. Android protects it with a development permission, so grant it once over ADB after installing:

```bash
adb shell pm grant loki.WalkersMusic android.permission.SET_VOLUME_KEY_LONG_PRESS_LISTENER
```

Short presses still change the media volume. The two-button random toggle keeps working while the screen is on.

## Build (Developer)

### Requirements

- Android Studio (latest stable recommended)
- Android SDK 36
- JDK 11+

### Build debug APK

```bash
./gradlew :app:assembleDebug
```

## Contributing

Issues and PRs are welcome.
If you report a bug, please include:

- Android version
- device model
- exact repro steps


## License

[MIT](https://choosealicense.com/licenses/mit/)