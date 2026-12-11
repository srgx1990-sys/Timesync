# Timesync isolated touch diagnostic

This branch is for temporary testing only. It builds two separate APKs:

- **Timesync Diagnostic** (`com.timesync.autoclicker`): uses the existing AccessibilityService to send one diagnostic gesture.
- **Touch Receiver** (`com.timesync.touchreceiver`): an independent foreground app that records ACTION_DOWN/ACTION_UP, raw screen coordinates, local coordinates, pressure, elapsed time, Android version, device model, display pixels, and density.

The normal Timesync branch/APK is not changed by this diagnostic branch.

## Install and prepare

1. Download and install both APK artifacts from the latest successful workflow run.
2. Open Timesync Diagnostic and enable its Accessibility Service in Android Settings.
3. If testing saved T1/T2 marker resolution, ensure the HUD/marker coordinates have already been configured. The receiver is only a test surface; it does not launch a shopping app or run WAR/SPAM.
4. Keep the device in the same orientation and display/DPI configuration during one comparison set.

## Run tests

1. Open **Timesync Diagnostic**.
2. Tap **UJI RAW • TENGAH LAYAR**. The receiver opens, then Timesync sends one gesture to the physical display center.
3. Return to Timesync Diagnostic and repeat with **UJI T1 • KOORDINAT TERSIMPAN**.
4. Repeat with **UJI T2 • KOORDINAT TERSIMPAN**.
5. In Touch Receiver, confirm that a new ACTION_DOWN and ACTION_UP were recorded at the expected coordinates.
6. To copy the report, tap the bottom-left area labelled **SALIN LAPORAN**. Paste the clipboard contents into the diagnostic conversation.

Each test is one-shot. It does not start a schedule, repeat loop, WAR, or SPAM.

## Interpreting evidence

- **dispatch rejected / exception**: the request did not enter the Android gesture pipeline.
- **callback cancelled**: Android began processing but cancelled the gesture.
- **callback completed + receiver ACTION_DOWN/ACTION_UP**: the receiver confirms delivery and records the actual coordinates.
- **callback completed without receiver events**: Android callback alone is insufficient; investigate foreground window, overlay interception, or delivery behavior.
- **receiver events at different coordinates**: compare raw coordinates with the requested/saved coordinate and display metrics.

A successful GitHub Actions build/unit test is not proof of physical-device delivery. Final validation must be run on the Xiaomi 15T Pro.