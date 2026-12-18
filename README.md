<img align="left" width="80" height="80"
src=".github/repo_icon.png" alt="App icon">

# DriftLock

**DriftLock** is a free and open-source keyboard for Android 8.0+ devices,
developed by Dennis Bassy (TheStealth). It aims at being modern,
user-friendly and privacy-respecting, with a focus on an adaptive touch
correction that learns per-user where someone actually taps versus where a
key is visually drawn, and adjusts key recognition accordingly without
moving the layout itself.

## What this project is about

DriftLock is not meant to be a keyboard built from scratch — it is a
deliberate rework of its base project (see "Attribution" below), focused on:

- **Adaptive touch correction**: per-character offset learning between the
  actual touch point and the visual key center, applied through a dynamic,
  distance-based key resolver instead of fixed hitboxes.
- **Autocorrect for German and English**: frequency-ranked dictionaries,
  edit-distance based spelling suggestions, and automatic word replacement
  on space/punctuation, with undo via backspace.
- **Cursor scrubbing**: replacing the space-bar language switch gesture with
  a press-and-drag cursor scrubber — holding the space bar and dragging left
  or right moves the cursor in that direction, with speed scaling by drag
  distance.
- **Translation feature**: an in-keyboard translation bar/input similar to
  other keyboard apps, allowing quick translation without leaving the
  current app.

## Highlighted features
- Integrated clipboard manager / history
- Advanced theming support and customization
- Integrated extension support (still evolving)
- Emoji keyboard / history / suggestions
- Autocorrect for German and English (in progress)

## Screenshots

<p>
  <img src=".github/screenshots/keyboard-layout.png" width="280" alt="DriftLock keyboard layout">
  <img src=".github/screenshots/word-suggestions.png" width="280" alt="DriftLock word suggestions with raw typed word shown first">
</p>

## License

```
Copyright 2020-2026 The FlorisBoard Contributors
Copyright 2026 Dennis Bassy (TheStealth) / DriftLock

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
```

## Attribution

DriftLock is based on FlorisBoard, created and maintained by the
FlorisBoard contributors, licensed under the Apache License 2.0. Many
thanks to the original authors for the base this project builds on.
