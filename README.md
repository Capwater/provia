# Provia

极简、轻量、自主维护的 Android 浏览器（仅构建 `arm64-v8a`），针对 **iQOO Neo10**（20:9 居中挖孔 / Android 15+）与 **Realme X**（19.5:9 无挖孔 / Android 8–11）做自适应布局。

## 核心特性
- **纯原生 XML Views + ViewBinding**：零 Jetpack Compose，超薄 `40dp` 地址栏与 `40dp` 底部 5 键工具栏，Edge-to-Edge + `WindowInsets` 适配。
- **纯原生主页**：无 `home.html`、无 `JavascriptInterface` 桥接，冷启动瞬开。
- **`adblock-rust` (JNI) 广告拦截**：网络层请求拦截 + Cosmetic CSS 元素隐藏，支持二进制引擎缓存、在线订阅（EasyList / EasyPrivacy / AdGuard Chinese）、自定义规则与域名白名单。
- **静默双路嗅探**：`shouldInterceptRequest` + 轻量 JS Hook 捕获 `.m3u8` / `.mp4` 等直链与 `Referer`/`UA`/`Cookie`；**绝不自动弹窗、绝不遮挡网页**，仅在右下角 `≡` 按钮亮起极小绿点。
- **SSL / TLS 证书双态解析**：地址栏小锁直达（安全 HTTPS / 异常告警，不打扰普通 HTTP 访问），支持 `WebView.getCertificate()` + `SSLSocket` 握手链查询，技术指纹默认折叠。
- **Via 式交互**：紧凑列表式标签页（不占全屏、省内存）、5×2 IconPark 闭合圆角风底部菜单、下载器三选一（系统 / 每次询问 / 外部下载器 1DM/ADM/Aria2）、字体大小缩放（`75%–150%`）、全屏隐藏状态栏、JSON 数据备份导出。

## GitHub Actions 自动打包

推送到 `main` / `master` 或打 `v*` 标签会自动触发 [.github/workflows/build.yml](.github/workflows/build.yml)：
1. 编译 `rust-adblock/` 生成 `arm64-v8a/libadblock_jni.so`；
2. Gradle 8.9 构建开启 R8 与 `shrinkResources` 的 Release APK；
3. 上传产物 `Provia-arm64-v8a.apk` 到 Actions Artifacts（标签推送同步发布到 Releases）。

可选签名 Secrets（未配置时默认回退 debug 签名以便直接安装测试）：
- `KEYSTORE_BASE64`
- `KEYSTORE_PASSWORD`
- `KEY_ALIAS`
- `KEY_PASSWORD`
