# 綴る tsuzuru

一个开源的 Markdown 编辑器，写的时候看到的就是成文的样子。Android 11 及以上，为折叠屏做了适配。

- **写作模式**：直接看到排版后的文章，直接改。标题、列表、引用、代码、表格、公式、图片都在原位显示。
- **Markdown 模式**：看到所有标记符号，带高亮。两种模式切换时停在同一处，也可以分屏，两边同步编辑和滚动。
- **不乱改你的源码**：没动过的段落按原文逐字写回。front matter 也只改你动过的字段，Hugo、Hexo、Jekyll、Astro 等常见写法都认得。
- **图片**：上传到 Cloudflare R2 / S3、S.EE 或 SM.MS。没有网络时照常写，系统会在有网时补传，导出时提醒还有几张没传完。
- **导出**：Markdown、Markdown 加图片的压缩包、长图、PDF（文字可选）。
- **折叠屏**：展开后文章列表和正文并排，半折时分界线让开折痕，展开合上不丢光标、撤销记录和阅读位置。
- 每次停笔自动保存，每五分钟留一个历史版本。

## 安装

到 [Releases](https://github.com/KiriKira/tsuzuru/releases/latest) 下载 APK。需要 Android 11 及以上。

想试还没发布的改动，可以在 [Actions](https://github.com/KiriKira/tsuzuru/actions/workflows/build.yml) 里打开最近一次成功的运行，下载 `tsuzuru-apk`。

## 代码

```
core/   纯 Kotlin：Markdown 解析和回写、高亮、图床请求签名、同步规则。不依赖 Android，可供 PC 版使用
app/    Android 应用，只用系统 View 和平台 API
  edit/   两个编辑器、滚动、图片和表格等对象的绘制
  ui/     页面、面板、主题
  data/   文章、图片、上传、导出
docs/SYNC.md   云同步和发布的设计
```

几个关键决定：

- **编辑器基于系统 EditText。** 中文输入法、选择手柄、放大镜、手写笔都由系统保证；光标和选区自己画。只绘制可见部分和前后各一屏，按键时只重排改动的那一行，长文章和短文章一样快。
- **Markdown 是唯一的数据。** 两个编辑器都是它的视图，撤销记录也是对它的改动，所以可以跨模式撤销。
- **没有用 OpenDAL。** 它的 Java 包没有提供 Android 的原生库，要自己用 NDK 编译；它也不支持 S.EE / SM.MS。上传一张图片只需要一个签名过的 PUT 请求。

## 构建和测试

```sh
./gradlew :core:test                 # 内核测试；设 TSUZURU_CORPUS=<文章目录> 可以拿真实文章验证无损
./gradlew :app:assembleRelease
```

每次推送，GitHub Actions 会构建 APK，并在模拟器上跑一遍真实操作（`app/src/androidTest`），截图在 `device-shots` 里。

## 许可证

[GPL-3.0](LICENSE)。第三方字体、图标和库见 [LICENSES.md](LICENSES.md)。

## 发布

1. 改 `app/build.gradle.kts` 里的 `version` 和发布说明 `docs/releases/next.md`。
2. 在 [Actions](https://github.com/KiriKira/tsuzuru/actions/workflows/build.yml) 里点 Run workflow，勾上「发布」。测试全部通过后，会用仓库的 `SIGNING_KEY` 签名并发布，密钥的格式见 `scripts/signing-key.sh`。

`app/preview.keystore` 是公开的预览密钥，只用来测试。正式版带有从它换到私有密钥的证明，所以能覆盖安装早期的试用包，反过来不行。
