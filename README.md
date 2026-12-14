# Lynk Music

Ứng dụng nghe nhạc độc lập cho Android 9 trở lên, giao diện ngang tiếng Việt
tối ưu cho màn hình 1920×720. Gói `vn.lynk.music` cài như ứng dụng thông thường,
không cần quyền hệ thống, Lynk Hub hay tài khoản. Có thể cài cùng SimpMusic.

## Sử dụng

- Trong **Khám phá** hoặc **Tìm kiếm**, chọn bài để phát cả danh sách từ bài đó.
  Chạm biểu tượng thêm để lưu vào danh sách cá nhân, hoặc trái tim để lưu vào Thư viện.
- Bên phải có trình phát, hàng đợi và lời đồng bộ (nếu có). Chạm dòng lời để tua.
  Trên màn hình hẹp, chạm thanh phát phía dưới để mở trình phát.
- **Cài đặt** có chế độ ngày, đêm hoặc theo hệ thống. SponsorBlock bật mặc định,
  có thể tắt. Không có EQ, phát video hoặc chuyển bài chồng âm.
- Android MediaSession hỗ trợ phát, tạm dừng, chuyển bài và tua. Khi có hàng đợi
  đã lưu, có thể gửi MEDIA_PLAY tới `vn.lynk.music/.ResumeReceiver` để phát tiếp
  khi dịch vụ chưa chạy. Chỉ mở giao diện sẽ không tự phát.

Danh sách, lịch sử, mục yêu thích và vị trí phát lưu trên máy; xóa dữ liệu ứng dụng
sẽ xóa các mục này. Ứng dụng cần Internet. Truy vấn và yêu cầu phát gửi đến YouTube
Music/YouTube; trình trích xuất dùng dữ liệu cấu hình từ GitHub và có thể gọi PipePipe.
Khi mở lời, thông tin bài hát được gửi đến [LRCLIB](https://lrclib.net).
Khi bật [SponsorBlock](https://sponsor.ajay.app), mã video được gửi để tìm đoạn cần bỏ qua.
Các dịch vụ độc lập có thể thay đổi, thiếu dữ liệu hoặc giới hạn theo khu vực.

## Build từ mã nguồn

Cần JDK 17, Android SDK Command-line Tools, biến `ANDROID_HOME` và kết nối mạng
để Gradle tải thư viện. Không cần submodule, khóa API hay tệp ký riêng.

```sh
sdkmanager "platforms;android-37.2" "build-tools;37.0.0" "platform-tools"
./gradlew :androidApp:assembleDebug :androidApp:testDebugUnitTest :androidApp:lintDebug
adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk
```

Kiểm thử trên máy ảo Android 9 riêng, không dùng thiết bị có dữ liệu cá nhân.
Chạy từng chế độ độc lập để tách nguồn WAV kiểm thử khỏi luồng mạng thật.
Mỗi lần chạy bỏ qua các ca thuộc chế độ khác:

```sh
./gradlew :androidApp:connectedDebugAndroidTest
./gradlew :androidApp:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.live=true
./gradlew :androidApp:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.bounds=true
```

Lần đầu kiểm tra khởi động bằng MEDIA_PLAY, khôi phục bài, vị trí và điều khiển
qua MediaController. Lần hai cần truy cập YouTube Music, kiểm tra tìm bài,
mở danh sách và phát qua ExoPlayer. Lần ba đo vùng chạm tối thiểu 64 dp của
năm nút điều khiển phát trên màn hình ngang 1920×720, 160 dpi.

## Nguồn gốc và giấy phép

Independent fork of [SimpMusic 2.8.0 dev](https://github.com/maxrave-dev/SimpMusic/tree/2bf98ba4e59e5368a53a70fc3e68e0ada94ce60d)
by Maxrave and contributors, with the retained [SimpMusic core](https://github.com/maxrave-dev/core/tree/7db56229f29ecbdb3522b4a057b16e9722d3ae55)
sources vendored directly under `core/`. Distributed under the GNU General Public
License v3 (see [LICENSE](LICENSE) and [core/LICENSE](core/LICENSE)), without warranty.
Not affiliated with YouTube, Google or the upstream projects.

Modified for Lynk Music on 2026-12-14: Android-only Gradle project, new Vietnamese
Compose UI using SimpMusic icon vectors, local library and playback persistence,
audio-only Media3 service, streamlined catalog, SponsorBlock and lyrics clients.
The Android extractor is adapted from upstream PipePipe/BravePipe integration.
Load control retains 4× min/max durations; the app requests a 100 MiB CursorWindow
where allowed and keeps Coil's default memory policy with a 512 MiB disk cache.
The source includes the Gradle wrapper and all modified core files. When distributing
an APK, also provide the corresponding source for that build under the GPL.
