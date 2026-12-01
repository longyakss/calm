# 发版清单（RELEASE.md）

> 对外分发**必须走 GitHub Release**（Actions artifact 外人无法匿名下载）。
> 版本策略见 `Calm-开发方案.md`：1.0 才是正式版，日常走 0.2.x 序列，不要随手 bump。

---

## 0. 前置检查

| 项 | 确认方式 |
|---|---|
| 工作区干净 | `git status --short` 无输出 |
| 单元测试通过 | `./gradlew :app:testDebugUnitTest` |
| UI 回归通过（可选） | `cd scripts && ./ui-regress.sh --unit` |
| 已在真机/模拟器冒烟 | 至少确认：能启动、能打开一本书、能下载一个文件 |

---

## 1. 改版本号

`calm/app/build.gradle.kts`：

```kotlin
versionCode = 1        // 每次发版 +1，只能增不能减
versionName = "1.0"    // 遵循 0.2.x 序列，例如 0.2.9
```

---

## 2. 本地提交

```bash
cd calm
git add -A
git commit -m "[v0.2.x] 本次发版主要内容一句话"
```

---

## 3. 推送（需用户明确指令）

```bash
git push origin main
echo "EXIT=$?"        # 必须校验退出码，不要靠管道输出判断成败
```

> 若远端历史与本地分叉：见 `AGENTS.md` 的说明。**禁止随手 force push**。

---

## 4. 打 tag 触发 Release

push main 只会跑构建；**打 tag 才会自动创建 Release 并附 APK**（`.github/workflows/build.yml` 的 `Publish GitHub Release` 步骤）。

```bash
git tag -a v0.2.x -m "v0.2.x"
git push origin v0.2.x
echo "EXIT=$?"
```

---

## 5. 校验

1. 打开 GitHub → Actions → 最新 workflow 应为绿色（`unit-test` + `build` 两个 job）
2. 打开 GitHub → Releases → 应有 `v0.2.x`，且附带 `app-release.apk`
3. **下载该 APK 本体验证**（不要只看构建成功）：
   ```bash
   adb install -r app-release.apk
   ```
4. 检查 APK 签名正确（正式包应与上一版同一签名，能覆盖安装）：
   ```bash
   "$ANDROID_HOME/build-tools/<ver>/apksigner.bat" verify --print-certs app-release.apk
   ```

---

## 6. 更新文档

- `DEV_LOG.md`：顶部追加本次发版的功能与修复
- `CHANGELOG.md`（若已建立）：面向用户的更新说明
- GitHub Release 说明（已由 `generate_release_notes: true` 自动生成，可手工润色）

---

## 签名密钥

**绝不入库**。存放位置：

| 场景 | 位置 |
|---|---|
| 本地构建 | `calm/release.keystore` + `calm/keystore.properties`（已在 `.gitignore`） |
| 备份 | `calm-旧版备份/release.keystore` + `keystore.properties` |
| CI | GitHub Actions Secrets：`CALM_KEYSTORE_BASE64` / `CALM_STORE_PASSWORD` / `CALM_KEY_ALIAS` / `CALM_KEY_PASSWORD` |

`app/build.gradle.kts` 的读取顺序：`keystore.properties` → 环境变量。两者都没有时构建**未签名** APK（不中断）。

生成 `CALM_KEYSTORE_BASE64`：

```bash
base64 -w0 release.keystore    # Git Bash / Linux
# Windows PowerShell:
# [Convert]::ToBase64String([IO.File]::ReadAllBytes("release.keystore"))
```
