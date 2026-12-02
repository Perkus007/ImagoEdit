# ImagoEdit — project file map (for LLM)

One short line per file: what it is responsible for. No functions, logic or implementation details.
Update only when a file is added, removed, renamed or its responsibility changes.

Paths below are relative to `app/src/main/java/com/perkus/imagoedit/` unless stated otherwise.

## Root
- `MainActivity.kt` — app entry point: window, screen switching, incoming intents, lifecycle.
- `AppViewModel.kt` — app state and all operations on projects, layers, selection, history, import/export, autosave.

## data/ — model, storage, image processing
- `Project.kt` — data model: project, layer, blend modes, selection.
- `ProjectStore.kt` — project storage on disk: format, save/load, recovery, layer files.
- `History.kt` — Undo/Redo history.
- `AppSettings.kt` — persistent app and tool settings, app language.
- `Feedback.kt` — sounds and vibration.
- `Tiles.kt` — tiled raster storage.
- `Mask.kt` — layer masks and masked compositing.
- `Bitmaps.kt` — bitmap utilities and layer pixel scans.
- `ContentTransform.kt` — layer placement geometry and transforms.
- `Stroke.kt` — brush strokes and figures, baking them into layers.
- `Edges.kt` — edge-aware brush mode.
- `Correction.kt` — image corrections: their list, color matrices, Shadows/Highlights, Sharpness; Replace color (an effect).
- `Effect.kt` — effects: their list, filters (blurs, shadow, glow) and compositing.
- `Blur.kt` — blur (Blur tool, effects) and smudge processing.
- `Heal.kt` — Healing brush processing.
- `Feather.kt` — selection edge processing (blur, smoothing, grow, transform).
- `Text.kt` — text layout and rendering.
- `Fonts.kt` — bundled and user fonts.
- `ImageImport.kt` — image import and decoding.
- `ImageExport.kt` — image export; JNI bridge to native encoders.
- `Kernels.kt` — JNI bridge to native pixel loops.

## ui/editor/ — editor screen and tools
- `EditorScreen.kt` — editor screen: layout, tools, editor dialogs.
- `CanvasView.kt` — canvas rendering, zoom/pan, gestures.
- `Cursor.kt` — virtual cursor: state, placement, drawing.
- `LayerRender.kt` — drawing layers onto the canvas.
- `LayersPanel.kt` — layers list.
- `LayerMenu.kt` — layer menu, blend mode list.
- `BarMenus.kt` — top bar action menus.
- `ToolsPanel.kt` — left tool panel, tool list and options, popover buttons.
- `BrushSettings.kt` — brush settings.
- `ColorSelectionPanel.kt` — color and tool opacity selection, pipette.
- `BrushTool.kt` — brush-based tools on canvas.
- `RetouchPanels.kt` — Stamp and Blur tool panels.
- `FrameTool.kt` — base of canvas frame tools.
- `FramePanel.kt` — shared bottom panel and controls of frame tools.
- `MoveTool.kt` — Move tool (layer transform).
- `MovePanel.kt` — Move tool panel.
- `CropTool.kt` — canvas crop tool.
- `SelectTool.kt` — Selection tool.
- `SelectionPanel.kt` — Selection tool panel.
- `TransformTool.kt` — Selection transform tool.
- `TextTool.kt` — Text tool.
- `TextPanel.kt` — Text tool panel.
- `FillTool.kt` — Fill/Stroke tool.
- `TransitionTool.kt` — Transition tool.
- `CorrectionPanel.kt` — image corrections UI: panels, combined preview, the stroke baking them; Replace color effect's tool and panel; tile carousel and panel rows shared with effects.
- `EffectPanel.kt` — effects UI: panels, angle dial, preview, the stroke baking them.

## ui/menu/ — screens outside the editor
- `MainMenuScreen.kt` — main menu, project list.
- `ProjectDialogs.kt` — project dialogs (new project, canvas size), image import: choice, reduction size, picker.
- `ExportPanel.kt` — export panel.
- `SettingsScreen.kt` — settings and About.

## ui/common/ — shared UI
- `Components.kt` — shared UI components.
- `Dialogs.kt` — dialogs and popovers.
- `NumPad.kt` — numeric keypad and number fields.
- `ScreenFrame.kt` — screen frame and system bars.
- `Checkerboard.kt` — transparency checkerboard.
- `AppIcons.kt` — app icons.

## ui/theme/
- `Color.kt` — colors.
- `Theme.kt` — theme and shapes.

## Native — `app/src/main/cpp/`
- `CMakeLists.txt` — native build, third-party library download.
- `encoders.c` — JPEG/WebP export encoders.
- `kernels.c` — native pixel loops.
- `lanczos.c` — separable Lanczos3 resampling of layer, mask and import pixels.

## Resources — `app/src/main/res/`
- `values/strings.xml` — strings (English, default); `values-<locale>/strings.xml` — translations: ru, uk, de, es, fr, pt (Brazilian), pt-rPT (only what differs from pt), in (Indonesian), ms, hi, ja, ko, zh-rCN, pl, tr, kk.
- `values/fonts.xml` — list of bundled fonts.
- `values/licenses.xml` — third-party license texts.
- `values/themes.xml` — Activity theme.

## Build
- `build.gradle.kts`, `settings.gradle.kts` (root) — project build setup.
- `app/build.gradle.kts` — app module build, signing.
- `gradle/libs.versions.toml` — dependency versions.
- `app/src/main/AndroidManifest.xml` — manifest, permissions.
