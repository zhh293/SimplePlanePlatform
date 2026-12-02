# Desktop 端视觉改造：Joy receipt 主题

> 2026-12-02。目标：把 `desktop/web` 改成 `/Users/arisone/projects/downtime` 的视觉语言。
> 只改视觉层，不动 `invoke()` 契约、id、`data-*`、事件绑定与文案。
> 方向与验收标准见 `.impeccable/surfaces/desktop-web.md`。

## 1. downtime 的真实主题（不是截图里那个）

`asserts/*.png` 在 macOS 暗色模式下会被自动反色显示，且 downtime 1.0.0 起已整体换主题。
当前生效的是 `src/styles.css:2860` 起的最后一段 `:root`（Joy receipt redesign），覆盖了前面所有主题。

| 角色 | 令牌 | 值 |
|---|---|---|
| 底 | `--bg` | `oklch(0.955 0.006 160)` → `#edf1ef` |
| 卡 | `--surface` | `oklch(0.985 0.002 160)` → `#f9fafa` |
| 文 / 次 / 弱 | `--text` `--soft` `--muted` | `#061510` `#1f362e` `#42554e` |
| 描边 | `--line` `--line-strong` | `#a0afa9` `#223830` |
| 主色 | `--terminal` | `oklch(0.48 0.16 230)` → `#0069a5`（蓝） |
| 点缀 | `--amber` | `oklch(0.66 0.16 58)` → `#d87400` |
| 危险 | `--danger` | `oklch(0.55 0.16 28)` → `#bd4238` |

形态特征：4px 方角、1px 墨绿硬描边、虚线分隔、等宽微标签、票据式双线切口、
零模糊零投影（只有 `0 1px 0` 的硬阴影）、主按钮深墨绿实底。

## 2. 本次改动

### 令牌层（`desktop/web/style.css` 整体重写）

- 底 `#edf1ef`、卡 `#f9fafa`、墨 `#061510`/`#1f362e`/`#42554e`、描边 `#a0afa9`/`#223830`。
- 圆角 4px / 3px；阴影改为 `0 1px 0 rgba(6,21,16,.16)`（纸面压线，不是漂浮软阴影）。
- 字体：系统栈 + `ui-monospace` 微标签；正文 ≥12px，标签 ≥11px。

### 页面识别色（"颜色不单一" 的落点）

七个页面各带一个墨色，写在 `body[data-page]` 上，作用于该页的标题压线、侧栏高亮条、
交互控件与背景色晕：

| 页面 | 墨色 | | 页面 | 墨色 |
|---|---|---|---|---|
| 控制台 | `#0069a5` 蓝 | | 路由规则 | `#a01642` 玫红 |
| 代理配置 | `#62359c` 紫 | | 配置预设 | `#5c3a12` 深棕 |
| TUN 模式 | `#00667d` 青 | | 运行日志 | `#3f5aa8` 靛 |
| | | | 设置 | `#4e5d00` 橄榄 |

状态色（绿 `#2f6b52` / 琥珀 `#8a5209` / 血红 `#a83c34`）各页固定不变——
它们表示同一种状态，不能跟页面墨色混淆。预设页特意避开琥珀色以免与告警色同形。

### 布局

- 控制台改为两栏网格：双服务卡并置 → 五格读数条 → 左侧系统代理开关 + 右侧连接控制条。
- 其余六页版面不动，只换皮肤；每页顶部一条 88px 的墨色压线标出当前页。

### 动效

- 侧栏高亮条在条目之间滑行（`translateY`，索引由 `app.js` 写入）。
- 服务状态做成盖章：旋转 -4° 的印章，状态切换时重新落章。
- 页面切换：分块淡入 + 上移，逐块 45ms 错开。
- 胶囊开关：track 46×26，滑块 18px 走 20px，指数缓出。
- toast 进场滑入、退场滑出（不用 `transition: all`，否则会重播入场动画）。
- 未知大小的安装包下载：进度段行迹式掠过，不再来回循环。
- `prefers-reduced-motion: reduce` 全部归零。

## 3. 边界（严格未动）

- 全部 `invoke()` 命令与参数、77 个 id、`data-section` / `data-key` / `data-node-id`、
  `.section.active` 显隐、`#subscriptionPanel`（刻意不带 `.section`）、
  `fill.style.width` 进度几何、canvas 二维码颜色（`app.js` 内 `#fff` / `#13251e`）。
- `app.js` 每轮轮询整串重写 `.status-indicator` / `.service-card` / `.status-badge` 的
  `className`：所有状态样式只由这三个既有类驱动，不追加自定义类。
- 侧栏 `-webkit-app-region: drag` 保留，新可点元素在 `.nav-list` 内（已是 `no-drag`）。
- 中文文案一字未改（仅删掉设置页的 `SIMPLEPLANE / PREFERENCES` 眉标元素）。
- 标题层级：`h3` → `h2`（分组标题）、`h4` → `h3`（设置页子块），补上跳级。

## 4. 过程中被实测抓到的真问题

1. **入场动画的 `clip-path` 裁掉了按钮的命中区域**——切页后约半秒内 `#btnCheckUpdate` 点不到。
   `desktop/tests/settings-ui.cjs` 报 `Control obscured: #btnCheckUpdate`。改为纯 opacity + translate。
2. **`init()` 没调 `switchSection`**，首屏拿不到导航高亮条的索引与页面墨色。
3. **`.toast.leaving` 用 `transition: all`**，退场时重播入场动画。改为独立 `toast-out` 关键帧。
4. **900×600 最小窗口下第五个读数掉行**。`.info-grid` 的 `minmax` 下限从 150px 收到 118px。
5. **原生控件带着平台蓝进来**（checkbox / radio / select 箭头），与页面墨色不是同一个蓝。
   已加 `accent-color` 并自绘 select 箭头。
   注意：`select` 标签选择器会输给 `.input, .select` 的 `padding` 与 `background` 简写，
   必须写成 `.input.select, .select`。

## 5. 验收

四套 UI 回归全通过：

```
node desktop/tests/settings-ui.cjs <chrome>     # 1100x720 / 900x600 / 1440x900
node desktop/tests/tun-status.cjs <chrome>
node desktop/tests/updater-ui.cjs <chrome>
CHROME_BIN=<chrome> python3 scripts/test-node-selection-ui.py
```

`impeccable detect --json desktop/web/index.html desktop/web/style.css` → 0 项。
（两条既有项已持久化忽略并记录理由：`overused-font=inter` 是 downtime 自己的字体栈、
Tauri 包内无 webfont；`marquee` 是安装包下载进度段，非读者向内容。）

截图：`node .impeccable/sketches/preview.cjs` → `.impeccable/review/<section>-<width>x<height>.png`，
七页 × 三档视口。脚本用 mock Tauri IPC 渲染真实页面；Chrome 的虚拟时钟不推进 CSS 动画，
截图时关掉动画，否则会拍到冻结在首帧的半透明页面。
