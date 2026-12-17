# Diffuse Reborn

Diffuse Reborn is an Android live wallpaper that transforms the album artwork of whatever music is playing into a fluid, audio-reactive GPU shader background, paired with a minimalist **Liquid Glass** control interface.

## Renderer Styles

All 10 GPU AGSL (`RuntimeShader`) styles run on Android 13+ with RGBA_F16 blurred album fields, smooth per-fragment track crossfading, sub-LSB dithering (zero banding), audio beat/treble pulse, and distinct Canvas fallbacks on Android 11–12:

- **OG Diffuse** — Faithful blurred album wash reshaped by animated FBM domain warp.
- **Mesh Aura** — Orbiting chromatic Gaussian light pools that melt together like backlit silk.
- **Liquid Glass** — Sculpted 3D normal-mapped glass swells with RGB chromatic dispersion and studio sheen.
- **Aurora Silk** — Flowing northern-lights satin curtains over deep OLED velvet troughs.
- **Fluted Glass** — Architectural cylindrical glass ribs refracting drifting album light.
- **Molten Marble** — Triple-warped suminagashi ink folds traced with luminous mineral veins.
- **Prism Ripples** — Three orbiting acoustic wave emitters with analytical refraction and glistening crests.
- **Caustics** — Dual-layer Voronoi underwater light webs dancing over crystal color pools.
- **Solar Eclipse** — Moody OLED glowing corona ring and radial flares around a dark velvet core.
- **Silk Contours** — Layered topographic elevation terraces traced by smooth glowing contour filaments.

## Interface & Controls

- **Liquid Glass Minimalism**: Achromatic translucent glass cards over a softly blurred live GPU backdrop (`RenderEffect` on Android 12+), organized into four floating tabs (**Styles**, **Tune**, **Overlays**, **System**) with a sliding crystal droplet indicator.
- **Interactive Preview**: Swipe left/right on the showcase lens or enter **Full-Screen Peek Mode** (60 fps unobstructed preview) from any tab; tap anywhere to test beat pulse.
- **Now Playing Capsule**: Live track details, album palette swatches, and inline playback controls (`previous`, `play/pause`, `next`).
- **Quick Vibes & Fine Tuning**: One-tap moods (**Balanced**, **Vivid**, **Dreamy**, **OLED Deep**, **Eco Battery**), tap-to-reset slider value pills, **Ink Trails**, optional centered album art & now-playing overlay, app allow/block lists, and JSON presets.

## Battery Architecture

- **Pocket / screen-off sleep**: `MusicListenerService` defers bitmap scaling and palette extraction while neither the wallpaper nor the app is visible, and uses a fast 16-sample artwork fingerprint to eliminate redundant Binder bitmap work.
- **Auto-sleeping audio & LTPO pacing**: `Visualizer(0)` automatically releases 1.5 s after playback pauses; paused & settled screens drop to 24 fps via `surface.setFrameRate()` (letting LTPO OLED displays drop to 24 Hz), and 0% motion enters zero-GPU static idle sleep.
- **Thermal & low-battery guards**: Responds to Android OS Battery Saver, `ACTION_BATTERY_LOW`, and `PowerManager.OnThermalStatusChangedListener`.
- **Lean GPU pipeline**: 256 px L2-cache-resident RGBA_F16 color field, zero-VRAM GPU `RadialGradient` vignette, single-call batched film grain, vectorized 4-corner SIMD noise, and CPU-precomputed per-frame trigonometric uniforms.

## Requirements & Build

- **Min SDK**: 30 (Android 11+) · **Target / Compile SDK**: 36 · **JDK**: 17+

```bash
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

Debug APK output: `app/build/outputs/apk/debug/app-debug.apk` (also published automatically as a GitHub Actions artifact on every push to `main`).

## Project Layout

```text
app/src/main/java/com/gushypushy/diffusereborn/
  RenderStyle.kt              10 AGSL shader styles, precomputed uniforms & Canvas fallbacks
  DiffuseFieldBuilder.kt      Shared thread-safe RGBA_F16 Kawase blur & Rec.709 color filter
  DiffuseWallpaperService.kt  Battery-optimized live wallpaper engine & audio visualizer
  MusicListenerService.kt     Event-driven media session / notification metadata & palette
  MainActivity.kt             Minimalist Liquid Glass settings UI & Full-Screen Peek mode
  StyleEmblemView.kt          Custom optical micro-emblems for the style grid
  InkTrails.kt                Touch-reactive home screen color ribbon
  PreferenceCompat.kt         Defensive legacy SharedPreferences readers
  ClassicActivity.kt          Minimalist classic Diffuse settings screen
app/src/main/java/DiffusePreviewView.kt  Live GPU AGSL preview view used in MainActivity
```
