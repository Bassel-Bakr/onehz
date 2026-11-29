# OneHZ Direct (no-Shizuku build)

This fork of OneHZ controls the refresh rate without Shizuku. After a one-time setup it needs
no ADB session, so Developer options can be turned off for good.

## Setup (once)

1. Install the APK. It uses its own app ID (`io.github.nevesz.onehz.direct`), so it can sit
   next to the original OneHZ. Turn the original off so the two don't fight over the rate.
   Profiles can be moved with Settings → Backup.
2. On Xiaomi/POCO, enable Developer options, then **USB debugging** and
   **USB debugging (Security settings)**.
3. From a PC, run:

   ```
   adb shell pm grant io.github.nevesz.onehz.direct android.permission.WRITE_SECURE_SETTINGS
   ```

4. In OneHZ Direct, tap **Open accessibility settings** and turn the service on. If the switch
   is greyed out: App info → ⋮ → **Allow restricted settings**, then try again.
5. Optional, for video mode: allow **notification access** (OneHZ Direct reads only media
   playback state and unbinds right away, so it never receives notifications).
6. Turn Developer options off. The permission and the service survive reboots.

## What changed from upstream

| Upstream (Shizuku UserService) | This build |
| --- | --- |
| `settings put` via a shell process | `Settings.Secure/Global.putString` with WRITE_SECURE_SETTINGS |
| `getevent` raw touch stream | 1×1 accessibility overlay with `FLAG_WATCH_OUTSIDE_TOUCH` (one `ACTION_OUTSIDE` per new gesture) |
| Real touch UP | Synthesized 500 ms after the last DOWN, extended by `TYPE_VIEW_SCROLLED` while content moves |
| Task-stack listener | `TYPE_WINDOW_STATE_CHANGED`, filtered to real Activities |
| `dumpsys media_session` / `audio` / `media.resource_manager` | `MediaSessionManager` + `AudioManager.getActivePlaybackConfigurations()` |

## Limitations

- **HyperOS only.** Samsung's route writes non-public System keys, which Android blocks for
  normal apps. Samsung devices are refused at the compatibility check.
- **Sleep (forced Doze) is removed.** It needs `cmd deviceidle`, which only shell can run.
- **No PiP video detection.** PiP windows are invisible without window-content access.
- **Video vs music** is approximated by the audio content type instead of the decoder list.
  When in doubt it treats playback as video, so video never sticks at a low rate.
- The accessibility service never reads window content (`canRetrieveWindowContent=false`).
