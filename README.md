# Pocket Bridge

Companion APK for Pocket Agents. It exposes a local HTTP bridge on `127.0.0.1:47654` (Bearer token shown in the app) with:

- Accessibility actions: UI tree, tap, swipe, text input, keys, click by text, screenshots, auto-confirm install dialogs;
- app list/launch, open URL;
- shared storage `/sdcard` list/read/write/delete;
- APK installation via PackageInstaller (URL or local path), with `autoConfirm`;
- `/health` and `/install/status`.

No root, no ADB, no third-party automation app. Requires enabling Accessibility, All files access and Install unknown apps once.
