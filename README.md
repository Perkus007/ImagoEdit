# ImagoEdit 3.1.4 Pre-release

[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](https://www.gnu.org/licenses/gpl-3.0)
[![Android 11+](https://img.shields.io/badge/Android-11%2B-3DDC84.svg)](#requirements)

A **multi-layered**, **raster** image editor for Android. An alternative to Photoshop.
No ads, no analytics, and no internet access required. Open source (GPL-3.0).

**[Download the latest APK](https://github.com/Perkus007/ImagoEdit/releases/latest)** · Select the `.apk` file under **Assets**.

- Up to **100 MP** canvases, **16 000 px** per side.
- Layers with blend modes; Area selection with multiple modes; Drawing; Clone stamp; Healing brush; Eraser; Blur brush; Adding text; Transparency transitions; Cropping; Fill; Stroke; Resizing; Moving layers on the canvas; Layer warping; and other tools.
- Image corrections and effects: brightness, contrast, sharpness, grain, saturation, temperature, shadows/highlights, levels, color balance, tint, replace color, Gaussian and directional blur, shadow, glow and other things.
- [Per-layer color management](#color-management) across all editing tools and the color palette.
- Export to **PNG**, as well as **JPEG**, **WebP**, and **AVIF** with quality settings.
- **PSD** import and export.

![Editor with layers. Certain interface menus](docs/screenshots/editor.webp)

## Contents
- [Screenshots](#screenshots)
- [Features](#features)
- [Limits](#limits)
- [Requirements](#requirements)
- [Download](#download)
- [Connect the project folder](#connect-the-project-folder)
- [Where files are stored](#where-files-are-stored)
- [Known limitations](#known-limitations)
- [How it works](#how-it-works)
- [Contributing](#contributing)
- [Third-party](#third-party)
- [License](#license)

## Screenshots
<p align="center">
  <img src="docs/screenshots/projects.webp" width="49%" alt="Project list">
  <img src="docs/screenshots/export.webp" width="49%" alt="Export">
</p>
<p align="center">
  <img src="docs/screenshots/styles_and_some_menus.webp" width="49%" alt="Selection styles and menus for certain tools">
  <img src="docs/screenshots/selection_menu_and_slider.webp" width="49%" alt="Selection menu. Slider">
</p>
<p align="center">
  <img src="docs/screenshots/selection_transformation.webp" width="49%" alt="Selection transformation">
  <img src="docs/screenshots/moving_layers.webp" width="49%" alt="Moving and transforming individual layers">
</p>
<p align="center">
  <img src="docs/screenshots/text.webp" width="49%" alt="Text">
  <img src="docs/screenshots/color_correction.webp" width="49%" alt="Color correction">
</p>
<p align="center">
  <img src="docs/screenshots/transition.webp" width="49%" alt="«Transition» tool">
  <img src="docs/screenshots/layer_overlays.webp" width="49%" alt="Layer blending mode">
</p>
<p align="center">
  <img src="docs/screenshots/stamp.webp" width="49%" alt="Stamp">
    <img src="docs/screenshots/drawing.webp" width="49%" alt="Drawing">
</p>
<p align="center">
  <img src="docs/screenshots/eraser.webp" width="49%" alt="Eraser">
  <img src="docs/screenshots/blur.webp" width="49%" alt="Blur Tool">
</p>

## Features

### Projects
- Tap the funnel icon in the main menu’s top bar to sort projects by last edit date, name or total file size in either direction.
- New project with a set canvas size (aspect-ratio lock), or a project made from an image.
- **Import as is** adds one or more images to a new or existing project, each on its own layer.
- **Import with reduced resolution** lets you resize a single image before import while keeping its aspect ratio.
- **Import folder** adds images from the selected folder to a new or existing project. It skips subfolders and PSD files.
- Import and export PSD files.
- Opens images from other apps: **Open with** and **Share.**
- Automatic project saving in the event of a crash. Recovery upon restart.

### Layers
- Add an empty layer, duplicate a layer or make a layer from the selection.
- Show, hide or delete layers and adjust opacity from 0 to 100%.
- Press and hold a layer to reorder it. Drag near the top or bottom of the list to scroll automatically.
- Open **Information → Selected layer** to check transparency, file and color details, EXIF metadata and memory usage. Switch layers without closing the dialog.
- Blend modes: Normal, Darken, Multiply, Lighten, Screen, Overlay, Soft Light, Difference, Exclusion, Color.
  They work the same on the canvas, in merged layers and in exported images.
- Merge with the previous layer, merge visible layers or merge all layers.
- **Add image** puts a photo onto a new layer and opens the Move tool on it.

### Color management
Each layer can have its own RGB color profile. The first layer of a blank project uses
**Display P3** by default. New empty layers inherit the selected layer’s color profile.

All editing tools and the color palette use
the selected layer’s color space. When you switch layers, the palette updates to match.

On supported devices, ImagoEdit uses Android’s wide color gamut mode to display colors
beyond sRGB on the canvas and in the palette.

When merging layers, using **Copy from visible layers** or exporting a file, ImagoEdit
chooses the profile with the widest color gamut among the layers involved. For example,
merging an sRGB layer with a Display P3 layer produces a Display P3 layer.

### Selection
- Styles: **Square** (corner radius, custom size or 1:1), **Circle** (custom size or 1:1), **Lasso**, **Polygon** (with the footsteps of history), **Magic wand** (tolerance 0–255, contiguous or every matching pixel), **Brush**.
- Modes: new, add, subtract.
- Menu: select all, deselect, select a layer's pixels, invert
- **Transform selection**: expand or shrink the edge, blur, smooth the outline, move, scale and rotate the selection itself.
- **Moving the selected area**: click in the center and drag in the desired direction.
- Brushes, eraser, stamp, and paint fill within a selected area, including soft edges.

### Edit menu
ImagoEdit’s clipboard holds the last item you cut or copied. You can paste it into the same project or another one.

- **Cut** copies the selected pixels to the clipboard and removes them from the active layer. Without a selection, it cuts the entire contents of the layer.
- **Copy** copies the selected pixels or the entire active layer if there’s no selection. The original stays unchanged. The layer’s opacity setting doesn’t affect the copy.
- **Copy from visible layers** copies the selected area as it appears on the canvas, including layer opacity, masks and blend modes. Without a selection, it copies the combined image. Hidden layers are excluded.
- **Paste** opens the **Move** tool with the clipboard contents on a new layer above the active one. The image keeps its original position if it fits on the canvas. Otherwise, it starts centered.
- **Clear** removes the selected pixels or empties the active layer if there’s no selection. It keeps the layer and leaves the clipboard unchanged.
- **Extract** keeps only the selected pixels on the active layer and removes everything outside the selection. It requires a selection.

### Painting and retouching
- **Drawing**: size, hardness, flow, opacity.
- **Eraser**: the same settings. It writes a mask, the layer's pixels stay unchanged.
- **Stamp**: clone from a source point that keeps its offset, with a live preview.
- **Healing brush**: clones texture and blends it into the surrounding color and light.
- **Blur** applies Gaussian blur along the stroke, with adjustable brush size, hardness, and blur strength.
- Brush size is set in screen units: zoom in for finer strokes.
- **Edge-aware** mode (Drawing, Eraser, selection Brush): a stroke stays in the area under the brush center and stops at contrasting edges.
  Tolerance and limit are adjustable; your own strokes don't count as edges.
- Color: hue/saturation/lightness/opacity sliders, color preservation, eyedropper with a magnifying glass.

### Move and transform
- Move, scale and rotate a layer, or only its selected part, with handles.
- Mesh deformation with 13 control points: freely move corners, bend edges and warp the interior of the image, with a live preview.
- Flip horizontally and vertically.
- Exact values: X, Y, width, height, angle and opacity, entered with the built-in number pad.
- Aspect ratio locking, snapping to canvas edges, rotation with precise degree adjustment, and accurate 1-pixel movement.
- Double-tap the canvas to fit the image into it, centered. Double-tap again to return the image to its original size, also centered.
- Separate Undo/Redo inside the tool (100 steps)

### Text
- Multi-line text rendered into a new layer above the active one
- Fonts: the system default, the bundled Caveat, Handjet, Roboto Slab and Tiny5, your own fonts (`.ttf`, `.otf`, `.ttc`) and a Favorites tab.
- Alignment, size, letter spacing, line spacing, slant angle,
  weight on variable fonts, color, opacity and rotation.
- Mesh deformation with 13 control points.
- Double-tap the canvas to fit the text into it, centered. Double-tap again to return the text to the size it started with, also centered.

### Fill / Stroke
- **Fill**: fills the selection with color, or the entire canvas when there is no selection.
  If the selection covers only part of the canvas, the fill is created on a separate layer
  directly above the selected layer. A whole-canvas fill is applied to the selected layer.
- **Stroke**: outlines the selection or, if there’s no selection, the visible pixels of the active layer.
  When you confirm, the stroke appears on a new layer directly above the active layer.
  - **Position** — place the stroke inside, outside or centered on the outline.
  - **Corners** — rectangles and drawn polygons have sharp corners by default.
    For rectangular images and selections with sharp corners, you can round the stroke’s corners while keeping its width uniform.

### Transition
- Fades the layer's opacity: **Linear** between two points, or **Radial** from the center of a circle or ellipse to its edge.
- Opacity of each end 0–100 %, invert, snapping to the canvas center, middle lines, corners and side midpoints.
- Separate Undo/Redo inside the tool.

### Snapping and visual guides
Turn on snapping in the tool's controls to see the guides while you drag.

- **Move, Transform selection, and Text:** After the object starts moving, a crosshair appears at its starting center. The object's center snaps to either line independently, so you can move it straight across or up and down. Move farther from a line to break away.
- **Rotation:** When you drag the rotation handle, a crosshair shows the point the object rotates around.
- **Canvas alignment:** A crosshair appears at the center of the canvas when an object, the crop frame, or a transition marker snaps to a canvas centerline. This works in both **Linear** and **Radial** transitions.
- **Radial transition:** Drag the whole transition to reveal a crosshair at its starting center. The center marker snaps to either line, making it easier to move the circle or ellipse along one axis.

The guides invert the colors underneath them and disappear when you lift your finger. The next drag uses the object's new starting position.

### Corrections and effects
- **Invert**, **Black & white**, **Saturation**, **Brightness**, **Contrast**, **Sharpness**, **Grain**, **Temperature**, **Shadows/Highlights**, **Levels**, **Color balance**, **Tint**.
- A pulsing yellow glow in the upper-right corner of a correction tile indicates that at least one setting differs from its default. The glow disappears when you reset all settings for that correction.
- **Levels** lets you adjust the black point, white point and midtones (gamma) on the upper slider and set the output range on the lower slider. Adjust RGB as a whole or fine-tune red, green and blue individually. Reset the selected channel or all four sets of controls at once. You can combine Levels with other corrections.
- **Correction templates**: save and reuse a complete set of image correction settings. The menu above the correction carousel lets you apply, overwrite, rename and delete templates. Tap the selected template again to restore the previous correction settings.
  Templates are stored in `.imagoedit/color_correction_templates` and survive app uninstallation.
- **Replace color**: up to five samples picked with the eyedropper, a new color with its opacity, intensity and tolerance.
  Can replace only the area connected to the picked points.
- **Gaussian blur** and **Directional blur**
- With a selection, corrections and effects change only the inside of it.
- **Shadow**: angle, offset, blur, color and opacity.
- **Glow**: color, blur, intensity, and opacity. Choose between outer glow and glow on both sides of the image or selection contour.
- Angle knob: press and hold to show a dial, then move the finger around it.
  Near the dial the angle changes by 1°, farther away by 10°, then by 45°.

### Canvas
- **Frame**: crop the canvas; with a selection the frame starts at its bounds.
- **Size canvas**: scale all layers to a new size, each axis separately, with or without aspect ratio locking.
- **Rotate canvas**: 90° right or left, 180°, horizontal and vertical flip. All layers and the selection rotate together.
- Pinch to zoom and pan.
- **Cursor mode**: a finger moves a pointer placed beside it, so the finger doesn't hide the spot.
  A second finger on the click button acts as a touch at the pointer, with any tool.

### History and recovery
- Undo and redo edits during the current session. History depth adapts to available RAM
  and the size of temporary files. See [Limits](#limits).
- Autosave: 3 s after the last edit and when the app goes to the background.
  After a crash or a forced stop the app offers to restore the project

### Export
From the project list, open Export and select one or more projects. ImagoEdit saves each
file to `Pictures/ImagoEdit/` through Android's MediaStore without overwriting existing files.
Gallery apps can display exported files in formats they support.

**PNG, JPEG, WebP and AVIF** use the [widest gamut](#color-management) among visible layers
with image content. **PSD** also considers hidden layers because it preserves them in the file.

| Format | Quality  | Compression                    | Chroma sampling         | Transparency |
|--------|----------|--------------------------------|-------------------------|--------------|
| PNG    | —        | lossless                       | —                       | yes          |
| JPEG   | 10–100 % | lossy even at 100 %            | chosen by Android       | no, white background |
| WebP   | 10–100 % | lossless at 100 %, else lossy  | 4:2:0 at 10–99 %, no subsampling at 100 % | yes |
| AVIF   | 10–100 % | lossy even at 100 %            | 4:4:4 at 90–100 %, 4:2:0 below 90 % | yes |
| PSD    | —        | lossless (RLE)                 | —                       | yes          |

- The quality slider remembers its last position, even after the application is restarted.
- All formats that support transparency preserve the alpha channel losslessly at every quality setting.
- To export a WebP image without losing detail, set the quality slider to **100 %**.
- For AVIF images with fine colored text or sharp color boundaries, choose **90 % or higher**
  to keep full color resolution.
- For sRGB images, ImagoEdit writes the standard `sRGB` chunk to PNG files. For other color
  spaces, it keeps supported color metadata from Android's PNG encoder.
- AVIF files use standard color metadata for sRGB. For other RGB color spaces, ImagoEdit
  embeds an ICC profile generated from the chosen export color space.
- Android handles color profiles for JPEG and WebP. ImagoEdit embeds the chosen ICC profile in PSD files.
- ImagoEdit omits the alpha channel for fully opaque PNG, WebP and AVIF images.
  PSD files always include an alpha channel.
- ImagoEdit exports PSD files as 8-bit RGB with PackBits RLE compression and a white-matted
  composite preview. It preserves layers, visibility, opacity and blend modes. Eraser masks
  remain editable raster masks unless the layer contains brush strokes. In that case,
  ImagoEdit applies the mask to the layer pixels.

### Interface
- Landscape, full screen
- The top bar shows device RAM usage. Open **Information** in the editor for app RAM and graphics memory usage where available.
  The **Project** tab shows disk space used by temporary and saved files and estimates the project’s RAM usage.
- 16 languages: English, German, Spanish, French, Hindi, Indonesian, Japanese, Kazakh, Korean, Malay, Polish, Portuguese (Brazil and Portugal), Russian, Turkish, Ukrainian, Chinese (Simplified)
  The app follows the system language, or uses the one set in Settings
- Adjust the interface font size in **Settings → Font**.
- Haptic feedback and sounds, each can be turned off
- Double-tap a slider's name or its icon to reset it to its default
- Settings → About: version, license, links, third-party licenses

## Limits

| What                          | Value |
|-------------------------------|-------|
| Canvas side                   | 4 – 16 000 px |
| Canvas area                   | up to 100 MP. Above 25 MP it depends on the device |
| Undo and Redo combined | Up to 200 light edits (such as visibility or selection changes) and 100 heavy edits that introduce new image files (such as importing, pasting or merging layers) |
| History storage | Up to 1 GB of temporary files kept solely for Undo and Redo |
| History RAM for brush strokes, masks and feathered selections | A base budget of 1/24 of device RAM, bounded to 100–300 MB. It can drop below 100 MB when memory is low |
| Undo and Redo image cache | Up to 100 MB of RAM. Evicted images reload from disk when needed |
| Export quality                | 10–100 % |

Images over the canvas limits can't be imported as is: the app offers to reduce their resolution first.

## Requirements
- Android 11 (minSdk 30) or newer
- Any ABI: arm64-v8a, armeabi-v7a, x86_64, x86
- All native libraries use **16 KB alignment** to support 64-bit Android devices that manage memory in 16 KB blocks called pages.
- Read and write access to [the project folder](#connect-the-project-folder) via Android's Storage Access Framework (SAF).
- **Vibration** for haptic feedback.

## Download
Get the APK from [Releases](../../releases).

The app also has a topic on [4PDA](https://4pda.to/forum/index.php?showtopic=1129270) (in Russian).
The topic is run by the author, **Perkus007** on 4PDA.

## Connect the project folder

Select your existing `Internal storage/.imagoedit` folder.
ImagoEdit will load your projects, custom fonts and correction templates in place.

1. Tap **Open file manager**.
2. Open `.imagoedit` at the top level of **Internal storage**. If it is hidden, enable **Show hidden files**
   in the file picker's menu if available.
3. If the folder doesn't exist, create it there, including the leading dot, then open it.
   You can tap **Copy** in ImagoEdit to copy the folder name. If needed, create the folder
   in a separate file manager and return to ImagoEdit to select it.
4. Tap **Use this folder** and confirm access.

Android remembers the folder permission between launches. If you reinstall ImagoEdit or revoke
access, select the same folder again. Your saved files stay in `.imagoedit` after uninstalling the app.
If you delete the folder itself, restoring your files requires a backup.

Use the file picker to select images, an image folder or a single PSD file. Importing a folder leaves the connected project folder unchanged. You can also
send images to ImagoEdit from another app using **Open with** or **Share**.

## Where files are stored
```
Internal storage/
├── .imagoedit/              connected folder
│   ├── .nomedia             keeps project assets out of the gallery
│   ├── <id>/                one project
│   │   ├── project.json     name, canvas size, layer list
│   │   ├── thumb.webp       thumbnail
│   │   └── layers/          layer images, eraser masks, brush patches
│   ├── .staging/            unsaved changes and the recovery state
│   ├── .fonts/              your fonts: .ttf, .otf, .ttc
│   └── color_correction_templates/
│       └── <id>.json        saved image correction settings for one template
└── Pictures/ImagoEdit/      exported images and PSD files
```
ImagoEdit creates the required subfolders when you connect `.imagoedit`.
To back up all projects, custom fonts and templates, copy the entire folder, including hidden files.
To transfer a single saved project, copy its complete `<id>` folder into `.imagoedit` on the other device.

## Known limitations
- Android 11 can't read AVIF, so AVIF images can't be imported there. Export works, opening the result again doesn't. Android 12+ is fine
- AVIF files with a side resolution greater than 4096px or 25MP may not open on some devices.
- Closing a project clears its Undo and Redo history. Autosave restores the project without its history.
- Large images can still exceed available memory during import, editing or export.
- Landscape only

## How it works
- **Image import.** At full size, a single-image import keeps the source file byte for byte,
  including its format, EXIF metadata and ICC profile, unless the decoder returns 16-bit
  floating-point pixels. The editor displays images in their EXIF orientation. Resized images
  and images converted from 16-bit floating-point pixels are stored as 8-bit PNG layers.
  When reducing JPEG, PNG or WebP images over 25 MP, the app decodes the image in strips where
  region decoding supports the file and its orientation. Otherwise, it decodes the full image.
- **Lanczos3 resampling**: scaling layers, eraser masks and reduced imports uses a separable
  Lanczos3 filter in native C. Downscaling widens the kernel to prevent aliasing, intermediate
  passes run in floating point inside a ~1 MB row cache (carrying unrounded sums across decoded
  strips on large imports), and results are rounded to 8 bits once at the end
- **Non-destructive strokes**: the eraser writes a mask and brushes write a patch over the layer,
  both in 256×256 tiles with copy-on-write. Layer pixels stay unchanged, and Undo steps share tiles,
  so a stroke costs only the tiles it touched
- **Adaptive history.** Undo and Redo share the same budgets. Shared files and tiles count only
  once, and resources used by the current project are excluded. When RAM runs low, the editor
  shrinks the image cache first, then drops older steps that hold extra data. It tries to keep
  20 steps, but large edits or limited resources can leave fewer.
- **Healing brush**: solves the Poisson equation per color channel with a multigrid solver
- **Layer memory.** Keeping all full-resolution layers in RAM uses more memory but lets you switch layers
  without waiting for images or thumbnails to reload.
- **Smooth canvas.** The editor prepares and reuses GPU textures at multiple resolutions for smoother zooming.
  During a stroke at a fixed zoom, it can reuse offscreen
  textures for the visible layers above and below the active layer. The upper group gets its
  own texture only when all its layers use Normal blending.
- **Project saving.** ImagoEdit writes layer data before replacing `project.json` and keeps a temporary
  backup of the previous metadata. If saving is interrupted, ImagoEdit checks the files when
  loading the project list and can restore a valid backup.
- **Gamut comparison.** ImagoEdit compares the areas of the triangles formed by each profile’s
  RGB primaries on the CIE xy chromaticity diagram. The largest triangle can still leave some
  colors from another profile outside its gamut.
- **Image export.** ImagoEdit uses Android’s `Bitmap.compress()` for JPEG, WebP and PNG.
  For WebP, it selects `WEBP_LOSSLESS` at 100 % quality and `WEBP_LOSSY` below 100 %.
- **AVIF export.** ImagoEdit calls libavif and libaom through JNI on `arm64-v8a`, `armeabi-v7a`,
  `x86_64` and `x86`. The encoder can use all logical CPUs available to the app. It writes
  the encoded data directly to the MediaStore file descriptor without copying the entire
  file into a Java byte array.
- **AVIF color encoding.** ImagoEdit uses the BT.709 matrix to convert RGB pixels to
  full-range 8-bit Y′CbCr (0–255). For sRGB exports, the file’s CICP metadata specifies
  BT.709 color primaries and the sRGB transfer function.

## Contributing

[Report a bug](https://github.com/Perkus007/ImagoEdit/issues/new?template=bug_report.yml) or
[request a feature](https://github.com/Perkus007/ImagoEdit/issues/new?template=feature_request.yml).
You can also report bugs in Russian on [4PDA](https://4pda.to/forum/index.php?showtopic=1129270).

See [CONTRIBUTING.md](CONTRIBUTING.md) for translation guidelines, pull requests, and licensing terms.
To report a vulnerability privately, follow the [security policy](SECURITY.md).

## Third-party
- [libavif](https://github.com/AOMediaCodec/libavif) — BSD-2-Clause
- [libaom](https://aomedia.googlesource.com/aom/) — BSD-2-Clause and AOMedia Patent License 1.0
- AndroidX / Jetpack Compose — Apache-2.0
- Fonts: Caveat, Handjet, Tiny5 — SIL OFL 1.1; Roboto Slab — Apache-2.0
- Icons: [Lucide](https://lucide.dev) — ISC (some are derived from [Feather](https://github.com/feathericons/feather) — MIT)

See [third-party notices and license texts](THIRD_PARTY_NOTICES.md).

## License
Copyright (C) 2026 Perkus

ImagoEdit is free software: you can redistribute it and/or modify it under
the terms of the GNU General Public License as published by the Free Software
Foundation, either version 3 of the License, or (at your option) any later version.

This program is distributed in the hope that it will be useful, but WITHOUT
ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
FOR A PARTICULAR PURPOSE. See [LICENSE](LICENSE) for details.