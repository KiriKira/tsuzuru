# 图标

绳子把字像珠子一样串起来，“綴”和“る”各挂一根，在最前面。蓝染布的样子。

- `bg.svg` 布，`fg.svg` 绳和字，`mono.svg` 主题图标用的单色层。画布都是 108×108，桌面上最多露出中间的 72×72。
- 改完后在 Chromium 里按 432×432、透明背景渲染（布纹用到 SVG 滤镜，别的渲染器结果可能不同；`mono.svg` 的文字颜色设成白色），存成 `app/src/main/res/drawable-xxxhdpi/launcher_*.webp`。
