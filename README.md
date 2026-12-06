# MediaCard

Android 懸浮媒體控制列：在 **Google Chrome** 播放影片時，螢幕下方自動彈出一條極簡控制膠囊，單手就能拖進度、倒退／快轉 10 秒、播放／暫停。

使用 Kotlin + Jetpack Compose，主要在 Google Pixel（Android 14 以上）上測試。

## 功能

- **只有 4 個控制項**：可拖拉的進度條（含目前時間／總時間）、`-10s`、播放／暫停、`+10s`
- **自動彈出**：Chrome 開始播放或換影片時立即從螢幕下方彈出（事件驅動，不輪詢）
- **只認 Chrome**：YouTube App、Spotify 等其他 App 的播放一律忽略
- **自動隱藏**：1.8 秒沒碰就淡出，輕點螢幕任何地方立刻重新出現
- **離開就消失**：回到桌面、切到其他 App、關掉影片分頁或停止播放時立即隱藏，並鎖定喚醒（點螢幕也不會跳出來），直到下次在 Chrome 播放
- **自由移動與縮放**：按住頂部小橫條或按鈕間的空白處可拖到任何位置；右下角手柄或雙指捏合可縮放 0.7x–1.4x
- **子母畫面（PiP）貼合**：Chrome 進入 PiP 時，控制列自動縮成 PiP 的寬度並貼在小視窗正下方
- **收合**：把控制列往下拖出螢幕，會收成右下角的細微光條，點一下就展開

## 安裝

### 方法 A：自己編譯（需要 Mac / Linux / Windows）

需要 **JDK 17** 與 **Android SDK**（`platforms;android-34`、`build-tools;34.0.0`、`platform-tools`）。

macOS 用 Homebrew 安裝的範例：

```bash
brew install openjdk@17
brew install --cask android-commandlinetools

export JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home
export ANDROID_HOME=/opt/homebrew/share/android-commandlinetools

yes | sdkmanager --licenses
sdkmanager "platform-tools" "platforms;android-34" "build-tools;34.0.0"
```

編譯：

```bash
git clone https://github.com/AaronShen123/MediaCard.git
cd MediaCard
./gradlew assembleDebug
```

APK 會在 `app/build/outputs/apk/debug/app-debug.apk`。

### 方法 B：把 APK 裝到手機

**用 USB（推薦）**：手機開啟「開發人員選項 → USB 偵錯」，接上電腦後：

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

**不用電腦**：把 APK 傳到手機（Google Drive、Email 等），在手機上點開安裝，並允許該 App「安裝不明應用程式」。

## 開啟權限

打開「媒體卡片」App，主畫面有三個按鈕，依序開啟：

| # | 權限 | 用途 | 是否必要 |
|---|------|------|----------|
| 1 | 顯示在其他應用程式上層 | 顯示懸浮控制列 | 必要 |
| 2 | 通知讀取權 | 偵測 Chrome 的播放狀態、控制播放 | 必要 |
| 3 | 無障礙：「媒體卡片 · 子母畫面貼合」 | 偵測離開 Chrome（回桌面時立即隱藏）與 PiP 位置 | 建議 |

> **開關是灰色、打不開？**（Android 13 以上，從 APK 安裝的 App 會被限制）
> 到 **設定 → 應用程式 → 媒體卡片 → 右上角 ⋮ → 允許受限制的設定**，再回來開啟第 2、3 項。
> 主畫面的「App 資訊（允許受限制的設定）」按鈕可以直接跳到那一頁。

沒開第 3 項也能用，但 App 無法得知你是否已離開 Chrome，因此回到桌面時控制列不會自動消失（影片停止或關掉分頁時仍會消失），PiP 貼合也不會作用。

### 用 adb 一次開好（選用）

手機接著 USB 時，也可以從電腦直接授權：

```bash
PKG=com.mediacard.overlay

# 1. 顯示在其他應用程式上層
adb shell appops set $PKG SYSTEM_ALERT_WINDOW allow

# 允許受限制的設定（Android 13+ 側載 App）
adb shell appops set $PKG ACCESS_RESTRICTED_SETTINGS allow

# 2. 通知讀取權
adb shell cmd notification allow_listener $PKG/$PKG.MediaListenerService

# 通知權限（讓常駐通知顯示）
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS
```

第 3 項無障礙服務請在手機上手動開啟（設定 → 無障礙 → 媒體卡片 · 子母畫面貼合）。

## 使用

1. 開好權限後，到 Chrome 播放任何影片，控制列會從螢幕下方彈出。
2. 1.8 秒沒碰會淡出；輕點螢幕任何地方重新出現。
3. 拖頂部小橫條或按鈕間的空白處移動位置；右下角手柄或雙指捏合縮放。
4. 往下拖出螢幕可收成右下角微光條，點微光條展開。

主畫面的「立即顯示卡片（測試）」只在 Chrome 正在播放影片時才會有反應。

## 已知限制

- 只支援 Chrome（`com.android.chrome`），其他瀏覽器與影音 App 不會觸發。
- 進度條拖拉需要網站支援 Media Session 的跳轉（YouTube 網頁版等主流網站都支援）；直播沒有總長度，進度條會停用。
- 輕點喚醒的那一下也會傳給下面的網頁（例如同時叫出 YouTube 網頁的控制列）。
- 拖動 PiP 小視窗時，控制列可能要等 PiP 停下來後才跟上。
- 毛玻璃背景需要系統開啟跨視窗模糊；省電模式下會改用不透明深色背景。

## 隱私

App 不連網、不收集資料。通知讀取權只用來取得媒體播放狀態；無障礙服務只讀取 PiP 視窗位置與目前前景 App 的套件名稱，不讀取畫面文字或輸入內容。
