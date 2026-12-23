<div align="center">
  <img src="docs/screenshots/icon.png" width="104" alt="SceleSync app icon" />
  <h1>SceleSync</h1>
  <p>A native Android companion for SCELE CS UI.</p>
  <p>
    <a href="https://github.com/mugmold/scelesync/releases/latest"><img alt="Latest release" src="https://img.shields.io/github/v/release/mugmold/scelesync?color=e6b85c&label=release" /></a>
    <img alt="Android 12+" src="https://img.shields.io/badge/Android-12%2B-292a2c" />
    <img alt="Kotlin and Jetpack Compose" src="https://img.shields.io/badge/Kotlin-Jetpack%20Compose-292a2c" />
    <a href="https://github.com/mugmold/scelesync/actions/workflows/android.yml"><img alt="Android CI" src="https://github.com/mugmold/scelesync/actions/workflows/android.yml/badge.svg" /></a>
  </p>
  <p><a href="https://github.com/mugmold/scelesync/releases/latest/download/SceleSync.apk"><strong>Download APK</strong></a> &nbsp;·&nbsp; <a href="https://github.com/mugmold/scelesync/releases">Release notes</a></p>
</div>

## Overview

SceleSync is an Android app for students using [SCELE CS UI](https://scele.cs.ui.ac.id/). Check your courses, deadlines, announcements and grades, even when you're offline. Receive notifications when deadlines or grades change.

The app is read-only. Open an activity in SCELE to submit coursework, take a quiz or join a discussion.

## Preview

<div align="center">
  <img src="docs/screenshots/home.webp" width="31%" alt="Home with recent deadlines and announcements" />
  <img src="docs/screenshots/agenda.webp" width="31%" alt="Weekly deadline agenda" />
  <img src="docs/screenshots/courses.webp" width="31%" alt="Enrolled courses" />
  <br />
  <img src="docs/screenshots/deadlines.webp" width="31%" alt="Deadline list with filters and submission status" />
  <img src="docs/screenshots/grades.webp" width="31%" alt="Course grade overview" />
  <img src="docs/screenshots/inbox.webp" width="31%" alt="Notification inbox with grade and deadline updates" />
</div>

<div align="center">
  <img src="docs/screenshots/widget.webp" width="55%" alt="Android home-screen widget with three upcoming deadlines" />
</div>

*Screenshots use fictional coursework and grades.*

## Features

- Browse assignments, quizzes, forums, questionnaires, materials and grades in the course viewer.
- Check submission status, filter deadlines, use the weekly agenda and sync upcoming work to your calendar.
- Get reminders and deadline or grade updates. Set quiet hours, mute individual courses and review the last 30 days of notifications in Inbox.
- Search across courses and revisit saved content offline.
- See your next three upcoming pending deadlines on the home-screen widget.

Background updates target a 15-minute interval, subject to Android's battery and scheduling policies.

## Installation

1. Download **[SceleSync.apk](https://github.com/mugmold/scelesync/releases/latest/download/SceleSync.apk)** on an Android 12 or newer device.
2. Open the APK and allow installation from your browser or file manager if Android asks.
3. Open SceleSync and sign in with your SCELE account.
4. Enable notifications if you want background deadline and grade updates.

To update, install the latest APK over your existing installation. See [GitHub Releases](https://github.com/mugmold/scelesync/releases) for versions and changes.

## Development

Built with native Android, Kotlin, Jetpack Compose, WorkManager, OkHttp and jsoup. Requires JDK 21 and Android SDK 36.

```bash
./gradlew testDebugUnitTest lintDebug assembleDebug
```

See [release documentation](docs/publishing.md) for versioning, signing and automated publishing.
