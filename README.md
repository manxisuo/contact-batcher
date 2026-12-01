# ContactBatcher

Android 原生通讯录批量导入工具。粘贴多行“姓名 电话号码”，扫描现有通讯录、预览重复项，再批量添加新联系人。

## 技术栈
- Kotlin + Jetpack Compose
- Android Gradle Plugin 8.7.3 / Gradle 8.9 / JDK 17
- minSdk 26，compileSdk 35
- Android Contacts Provider（ContactsContract）

## 构建
```bash
gradle --no-daemon :app:assembleDebug
```
APK：`app/build/outputs/apk/debug/app-debug.apk`

## GitHub Actions
`.github/workflows/android.yml` 在 push 到 `main`/`master`、PR 和手动触发时构建 Debug APK，并上传名为 `ContactBatcher-debug-apk` 的 Artifact（保留 30 天）。

## 隐私与边界
- 不需要网络权限，不上传联系人数据。
- 首次扫描/导入需要 READ_CONTACTS 和 WRITE_CONTACTS 权限。
- 导入前扫描现有通讯录，并在写入前重新扫描；已有号码跳过，不覆盖、不删除联系人。
- 电话号码通过数字规范化比较。国际区号与本地号码之间的等价关系并非总能可靠推断。
