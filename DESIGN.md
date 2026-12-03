---
name: SimplePlane Desktop
description: A printed receipt for a live proxy — ruled paper, stamped states, seven pages each on its own ink.
colors:
  paper-ground: "#edf1ef"
  paper-deep: "#d9e2de"
  receipt-surface: "#f9fafa"
  receipt-surface-2: "#eef1ef"
  receipt-surface-3: "#e3e7e5"
  ink-black: "#061510"
  ink-green: "#1f362e"
  ink-muted: "#42554e"
  rule-hairline: "#a0afa9"
  rule-strong: "#223830"
  state-success: "#2f6b52"
  state-success-wash: "#dcebe2"
  state-warning: "#8a5209"
  state-warning-wash: "#f6e8d3"
  state-error: "#a83c34"
  state-error-wash: "#f6dfdc"
  page-dashboard: "#0069a5"
  page-proxy: "#62359c"
  page-tun: "#00667d"
  page-route: "#a01642"
  page-presets: "#5c3a12"
  page-logs: "#3f5aa8"
  page-settings: "#4e5d00"
  terminal-ground: "#101a2e"
  terminal-text: "#ccd2ec"
  terminal-dim: "#94a2cf"
typography:
  display:
    fontFamily: "Inter, -apple-system, BlinkMacSystemFont, 'Segoe UI', 'PingFang SC', 'Hiragino Sans GB', 'Microsoft YaHei', sans-serif"
    fontSize: "33px"
    fontWeight: 860
    lineHeight: 1.05
    letterSpacing: "-0.025em"
  headline:
    fontFamily: "Inter, -apple-system, BlinkMacSystemFont, 'Segoe UI', 'PingFang SC', 'Hiragino Sans GB', 'Microsoft YaHei', sans-serif"
    fontSize: "13.5px"
    fontWeight: 750
    lineHeight: 1.4
  body:
    fontFamily: "Inter, -apple-system, BlinkMacSystemFont, 'Segoe UI', 'PingFang SC', 'Hiragino Sans GB', 'Microsoft YaHei', sans-serif"
    fontSize: "13px"
    fontWeight: 400
    lineHeight: 1.65
  label:
    fontFamily: "ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, 'Liberation Mono', monospace"
    fontSize: "11px"
    fontWeight: 800
    letterSpacing: "0.06em"
  reading:
    fontFamily: "ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, 'Liberation Mono', monospace"
    fontSize: "17px"
    fontWeight: 800
    letterSpacing: "-0.02em"
rounded:
  panel: "4px"
  control: "3px"
  capsule: "999px"
spacing:
  xs: "6px"
  sm: "10px"
  md: "16px"
  lg: "22px"
  xl: "28px"
components:
  button-primary:
    backgroundColor: "{colors.ink-green}"
    textColor: "{colors.receipt-surface}"
    rounded: "{rounded.control}"
    padding: "8px 18px"
  button-primary-hover:
    backgroundColor: "#14271f"
  button-secondary:
    backgroundColor: "{colors.receipt-surface}"
    textColor: "{colors.ink-green}"
    rounded: "{rounded.control}"
    padding: "5px 10px"
  button-secondary-hover:
    backgroundColor: "#edf4f9"
  panel:
    backgroundColor: "{colors.receipt-surface}"
    textColor: "{colors.ink-black}"
    rounded: "{rounded.panel}"
    padding: "16px 18px"
  input:
    backgroundColor: "{colors.receipt-surface}"
    textColor: "{colors.ink-black}"
    rounded: "{rounded.control}"
    padding: "7px 10px"
  label-mono:
    backgroundColor: "{colors.receipt-surface-2}"
    textColor: "{colors.ink-muted}"
    rounded: "{rounded.control}"
    padding: "4px 7px"
  switch-track:
    backgroundColor: "{colors.receipt-surface-3}"
    rounded: "{rounded.capsule}"
    width: "46px"
    height: "26px"
  switch-track-on:
    backgroundColor: "{colors.page-dashboard}"
---

# Design System: SimplePlane Desktop

## Overview

**Creative North Star: "The Printed Receipt"**

SimplePlane Desktop is an operating surface for people who run their own proxy node. It is
drawn as a ledger of printed slips laid on a counter: every value sits on a ruled line, every
state is stamped rather than glowing, and each screen is a different form in the same book.
The world came from the Joy receipt redesign in `/Users/arisone/projects/downtime`, which
replaced that project's earlier glass-and-sage theme; what arrived here is the paper, the
stamp and the cut-line, not the mood board.

Density beats whitespace. The operator's window is 1100×720 by default and 900×600 at the
minimum, so every pixel a card spends on padding is a pixel it does not spend on a value.
There is no blur anywhere in this system: depth is a single hard 1px rule under a panel,
the way a slip of paper sits on a counter, and the only shadow in the palette is that rule.
Nothing floats.

Colour is split into two jobs that must not be confused. Three reserved roles — success,
warning, error — mean the same thing on every screen, so the operator never re-learns
them. The seven page inks are the opposite: each screen carries its own hue, and that hue
owns the page's ground wash, the rule under its heading, its marker in the rail and its
interactive controls. This is what keeps the surface from reading as one grey sheet.

**Key Characteristics:**

- Square corners (4px panels, 3px controls), 1px ink-green borders, dashed hairline rules.
- Monospace micro-labels at 11px with 0.06em tracking; all body copy at 12px or above.
- The receipt cut-line — a double rule with a tear gap — on every panel.
- State as a rubber stamp: 2px border, -4° rotation, re-stamped on every state change.
- No blur, no glass, no gradient fills except the single page-ground wash.

## Colors

Cool paper in the neutrals, one hue per page, and three reserved roles that never move.

### Primary
- **Per-page ink** (7 hues, see frontmatter): the only saturated colour on a given screen.
  It paints the rule under the page heading, the active marker in the rail, the hover
  treatment of controls, and a 12% wash over the ground.

### Secondary
- **Deep Ink** (`#1f362e`): the primary button fill and the logo. Near-black with a green
  cast, so it belongs to the paper rather than to any page.

### Tertiary
- **State Success** (`#2f6b52`), **State Warning** (`#8a5209`), **State Error** (`#a83c34`):
  reserved roles, identical on every page. Each has a paired wash at roughly 15% for
  filled surfaces.

### Neutral
- **Paper Ground** (`#edf1ef`): the desk the pages lie on.
- **Receipt Surface** (`#f9fafa`): every panel and field.
- **Receipt Surface 2** (`#eef1ef`) / **3** (`#e3e7e5`): one and two steps down.
- **Ink Black** (`#061510`): body text.
- **Ink Green** (`#1f362e`): secondary text and the primary button.
- **Ink Muted** (`#42554e`): labels and help text.
- **Rule Hairline** (`#a0afa9`): dashed rules, soft borders.
- **Rule Strong** (`#223830`): the 1px panel border and the cut-line.
- **Terminal Ground / Text / Dim** (`#101a2e` / `#ccd2ec` / `#94a2cf`): the log strip,
  the one dark surface, carrying the log page's own ink.

### Named Rules

**The Reserved Role Rule.** Green, amber and oxblood mean success, warning and failure on
every screen. A page ink may never sit close enough to a reserved role to be read as one —
the presets page is deep brown (`#5c3a12`) for exactly this reason, and the warning amber
is darkened to `#8a5209` so it stays legible on its own wash.

**The One Ink Per Page Rule.** Exactly one page hue is live at a time, and it owns every
interactive element on that screen. A second accent on a page means one of them is wrong.

## Typography

**Display Font:** Inter (with `-apple-system`, `Segoe UI`, `PingFang SC`, `Hiragino Sans GB`,
`Microsoft YaHei`, `sans-serif`)
**Body Font:** same stack
**Label/Mono Font:** `ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, "Liberation Mono", monospace`

**Character:** a workhorse sans for everything the operator reads, and a monospace for
everything the operator *measures* — labels, ports, counts, uptime, timestamps. The split
is functional, not decorative: numbers that change every poll sit in a monospace with
tabular figures so they never shift width, and small labels are monospace so they read as
stamped fields rather than as prose.

### Hierarchy
- **Display** (860, 33px, 1.05): the page heading. One per screen, flush left above a
  1px rule that carries the page ink.
- **Headline** (750, 13.5px): service names, panel titles.
- **Title** (750, 13px): form group headings and section labels, set as 11px mono with
  0.07em tracking and uppercase.
- **Body** (400, 13px): descriptions and help text. Measure capped at 72ch.
- **Label** (800, 11px, 0.06em, uppercase): every micro-label, status stamp and pill.
- **Reading** (800, 17px, tabular): ports, counts, modes — anything that changes.

### Named Rules

**The 12px Floor Rule.** Body text is 12px or larger, micro-labels 11px, and nothing
smaller. Labels are uppercase monospace rather than small sans, so the smallest text on
screen still reads as a field.

**The Tabular Rule.** Every number that changes on a poll is monospace with
`font-variant-numeric: tabular-nums`.

## Layout

A fixed 204px left rail and one scrolling content column. The rail never scrolls, never
collapses, and never changes shape. The content column is padded 26px/32px and caps its
reading measure at 1080px — except the log page, which takes the full width because its
terminal is the point.

The dashboard is a two-column grid: the two service cards span the full width, the five
readings span the full width below them, and the last row pairs the system-proxy switch
(300px column) with the connection control strip (everything else). The switch column is
narrow on purpose — it holds one control.

Server cards hold six fields. Below 1240px they lay out three across, two rows; above it,
six across. The reading row's grid floor is 118px so all five readings stay on one line
even at the 900×600 minimum window.

Spacing runs on a 6/10/16/22/28 rhythm. Panels sit at 16–18px internal padding, groups
are separated by 22px, and there is always more space above a heading than below it.

## Elevation & Depth

There are no soft shadows in this system. A panel is separated from the paper by its
1px border and by a single hard rule directly beneath it — `0 1px 0 rgba(6, 21, 16, 0.16)`,
two pixels for the raised variant. The rule reads as the edge of a slip of paper, not as a
glow. This is the world's own construction and it is not to be "improved" into a blur.

Two hard-edged rings are the deliberate exception, both `box-shadow: 0 0 0 Npx` with zero
blur: the running/error dot's halo and the input focus halo. They read as stamped rings on
paper, not as elevation.

Depth beyond that comes from tonal layering: surface → surface-2 → surface-3, and from
the page-ground wash sitting under the paper.

### Shadow Vocabulary
- **Paper Rule** (`0 1px 0 rgba(6, 21, 16, 0.16)`): seats every panel on the ground.
- **Paper Rule Raised** (`0 2px 0 rgba(6, 21, 16, 0.22)`): modals, toasts and the update
  dialog — the only things that interrupt.

### Named Rules

**The Flat-By-Default Rule.** Surfaces are flat at rest. A shadow appears only where
something genuinely interrupts the work.

## Shapes

Square. Panels at 4px, controls at 3px, and one exception: the switch track is a 999px
capsule, because it is a switch and reads as one. The status stamp is a 3px rectangle with
a 2px border, rotated -4°.

Borders are 1px `Rule Strong` on panels and controls, 1px `Rule Hairline` on soft
separators. Internal separators inside a panel are dashed hairlines, the way a receipt
separates its lines.

**The Cut-Line.** Every receipt-shaped panel carries a double rule inset 10px from its
top edge, with a gap between 36% and 42% of the width — the tear. It is the world's one
signature ornament, and it appears on the service cards, the quick-actions panel, the
system-proxy panel, the server cards, the preset items and the settings panel. A panel
without it looks unfinished.

## Components

### Buttons
- **Shape:** 3px radius, 1px border, 36–40px tall.
- **Primary** (`保存更改`, `连接`): deep ink fill, receipt-surface text, 750 weight.
- **Secondary** (`导入 YML`, `恢复默认`): surface fill, 1px strong border, ink text;
  hovers to the page wash.
- **Semantic** (`btn-add`, `btn-danger`, `btn-start`, `btn-stop`, `btn-restart`): the
  border and text take the matching state hue.
- **Icon button** (`.btn-icon`): 30×30 square, inline SVG at 2px stroke. Unicode glyphs
  are not used as icons anywhere in this system.
- **Focus:** 2px accent outline at 2px offset, on every focusable control.

### Chips / pills
- **Style:** 24–26px tall, 3px radius, mono at 11px uppercase, hairline border, surface
  fill. The status stamp is the variant that carries state: 2px border, state wash fill,
  state text, rotated -4°.

### Cards / Containers
- **Corner Style:** 4px.
- **Background:** receipt surface; a running or failing service card tints its top 46%
  with its state wash.
- **Shadow Strategy:** the paper rule, per Elevation.
- **Border:** 1px rule strong.
- **Internal Padding:** 14–20px.
- **Cut-line:** present on all of them.

### Inputs / Fields
- **Style:** 1px strong border, 3px radius, surface fill, 7px/10px padding.
- **Focus:** border takes the page hue plus a 3px wash halo.
- **Native controls:** checkboxes, radios, ranges and progress take
  `accent-color: var(--accent)`, so they wear the page's ink instead of the platform
  blue. The select's platform chevron is replaced with a drawn caret.

### Navigation
- **Rail:** 204px, surface fill, 1px strong right border, seven entries at 34px with
  13px labels. Hover raises the ink; the active entry takes the page hue.
- **Active marker:** a bordered halo that slides between entries rather than blinking
  on and off, travelling 36px per step.
- **Version footer:** mono at 11px below a dashed rule, filled at runtime from the app
  version.

### The status stamp
Every service card carries a 2px-bordered stamp reading its state, rotated -4°, in the
state's own hue on its own wash. The dot that used to sit beside it is hidden inside the
stamp — the stamp is the state. Changing state re-lands the stamp with a 260ms stamp-in
animation.

### The log terminal
The one dark surface in the system: the log page's own ink as ground (`#101a2e`), with
monospace at 11.5px, a fixed 7.5em level column, and per-level colours for info,
success, warning and error.

## Do's and Don'ts

### Do:
- **Do** keep every state's colour identical across all seven pages.
- **Do** give a page exactly one ink, and let it own the heading rule, the rail marker,
  the controls and the ground wash.
- **Do** put the cut-line on every receipt-shaped panel.
- **Do** use monospace with tabular figures for anything that changes on a poll.
- **Do** keep the reserved hues at least a clear perceptual distance apart from the page
  ink of the same screen.
- **Do** theme native controls from the page ink.

### Don't:
- **Don't** add blur, glass or a soft drop shadow. Depth here is a 1px hard rule.
- **Don't** style a state by appending a custom class to `.status-indicator`,
  `.service-card` or `.status-badge` — `app.js` rewrites those `className` strings whole
  on every poll, so anything appended is erased. Drive state from the existing classes.
- **Don't** use `clip-path` in an entrance animation on a surface that holds a live
  control: it shrinks the control's hit area while the animation runs, and the control
  stops responding under the cursor.
- **Don't** write a `select` rule as a bare tag selector — it loses to `.input, .select`'s
  `padding` and `background` shorthand, which silently resets a drawn caret. Write
  `.input.select, .select`.
- **Don't** put a clickable element inside the sidebar without `no-drag`; the rail is a
  Tauri drag region and the window will move instead.
- **Don't** use a Unicode glyph as an icon. Draw it in SVG at 2px stroke.
- **Don't** change an id, a `data-*` attribute, an `invoke()` signature or the Chinese
  copy. This is a visual layer over a working contract.
