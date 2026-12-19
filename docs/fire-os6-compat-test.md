# Fire OS 6 compatibility experiment (v0.11.0)

This is a test-only branch. Build the debug APK; its application ID is
`l11.hamenu.tv.compat`. It has its own settings and MQTT identity. Do not
replace the upstream release APK with this build or transfer its signing keys.

In the TV setup screen select **Mode: Compatibility** / **Betriebsmodus: Kompatibel**.
The app starts an independent foreground service for Home Assistant and MQTT.
The service can be enabled even if no accessibility service is bound.
It resumes the selected mode at boot where the OS allows it; screen-off behavior
remains unchanged (HA disconnects until screen-on).

Configure the new installation using its own QR code. Check HA and MQTT before
granting any additional permission. Global remote key interception is intentionally
unavailable in compatibility mode.

Optional: grant the standard display-over-other-apps permission using the
setup button if the device provides the permission screen. This uses a normal
application overlay, not an accessibility overlay. If granted, menu, camera,
doorbell and notification overlays may be tested. If the OS denies the permission,
connections must still work without popups. UI inside an open overlay uses DPAD
and Back.

With ADB connected, the shell-only test actions are:
```sh
adb shell am broadcast -a l11.hamenu.tv.compat.TEST_MENU
adb shell am broadcast -a l11.hamenu.tv.compat.TEST_RING
adb shell dumpsys activity services l11.hamenu.tv.compat
adb shell logcat -d -s HAMenu
```

Return to Standard mode using the same button. The original accessibility-based
mode still requires its usual permission. Debug builds intentionally do not
self-update. This experiment does not bypass the Fire OS accessibility allowlist.
Live device verification remains pending.
