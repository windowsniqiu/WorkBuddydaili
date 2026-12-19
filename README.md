# WorkBuddy 代理 (Android)

本地运行的 WorkBuddy / CodeBuddy 反向代理网关 Android 应用，提供 OpenAI 兼容接口转发（支持 SSE 流式输出）、高效 `access_token` 号池管理以及内置 Web 管理后台。

## 主要功能

- **多格式 Token 批量导入**：支持导入单个/多个 `workbuddy-*.json`、JSON 数组、NDJSON、`.env`、CSV、`label:token` 及纯文本逐行 `access_token` 文件；自动解析 JWT 有效期与 UID，并基于 SHA-256 指纹去重或原地更新。
- **高效轮询与自动容错**：线程安全轮询分发（Round-Robin），遇到 `401/403` 自动剔除失效 Token，遇到 `429` 自动冷却并无缝重试切换下一个可用凭据，支持主动健康探测与一键恢复。
- **内置 Web 管理后台**：代理启动后访问 `http://<设备IP>:8321/admin`（使用 App 内生成的随机管理密码登录），支持网页端拖拽/批量上传更新 `access_token` 文件、实时查看统计趋势与 SSE 推送运行日志。
- **本地安全防护**：禁止自动云备份（`allowBackup=false`），日志与界面自动脱敏 Token，Web 管理接口采用恒定时间 Bearer 鉴权且不开放通配 CORS，上游地址禁止指向云元数据及自身回环端口。

## GitHub Actions 自动编译

项目已内置 `.github/workflows/build.yml`：

1. 推送代码到 `main` / `master` 或手动触发 **Actions → Android CI & Build APK**，工作流会自动配置 JDK 21、Gradle 9.3.1 与 Android SDK，生成可下载的 **Debug APK**（自动生成临时 `debug.keystore`）并运行单元测试。
2. 如需自动构建签名版 **Release APK**，在仓库 **Settings → Secrets and variables → Actions** 中添加以下 Secrets：
   - `RELEASE_KEYSTORE_BASE64`：签名 `.jks` 文件的 Base64 字符串
   - `STORE_PASSWORD`：Keystore 密码
   - `KEY_PASSWORD`：密钥别名 `upload` 的密码
3. 推送形如 `v1.0.0` 的 Git Tag 会自动创建 GitHub Release 并附带编译产物 APK。
