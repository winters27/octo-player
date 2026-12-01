# Octo on native Wayland (opt-in build)

The full Octo desktop player, hosted directly on Wayland with Kotlin Desktop Toolkit 0.0.90, EGL/OpenGL ES and Skia, without XWayland. It reuses the desktop app's library, search, server connection, audio engine, full player and mini player; only the window host is its own. Contributed by VibeProgramm.

It is not part of Octo's releases and does not update itself. Linux x86_64 only.

## Opt-in Wayland build

The module is in the build only when asked for:

```sh
./gradlew -Poctowayland=true :desktop-wayland:test :desktop-wayland:packagePortable
```

Without `-Poctowayland=true` Gradle does not see `desktop-wayland` or `wayland-probe`, and the JetBrains repository they need is not consulted.

It builds and runs on JDK 25, like the desktop app. The portable package is `desktop-wayland/build/distributions/Octo-Wayland-<version>-linux-x64.tar.gz`; extract it and run `./Octo-Wayland/octo-wayland`.

Needed at run time: a Wayland session, hardware EGL/OpenGL ES (software renderers are refused), glibc 2.39 or newer, ALSA/PulseAudio/PipeWire, libxkbcommon, libwayland-client and libwayland-egl, libsecret, and the desktop's `xdg-desktop-portal` for file windows. The launcher unsets `DISPLAY`.

**F11** is full screen and **Ctrl+M** the mini player. It uses the usual Octo profile and single-instance lock, so close another Octo first, or try it with a separate profile:

```sh
OCTO_PROFILE_DIR="$HOME/.local/share/octo-wayland" ./Octo-Wayland/octo-wayland
```

## How it differs from the desktop app

- The compositor places windows: the mini player has no pin, no "Keep it above other windows", and no system title bar choice. Use the compositor's window menu or rules.
- There is no tray. Switching between the full and mini player makes a new window; playback carries on.
- Its runtime image (`makeRuntime`'s module list) and heap flags are its own and can differ from the desktop installers'. The graphics card cache cap is shared: both read `octo.gpuCacheLimit` from `gradle.properties`.
- Validated by its contributor on KWin with AMD Mesa. GNOME, Intel and NVIDIA drivers, monitor hotplug, suspend and screen readers are not validated.

Native logs go to `$XDG_CACHE_HOME/octo/wayland/native.log` (normally `~/.cache/octo/wayland/native.log`).

## Checks

`check/run-native.sh` runs `check/native-session.py` against an isolated two-output KWin compositor with a local Subsonic fixture: typing and input methods, the clipboard both ways, file drops, sign-in, streaming with an advancing clock, full and mini player switching, and portal file windows. It needs ext-data-control and its protocol XML; set `FAKE_INPUT_XML`, `INPUT_METHOD_XML` and `DATA_CONTROL_XML` if the protocol files are elsewhere. `OCTO_CHECK_WIRE=1` adds the player's Wayland protocol trace.

To check an extracted bundle from the repository root:

```sh
OCTO_WAYLAND_LAUNCHER=/absolute/path/Octo-Wayland/octo-wayland \
OCTO_CHECK_OUT="$HOME/.cache/octo-player-ci/native-acceptance" \
bash desktop-wayland/check/run-native.sh
```

KDT 0.0.90 closes its Wayland connection before EGL during `Application.close()`, which crashes Mesa 25 in `eglTerminate`. The player keeps its one `Application` until the process exits; windows, audio and settings are closed first. Revisit this when KDT is updated.
